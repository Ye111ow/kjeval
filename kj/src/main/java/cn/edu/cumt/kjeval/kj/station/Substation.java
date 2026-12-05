package cn.edu.cumt.kjeval.kj.station;

import cn.edu.cumt.kjeval.common.AccessPolicy;
import cn.edu.cumt.kjeval.common.Args;
import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.common.Log;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.common.Wire;
import cn.edu.cumt.kjeval.datasource.Quality;
import cn.edu.cumt.kjeval.datasource.Reading;
import cn.edu.cumt.kjeval.datasource.hw.HwConfig;
import cn.edu.cumt.kjeval.kj.model.Defects;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.RelayConfig;
import cn.edu.cumt.kjeval.kj.model.Topology;
import cn.edu.cumt.kjeval.kj.protocol.Sample;
import cn.edu.cumt.kjeval.kj.protocol.Status;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 井下监控分站（仿真）。
 * <ul>
 *   <li>就地控制（每 200ms）：甲烷达到断电浓度即断电并闭锁，低于复电浓度自动复电；传感器故障闭锁；甲烷风电闭锁。
 *   依据《煤矿安全规程》(2025)第 528 条“采掘工作面甲烷超限报警、甲烷电闭锁和风电闭锁控制功能必须由现场设备完成”；</li>
 *   <li>每秒采样一次写入本地缓存；与中心站通信中断期间继续缓存，恢复后按序号续传；</li>
 *   <li>数据端口：响应中心站的轮询、控制、续传、对时；</li>
 *   <li>测试接口：供测评平台注入浓度（模拟通标准气样）、制造传感器断线和馈电卡滞，并推送断电器动作事件。</li>
 * </ul>
 */
public final class Substation implements AutoCloseable {
    private static final long TICK_MS = 200;
    private static final long FEED_DELAY_MS = 300;
    private static final int BUFFER_CAPACITY = 7200;
    /** 一次轮询应答最多附带的采样条数；缺口更大时由中心站发起续传。 */

    private final MineConfig mine;
    private final RegionConfig region;
    private final Defects defects;
    private final Topology topo;
    private final SourceBinding sources;
    private final int n;
    private final float[] values;
    private final byte[] status;
    private final boolean[] valid;
    private final Map<String, Double> overlay = new ConcurrentHashMap<>();
    private final Set<String> faults = ConcurrentHashMap.newKeySet();
    /** 就地控制逻辑（断电原因集合、局扇闭锁）。 */
    private final LocalLogic logic;
    private final boolean[] power;
    private final boolean[] feed;
    private final long[] feedChangeAt;
    private final Set<String> feedStuck = ConcurrentHashMap.newKeySet();
    private final Set<String> remoteCut = ConcurrentHashMap.newKeySet();
    private final Deque<Sample> buffer = new ArrayDeque<>();
    private long sampleSeq;
    private volatile long lastPoll;
    /** 分站时钟（含模拟的初始误差与对时校正）。 */
    private final StationClock clock;
    private volatile boolean uplinkLost = true;
    private final List<DataOutputStream> subscribers = new CopyOnWriteArrayList<>();
    private volatile Socket activeLink;
    private volatile boolean running = true;
    private ServerSocket dataServer;
    private ServerSocket testServer;
    /** 测试接口来源地址白名单（测试接口可注入数据、模拟故障，只对测评网段开放）。 */
    private final AccessPolicy access;

    /** 是否开放测试接口（注入测点值、模拟故障）。测评台架开启，现场部署应关闭。 */
    private volatile boolean testHooks = true;

    /** 设置是否开放测试接口，须在 start 之前调用。 */
    public Substation testHooks(boolean on) {
        this.testHooks = on;
        return this;
    }

    public Substation(MineConfig mine, int regionId, String modbus) {
        this(mine, regionId, modbus, HwConfig.empty());
    }

    /** hw：硬件接入配置（设备模板、设备、测点与断电器绑定），为空时全部使用数据集回放与模拟。 */
    public Substation(MineConfig mine, int regionId, String modbus, HwConfig hw) {
        this.mine = mine;
        this.region = mine.region(regionId);
        this.defects = mine.defects();
        this.topo = mine.topology();
        this.access = AccessPolicy.forMode(topo.lab());
        this.clock = new StationClock(StationClock.simulatedSkew(regionId));
        this.sources = new SourceBinding(region, mine.replaySpeed(), 42, modbus, hw);
        this.n = region.points().size();
        this.values = new float[n];
        this.status = new byte[n];
        this.valid = new boolean[n];
        int m = region.relays().size();
        this.power = new boolean[m];
        this.feed = new boolean[m];
        this.feedChangeAt = new long[m];
        this.logic = new LocalLogic(region);
        for (int i = 0; i < m; i++) {
            power[i] = true;
            feed[i] = true;
        }
    }

    static void log(String msg) {
        Log.info(msg);
    }

    public void start() throws Exception {
        sources.start();
        String host = topo.stationHost(region.id());
        dataServer = bind(host, topo.stationDataPort(region.id()));
        testServer = testHooks ? bind(host, topo.stationTestPort(region.id())) : null;
        log("分站 " + region.stationNo() + "（" + region.name() + "）启动：数据端口 " + host + ":" + topo.stationDataPort(region.id())
                + "，测试接口 " + topo.stationTestPort(region.id()) + (defects.any() ? "，缺陷配置 " + defects : "，合规配置"));
        sources.provenance().forEach(p -> log("数据来源 · " + p));
        Thread.ofPlatform().daemon().name("logic").start(this::logicLoop);
        Thread.ofPlatform().daemon().name("sampler").start(this::sampleLoop);
        LinkPort link = new LinkPort(this, defects, clock, Integer.parseInt(region.stationNo()));
        Thread.ofVirtual().name("station-data-accept").start(() -> acceptLoop(dataServer, link::serve));
        if (testServer != null) {
            TestPort port = new TestPort(this, access);
            Thread.ofVirtual().name("station-test-accept").start(() -> acceptLoop(testServer, port::serve));
        } else {
            log("测试接口未开启（--test-hooks false）");
        }
    }

    private static ServerSocket bind(String host, int port) throws IOException {
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress(InetAddress.getByName(host), port), 16);
        return s;
    }

    private interface Handler {
        void handle(Socket s);
    }

    private void acceptLoop(ServerSocket server, Handler h) {
        while (running) {
            try {
                Socket s = server.accept();
                s.setTcpNoDelay(true);
                Thread.ofVirtual().name("station-conn").start(() -> h.handle(s));
            } catch (IOException e) {
                return;
            }
        }
    }

    // ===================== 就地逻辑 =====================

    private void logicLoop() {
        while (running) {
            long t0 = System.currentTimeMillis();
            try {
                tick(t0);
            } catch (RuntimeException e) {
                log("逻辑运算出错：" + e);
            }
            long sleep = TICK_MS - (System.currentTimeMillis() - t0);
            if (sleep > 0) {
                sleepQuiet(sleep);
            }
        }
    }

    private synchronized void tick(long now) {
        Map<String, Reading> r = sources.read();
        for (int i = 0; i < n; i++) {
            PointConfig p = region.points().get(i);
            Reading rd = r.get(p.id());
            Double ov = overlay.get(p.id());
            boolean overRange = ov == null && rd != null && rd.quality() == Quality.OVER_RANGE;
            boolean fault = faults.contains(p.id()) || ((rd == null || !rd.valid()) && ov == null && !overRange);
            double v = ov != null ? ov : (rd == null ? Double.NaN : rd.value());
            int st = 0;
            boolean ok;
            if (overRange) {
                // 设备报告超量程（如 4～20mA 信号高于 20.5mA）：按超量程与传感器故障处理，执行故障闭锁
                st |= Status.OVER_RANGE | Status.SENSOR_FAULT;
                ok = false;
            } else if (fault) {
                st |= Status.SENSOR_FAULT;
                v = Double.NaN;
                ok = false;
            } else if (v < p.kind().low() || v > p.kind().high()) {
                st |= Status.OVER_RANGE | Status.SENSOR_FAULT;
                ok = false;
            } else {
                ok = true;
            }
            if (ok && p.thresholds() != null && v >= p.thresholds().alarm()) {
                st |= Status.ALARM;
            }
            if (ov != null) {
                st |= Status.CALIBRATE;
            }
            values[i] = (float) v;
            valid[i] = ok;
            status[i] = (byte) st;
        }
        if (!defects.noLocalControl()) {
            logic.evaluate(values, valid);
        }
        applyRelays(now);
    }

    private void applyRelays(long now) {
        for (int k = 0; k < power.length; k++) {
            RelayConfig rc = region.relays().get(k);
            boolean want = logic.wantPower(k, remoteCut.contains(rc.id()));
            if (want != power[k]) {
                power[k] = want;
                feedChangeAt[k] = now + FEED_DELAY_MS;
                List<String> why = new ArrayList<>(logic.reasons(k));
                if (remoteCut.contains(rc.id())) {
                    why.add("中心站命令");
                }
                if (rc.fanRelay() && logic.fanLocked()) {
                    why.add("局扇闭锁");
                }
                log((want ? "复电 " : "断电 ") + rc.id() + " " + rc.name() + (want ? "" : "，原因 " + why));
                if (sources.hasRelayOutput(rc.id())) {
                    // 写硬件开关量输出（回读确认）；放到虚拟线程，避免阻塞 200ms 就地逻辑周期
                    String rid = rc.id();
                    Thread.ofVirtual().name("station-subscriber").start(() -> {
                        if (!sources.writeRelay(rid, want)) {
                            log("断电器 " + rid + " 硬件输出" + (want ? "复电" : "断电") + "失败或回读不一致，按设备故障处理");
                        }
                    });
                }
                push(Packet.of("RELAY").put("region", region.id()).put("relay", rc.id()).put("power", want)
                        .put("reasons", String.join(",", why)).put("t", now));
            }
            Boolean hwFeed = sources.relayFeedback(rc.id());
            if (hwFeed != null) {
                // 馈电接了硬件输入：以设备回读为准
                if (feed[k] != hwFeed) {
                    feed[k] = hwFeed;
                    push(Packet.of("FEED").put("region", region.id()).put("relay", rc.id()).put("feed", feed[k]).put("t", now));
                }
            } else if (!feedStuck.contains(rc.id()) && feed[k] != power[k] && now >= feedChangeAt[k]) {
                feed[k] = power[k];
                push(Packet.of("FEED").put("region", region.id()).put("relay", rc.id()).put("feed", feed[k]).put("t", now));
            }
        }
        for (int i = 0; i < n; i++) {
            PointConfig p = region.points().get(i);
            for (String rid : p.cutRelays()) {
                if (!power[region.relayIndex(rid)] && (status[i] & Status.ALARM) != 0) {
                    status[i] |= Status.CUT;
                }
            }
        }
    }

    private synchronized Sample snapshot(long seq, long now) {
        byte[] rel = new byte[power.length];
        for (int k = 0; k < power.length; k++) {
            int b = (power[k] ? Status.RELAY_POWER : 0) | (feed[k] ? Status.RELAY_FEED : 0);
            if (region.relays().get(k).fanRelay() && logic.fanLocked()) {
                b |= Status.RELAY_FAN_LOCK;
            }
            rel[k] = (byte) b;
        }
        return new Sample(seq, clock.now(), values.clone(), status.clone(), rel);
    }

    private void sampleLoop() {
        while (running) {
            long now = System.currentTimeMillis();
            Sample s;
            synchronized (this) {
                s = snapshot(++sampleSeq, now);
                buffer.addLast(s);
                while (buffer.size() > BUFFER_CAPACITY) {
                    buffer.removeFirst();
                }
            }
            boolean lost = now - lastPoll > 3 * mine.pollMs();
            if (lost != uplinkLost) {
                uplinkLost = lost;
                log(lost ? "与中心站通信中断，就地控制继续运行，数据写入本地缓存" : "与中心站通信恢复");
                push(Packet.of("UPLINK").put("region", region.id()).put("lost", lost).put("t", now));
            }
            sleepQuiet(1000 - (System.currentTimeMillis() - now) % 1000);
        }
    }

    // ===================== 数据端口（由 LinkPort 调用） =====================

    /** 新的中心站连接取代旧连接。 */
    void replaceLink(Socket s) {
        Socket old = activeLink;
        activeLink = s;
        if (old != null) {
            try {
                old.close();
            } catch (IOException ignored) {
                // 旧连接被新的中心站连接取代
            }
        }
    }

    boolean isActiveLink(Socket s) {
        return activeLink == s;
    }

    void touchPoll() {
        lastPoll = System.currentTimeMillis();
    }

    /** 轮询应答：have 之后的新采样（最多 batch 条）；缺口更大或尚无记录时只返回最新一条。 */
    synchronized List<Sample> samplesAfter(long have, int batch) {
        List<Sample> send = new ArrayList<>();
        Sample latest = buffer.isEmpty() ? snapshot(0, System.currentTimeMillis()) : buffer.peekLast();
        if (have > 0 && latest.seq() > have && latest.seq() - have <= batch) {
            for (Sample x : buffer) {
                if (x.seq() > have) {
                    send.add(x);
                }
            }
        } else {
            send.add(latest);
        }
        return send;
    }

    /** 续传：本地缓冲中序号在 [from, to] 的采样。 */
    synchronized List<Sample> history(long from, long to) {
        List<Sample> hist = new ArrayList<>();
        for (Sample x : buffer) {
            if (x.seq() >= from && x.seq() <= to) {
                hist.add(x);
            }
        }
        return hist;
    }

    /** 执行中心站下发的异地断电或复电命令。 */
    /** 中心站的异地控制命令；断电器序号越界时忽略并返回 false。 */
    boolean remoteCommand(int relay, boolean cut) {
        if (relay < 0 || relay >= region.relays().size()) {
            log("收到无效的控制命令：断电器序号 " + relay + " 不存在，已忽略");
            return false;
        }
        String rid = region.relays().get(relay).id();
        if (cut) {
            remoteCut.add(rid);
        } else {
            remoteCut.remove(rid);
        }
        log("收到中心站控制命令：" + (cut ? "断电 " : "复电 ") + rid);
        synchronized (this) {
            applyRelays(System.currentTimeMillis());
        }
        return true;
    }

    // ===================== 测试接口 =====================

    boolean running() {
        return running;
    }

    int regionId() {
        return region.id();
    }

    void inject(String pid, double value) {
        region.point(pid);
        overlay.put(pid, value);
        log("测试注入：" + pid + " = " + value);
    }

    void clearInjection(String pid) {
        if (pid == null) {
            overlay.clear();
            faults.clear();
            feedStuck.clear();
        } else {
            overlay.remove(pid);
            faults.remove(pid);
        }
    }

    void sensorFault(String pid, boolean on) {
        region.point(pid);
        if (on) {
            faults.add(pid);
        } else {
            faults.remove(pid);
        }
        log("测试：传感器 " + pid + (on ? " 断线" : " 恢复"));
    }

    /** 启停局部通风机；局扇被闭锁时拒绝启动，返回 false。 */
    boolean fan(boolean on) {
        if (on && logic.fanLocked()) {
            return false;
        }
        sources.sim().setSwitch("JF1", on);
        log("测试：局部通风机" + (on ? "启动" : "停止"));
        return true;
    }

    void feedStuck(String rid, boolean on) {
        if (on) {
            feedStuck.add(rid);
        } else {
            feedStuck.remove(rid);
        }
        log("测试：馈电传感器 " + rid + (on ? " 卡滞" : " 恢复"));
    }

    void subscribe(DataOutputStream out) {
        subscribers.add(out);
    }

    void dropDeadSubscribers() {
        subscribers.removeIf(o -> {
            try {
                o.flush();
                return false;
            } catch (IOException e) {
                return true;
            }
        });
    }

    synchronized Packet state() {
        ObjectNode root = Json.MAPPER.createObjectNode();
        root.put("region", region.id()).put("name", region.name()).put("uplinkLost", uplinkLost)
                .put("fanLocked", logic.fanLocked()).put("bufferSize", buffer.size()).put("seq", sampleSeq)
                .put("dataTime", sources.dataTime());
        ArrayNode pts = root.putArray("points");
        for (int i = 0; i < n; i++) {
            pts.addObject().put("id", region.points().get(i).id()).put("value", values[i]).put("status", status[i] & 0xFF)
                    .put("valid", valid[i]);
        }
        ArrayNode rel = root.putArray("relays");
        for (int k = 0; k < power.length; k++) {
            rel.addObject().put("id", region.relays().get(k).id()).put("power", power[k]).put("feed", feed[k])
                    .put("reasons", String.join(",", logic.reasons(k)));
        }
        ArrayNode prov = root.putArray("provenance");
        sources.provenance().forEach(prov::add);
        return Packet.ok().putNode("state", root);
    }

    private void push(Packet p) {
        for (DataOutputStream o : subscribers) {
            try {
                Wire.write(o, p);
            } catch (IOException e) {
                subscribers.remove(o);
            }
        }
    }

    static void sleepQuiet(long ms) {
        try {
            Thread.sleep(Math.max(1, ms));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        running = false;
        try {
            dataServer.close();
            if (testServer != null) {
                testServer.close();
            }
        } catch (IOException ignored) {
            // 关闭阶段
        }
        sources.close();
    }

    /**
     * 用法：Substation --config config/mine-dev.json --region 18 [--defects all|none|名称,名称] [--modbus host:port]
     * [--hardware config/hw-dev.json]
     * [--test-hooks true|false]（默认 false：不开放测试接口；测评台架启动脚本传 true）
     */
    public static void main(String[] args) throws Exception {
        Args a = Args.parse(args);
        MineConfig mine = Json.read(Path.of(a.get("config", "config/mine-dev.json")), MineConfig.class);
        mine = mine.withDefects(DefectArgs.parse(a.get("defects", "none")));
        Log.init("station-" + a.get("region", "18"));
        HwConfig hw = a.has("hardware")
                ? HwConfig.load(Path.of(a.get("hardware")))
                : HwConfig.empty();
        Substation s = new Substation(mine, Integer.parseInt(a.get("region", "18")), a.get("modbus"), hw)
                .testHooks(Boolean.parseBoolean(a.get("test-hooks", "false")));
        s.start();
        Thread.currentThread().join();
    }

    /** 硬件设备运行状态与最近的控制命令（测试接口 HW 查询用）。 */
    Map<String, Object> hardwareStatus() {
        var h = sources.hardware();
        Map<String, Object> m = new LinkedHashMap<>();
        if (h == null) {
            return m;
        }
        for (var r : h.runners()) {
            m.put(r.spec().id(), Map.of("status", r.status(), "commands", r.commands()));
        }
        return m;
    }

    /** 当前读数是否有效（用于测试）。 */
    synchronized boolean[] validity() {
        return valid.clone();
    }

    /** 当前断电器原因集合（用于测试）。 */
    synchronized List<Set<String>> reasons() {
        List<Set<String>> out = new ArrayList<>();
        for (int k = 0; k < region.relays().size(); k++) {
            out.add(logic.reasons(k));
        }
        return out;
    }
}
