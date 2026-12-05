package cn.edu.cumt.kjeval.kj.center;

import cn.edu.cumt.kjeval.common.Log;
import cn.edu.cumt.kjeval.common.Net;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.common.Wire;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.Topology;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 双机热备控制：决定本机是工作还是备用；工作时发心跳，备用时监听对端心跳并复制对端状态，
 * 心跳中断超过判定时间（合规 3s，缺陷配置 90s）即接管。
 * 依据《煤矿安全规程》(2025)第527条：工作主机故障时，备份主机应当在 60s 内自动投入工作。
 */
final class HaController implements AutoCloseable {
    /** 心跳中断多久判定工作主机故障（ms）；规程第 527 条要求 60 s 内完成切换，此处留出接管与恢复轮询的余量。 */
    static final long DETECT_MS = 3_000;
    /** 缺陷开关 slowFailover 下的判定时间（ms），超过 60 s，用于检验 E13 能否检出切换过慢。 */
    static final long SLOW_DETECT_MS = 90_000;

    static final long HEARTBEAT_MS = 500;
    static final long REPLICA_MS = 2000;

    /** 备用期间从对端复制的状态：报警台账（含处置）与各分站已收到的最后序号。 */
    record Replica(JsonNode alarms, Map<Integer, Long> lastSeq, long at) {
    }

    /** 接管时的回调：why 为接管原因，replica 为复制到的对端状态（可能为 null）。 */
    interface Takeover {
        void run(String why, Replica replica);
    }

    private final MineConfig mine;
    private final char role;
    private final char peer;
    private final Topology topo;
    private final Events events;
    private final Takeover takeover;
    private volatile boolean running = true;
    private volatile boolean active;
    private volatile long activeSince;
    private volatile JsonNode replicaAlarms;
    private final Map<Integer, Long> replicaSeq = new ConcurrentHashMap<>();
    private volatile long replicaAt;
    private volatile ServerSocket hbServer;
    /** 历史库主备同步（未启用历史库时为 null）。 */
    private volatile HistSync hist;
    private long lastVerify;
    /** 备用期间每隔多久做一次历史库一致性校验。 */
    static final long VERIFY_MS = 60_000;
    /** 工作主机从备用主机补回历史数据的周期。 */
    static final long BACKFILL_MS = 10_000;

    HaController(MineConfig mine, char role, Events events, Takeover takeover) {
        this.mine = mine;
        this.role = role;
        this.peer = role == 'A' ? 'B' : 'A';
        this.topo = mine.topology();
        this.events = events;
        this.takeover = takeover;
    }

    boolean active() {
        return active;
    }

    long activeSince() {
        return activeSince;
    }

    long replicaAt() {
        return replicaAt;
    }

    /** 主机 A 在对端不在工作时直接作为工作主机，否则进入备用。 */
    void start() {
        if (role == 'A' && !peerActive()) {
            becomeActive("主机A按配置作为工作主机启动");
        } else {
            Thread.ofPlatform().daemon().name("standby").start(this::standby);
        }
    }

    void history(HistSync h) {
        this.hist = h;
    }

    private boolean peerActive() {
        Packet p = callPeer(Packet.of("STATUS"));
        return p != null && p.node("active").asBoolean();
    }

    /** 向对端主机的查询接口发一次请求，失败返回 null。 */
    private Packet callPeer(Packet req) {
        return callPeer(req, 1500);
    }

    Packet callPeer(Packet req, int readTimeoutMs) {
        try (Socket s = Net.connect(topo.centerHost(role), topo.centerHost(peer), topo.centerApiPort(peer), 800)) {
            s.setSoTimeout(readTimeoutMs);
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            Wire.write(out, req);
            Packet p = Wire.read(in);
            return p.isOk() ? p : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** 备用主机：周期复制工作主机的报警台账、各分站最后序号和历史库增量。 */
    private void replicate() {
        while (running && !active) {
            Packet st = callPeer(Packet.of("STATUS"));
            Packet al = callPeer(Packet.of("ALARMS").put("since", 0));
            if (st != null && al != null && st.node("active").asBoolean()) {
                for (JsonNode x : st.node("stations")) {
                    replicaSeq.put(x.path("region").asInt(), x.path("lastSeq").asLong());
                }
                replicaAlarms = al.node("items");
                replicaAt = System.currentTimeMillis();
                syncHistory();
            }
            Pause.sleep(REPLICA_MS);
        }
    }

    /** 历史库增量复制；每 {@value #VERIFY_MS}ms 校验一次最近 2 小时（缺陷配置 noHistSync 下不复制）。 */
    private void syncHistory() {
        HistSync h = hist;
        if (h == null || mine.defects().noHistSync()) {
            return;
        }
        try {
            h.pull();
            long now = System.currentTimeMillis();
            if (now - lastVerify >= VERIFY_MS && !active) {
                lastVerify = now;
                h.verifyRecent(2, true);
            }
        } catch (SQLException | RuntimeException e) {
            Log.warn("历史库复制失败：" + e.getMessage());
        }
    }

    /** 备用主机：监听对端心跳，超过判定时间无心跳则接管。 */
    private void standby() {
        long detect = mine.defects().slowFailover() ? SLOW_DETECT_MS : DETECT_MS;
        events.add("热备", 0, "主机" + role + "处于备用状态，监听主机" + peer + "心跳，判定时间 " + detect / 1000 + "s，每 "
                + REPLICA_MS / 1000 + "s 复制报警台账与分站序号" + (hist == null ? "" : mine.defects().noHistSync() ? "（历史库不复制）" : "及历史库增量"));
        Thread.ofVirtual().name("ha-replicate").start(this::replicate);
        long lastBeat = System.currentTimeMillis();
        while (running && !active) {
            try (Socket s = Net.connect(topo.centerHost(role), topo.centerHost(peer), topo.centerHeartbeatPort(peer), 800)) {
                s.setSoTimeout(1000);
                BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                while (running) {
                    try {
                        if (r.readLine() == null) {
                            break;
                        }
                        lastBeat = System.currentTimeMillis();
                    } catch (SocketTimeoutException e) {
                        if (System.currentTimeMillis() - lastBeat >= detect) {
                            break;
                        }
                    }
                }
            } catch (IOException e) {
                // 连接失败按心跳丢失计时
            }
            if (System.currentTimeMillis() - lastBeat >= detect) {
                becomeActive("主机" + peer + "心跳中断 " + (System.currentTimeMillis() - lastBeat) / 1000 + "s，主机" + role + "接管");
                return;
            }
            Pause.sleep(300);
        }
    }

    private synchronized void becomeActive(String why) {
        if (active) {
            return;
        }
        active = true;
        activeSince = System.currentTimeMillis();
        events.add("热备", 0, why);
        try {
            hbServer = new ServerSocket();
            hbServer.setReuseAddress(true);
            hbServer.bind(new InetSocketAddress(InetAddress.getByName(topo.centerHost(role)),
                    topo.centerHeartbeatPort(role)), 8);
            Thread.ofVirtual().name("ha-heartbeat").start(this::heartbeatLoop);
        } catch (IOException e) {
            events.add("热备", 0, "心跳端口绑定失败：" + e.getMessage());
        }
        takeover.run(why, replicaAlarms == null ? null : new Replica(replicaAlarms, Map.copyOf(replicaSeq), replicaAt));
        Thread.ofPlatform().daemon().name("hist-backfill").start(this::backfillLoop);
    }

    /** 工作主机：每 {@value #BACKFILL_MS}ms 从备用主机补回本机缺少的历史数据（对端不在线时跳过）。 */
    private void backfillLoop() {
        while (running && active) {
            Pause.sleep(BACKFILL_MS);
            HistSync h = hist;
            if (h == null || mine.defects().noHistSync()) {
                continue;
            }
            try {
                h.backfill();
            } catch (SQLException | RuntimeException e) {
                Log.warn("历史库补回失败：" + e.getMessage());
            }
        }
    }

    private void heartbeatLoop() {
        while (running) {
            try {
                Socket s = hbServer.accept();
                Thread.ofVirtual().name("ha-heartbeat-conn").start(() -> {
                    try (s; PrintWriter w = new PrintWriter(s.getOutputStream(), true, StandardCharsets.UTF_8)) {
                        while (running && active) {
                            w.println("HB " + role + " " + System.currentTimeMillis());
                            if (w.checkError()) {
                                return;
                            }
                            Pause.sleep(HEARTBEAT_MS);
                        }
                    } catch (IOException ignored) {
                        // 备机断开
                    }
                });
            } catch (IOException e) {
                return;
            }
        }
    }

    @Override
    public void close() {
        running = false;
        try {
            if (hbServer != null) {
                hbServer.close();
            }
        } catch (IOException ignored) {
            // 关闭阶段
        }
    }
}
