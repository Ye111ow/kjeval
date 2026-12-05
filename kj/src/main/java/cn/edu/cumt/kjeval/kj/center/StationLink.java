package cn.edu.cumt.kjeval.kj.center;

import cn.edu.cumt.kjeval.common.Net;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.Topology;
import cn.edu.cumt.kjeval.kj.protocol.FrameType;
import cn.edu.cumt.kjeval.kj.protocol.KjCodec;
import cn.edu.cumt.kjeval.kj.protocol.KjFrame;
import cn.edu.cumt.kjeval.kj.protocol.KjFrameException;
import cn.edu.cumt.kjeval.kj.protocol.Sample;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * 中心站到一个分站的链路（主从轮询）。按巡检周期发送轮询帧并等待应答：
 * 连续 3 次无应答判定“分站不通”；发现采样序号缺口时请求续传；控制命令随轮询下发并等待确认。
 * 串行总线方式下各分站链路共用一个总线令牌，模拟 RS485 主从总线逐站轮询。
 * <p>误码容错：一帧应答校验失败（CRC、长度、类型或载荷与配置不符）时只丢弃该帧并立即重新轮询，计入“坏帧”而不计入通信失败；
 * 连续 {@value #BAD_LIMIT} 帧都坏才认为链路有问题并重建连接。缺陷配置 dropOnBadFrame 下，一帧坏帧就断开重连。
 * 任何意外的运行时异常都只结束本次连接，链路线程继续重连，不会因此永久停止轮询该分站。
 */
public final class StationLink {
    private static final int FAIL_LIMIT = 3;
    /** 连续坏帧上限，达到后重建链路。 */
    static final int BAD_LIMIT = 5;
    /** 周期对时间隔。 */
    static final long SYNC_INTERVAL_MS = 60_000;
    private final CenterStation center;
    private final MineConfig mine;
    private final RegionConfig region;
    private final Topology topo;
    private final RealtimeStore.StationState state;
    private final BlockingQueue<int[]> commands = new LinkedBlockingQueue<>();
    private volatile boolean running = true;
    private volatile Socket socket;
    private int seq;
    private int consecutiveFailures;
    private int consecutiveBad;

    StationLink(CenterStation center, MineConfig mine, RegionConfig region) {
        this.center = center;
        this.mine = mine;
        this.region = region;
        this.topo = mine.topology();
        this.state = center.store().state(region.id());
    }

    /** 排队一条控制命令：relayIndex，cut=true 断电。 */
    public void command(int relayIndex, boolean cut) {
        commands.add(new int[]{relayIndex, cut ? 0 : 1});
    }

    public void start() {
        Thread.ofPlatform().daemon().name("link-" + region.id()).start(this::run);
    }

    public void stop() {
        running = false;
        Socket s = socket;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
                // 关闭阶段
            }
        }
    }

    private void run() {
        while (running) {
            try (Socket s = Net.connect(topo.centerHost(center.role()), topo.linkHost(region.id()),
                    topo.linkPort(region.id()), 2000)) {
                socket = s;
                s.setTcpNoDelay(true);
                if (!mine.defects().noReadTimeout()) {
                    s.setSoTimeout((int) Math.min(1500, mine.pollMs()));
                }
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
                BufferedOutputStream out = new BufferedOutputStream(s.getOutputStream());
                state.connects++;
                consecutiveBad = 0;
                timeSync(in, out);
                pollLoop(in, out);
            } catch (IOException e) {
                failure("链路异常：" + e.getMessage());
                sleep(Math.min(1000, mine.pollMs()));
            } catch (RuntimeException e) {
                // 防御：解析或处理中出现意料之外的异常时，只结束本次连接，线程继续重连
                failure("内部错误：" + e);
                center.events().add("通信", region.id(), "分站" + region.stationNo() + "链路处理出现内部错误，已重建连接：" + e);
                sleep(Math.min(1000, mine.pollMs()));
            }
        }
    }

    private void pollLoop(DataInputStream in, BufferedOutputStream out) throws IOException {
        while (running && center.active()) {
            long t0 = System.currentTimeMillis();
            boolean serial = center.serialBus();
            if (serial) {
                // 串行总线：取得总线使用权后才能与本分站通信（公平排队，即按顺序逐站轮询）
                center.bus().acquireUninterruptibly();
            }
            try {
                if (!transact(in, out, serial)) {
                    continue;
                }
            } finally {
                if (serial) {
                    center.bus().release();
                }
            }
            sleepUntil(t0 + mine.pollMs());
        }
    }

    /** 一次轮询事务：下发排队的控制命令，发送轮询帧并处理应答。返回 false 表示应答不是数据帧，立即重新轮询（不等待巡检周期）。 */
    private boolean transact(DataInputStream in, BufferedOutputStream out, boolean serial) throws IOException {
        if (System.currentTimeMillis() - state.clockSyncedAt >= SYNC_INTERVAL_MS) {
            timeSync(in, out);
        }
        int[] cmd;
        while ((cmd = commands.poll()) != null) {
            KjCodec.write(out, new KjFrame(FrameType.CTRL, station(), ++seq & 0xFFFF, new byte[]{(byte) cmd[0], (byte) cmd[1]}));
            KjFrame ack;
            try {
                ack = read(in);
            } catch (KjFrameException e) {
                badFrame(e);
                continue;
            }
            if (ack.type() == FrameType.CTRL_ACK) {
                center.events().add("控制", region.id(), "分站确认" + (cmd[1] == 0 ? "断电" : "复电") + "命令："
                        + region.relays().get(cmd[0]).id());
            }
        }
        // 串行总线速率低，只取最新一条采样（have=0），不做断线续传
        byte[] have = ByteBuffer.allocate(4).putInt(serial ? 0 : (int) state.lastSeq).array();
        KjCodec.write(out, new KjFrame(FrameType.POLL, station(), ++seq & 0xFFFF, have));
        KjFrame f;
        List<Sample> samples;
        try {
            f = read(in);
            if (f.type() != FrameType.DATA) {
                return false;
            }
            samples = decodeSamples(f.payload(), false);
        } catch (SocketTimeoutException e) {
            failure("轮询超时");
            return true;
        } catch (KjFrameException e) {
            badFrame(e);
            return false;
        }
        consecutiveBad = 0;
        Sample s = null;
        for (Sample x : samples) {
            s = x;
            if (center.store().put(region.id(), x)) {
                center.archive(region, x);
            }
        }
        int count = samples.size();
        if (s == null) {
            return false;
        }
        long last = state.lastSeq;
        if (!serial && last == 0 && s.seq() > 1) {
            resync(in, out, Math.max(1, s.seq() - 120), s.seq() - 1);
        } else if (!serial && last > 0 && count == 1 && s.seq() > last + 1) {
            resync(in, out, last + 1, s.seq() - 1);
        }
        success(s);
        state.lastSeq = Math.max(state.lastSeq, s.seq());
        return true;
    }

    /**
     * 对时：先查询，按 NTP 的四时刻法算出分站时钟偏差 θ=((t2−t1)+(t3−t4))/2 和往返时延 δ=(t4−t1)−(t3−t2)；
     * 再下发校正；最后再查询一次，得到校正后的残差。结果记入分站状态并写事件。
     */
    private void timeSync(DataInputStream in, BufferedOutputStream out) throws IOException {
        long[] q1 = timeQuery(in, out);
        if (q1 == null) {
            return;
        }
        ByteArrayOutputStream b = KjCodec.buffer();
        DataOutputStream o = new DataOutputStream(b);
        o.writeByte(1);
        o.writeLong(q1[0]);
        KjCodec.write(out, new KjFrame(FrameType.TIME, station(), ++seq & 0xFFFF, b.toByteArray()));
        try {
            read(in);
        } catch (KjFrameException e) {
            badFrame(e);
        }
        long[] q2 = timeQuery(in, out);
        if (q2 == null) {
            return;
        }
        state.clockOffsetMs = q1[0];
        state.clockResidualMs = q2[0];
        state.clockRttMs = q2[1];
        state.clockSyncedAt = System.currentTimeMillis();
        if (Math.abs(q1[0]) >= 100 || Math.abs(q2[0]) >= 100) {
            center.events().add("对时", region.id(), "分站" + region.stationNo() + "时钟偏差 " + q1[0] + "ms，校正后残差 "
                    + q2[0] + "ms，往返 " + q2[1] + "ms");
        }
    }

    /** 一次对时查询，返回 {偏差, 往返时延}；应答格式不对时返回 null。 */
    private long[] timeQuery(DataInputStream in, BufferedOutputStream out) throws IOException {
        ByteArrayOutputStream b = KjCodec.buffer();
        DataOutputStream o = new DataOutputStream(b);
        o.writeByte(0);
        long t1 = System.currentTimeMillis();
        o.writeLong(t1);
        KjCodec.write(out, new KjFrame(FrameType.TIME, station(), ++seq & 0xFFFF, b.toByteArray()));
        KjFrame ack;
        try {
            ack = read(in);
        } catch (KjFrameException e) {
            badFrame(e);
            return null;
        }
        long t4 = System.currentTimeMillis();
        if (ack.type() != FrameType.TIME_ACK || ack.payload().length < 24) {
            return null;
        }
        DataInputStream p = new DataInputStream(new ByteArrayInputStream(ack.payload()));
        p.readLong();
        long t2 = p.readLong();
        long t3 = p.readLong();
        return new long[]{((t2 - t1) + (t3 - t4)) / 2, (t4 - t1) - (t3 - t2)};
    }

    private KjFrame read(DataInputStream in) throws IOException {
        return mine.defects().naiveFraming() ? KjCodec.readNaive(in) : KjCodec.read(in);
    }

    /**
     * 解析 DATA / HISTORY 载荷中的采样（HISTORY 在数量之后多一个“最后一批”标志字节），并按区域配置校验测点数与断电器数。
     * 载荷不完整、数量与长度不符时抛出 KjFrameException。
     */
    private List<Sample> decodeSamples(byte[] payload, boolean history) throws KjFrameException {
        try {
            DataInputStream p = new DataInputStream(new ByteArrayInputStream(payload));
            int count = p.readUnsignedShort();
            if (history) {
                p.readBoolean();
            }
            List<Sample> out = new ArrayList<>(Math.min(count, 1024));
            for (int i = 0; i < count; i++) {
                out.add(Sample.read(p, region.points().size(), region.relays().size()));
            }
            if (p.available() > 0) {
                throw new KjFrameException("载荷多出 " + p.available() + " 字节");
            }
            return out;
        } catch (KjFrameException e) {
            throw e;
        } catch (IOException e) {
            throw new KjFrameException("载荷不完整：" + e.getMessage());
        }
    }

    /** 记录一帧坏帧；缺陷配置下或连续坏帧过多时抛出 IOException 以重建链路。 */
    private void badFrame(KjFrameException e) throws IOException {
        state.badFrames++;
        consecutiveBad++;
        if (state.badFrames == 1 || consecutiveBad == 1) {
            center.events().add("通信", region.id(), "分站" + region.stationNo() + "应答校验失败（" + e.getMessage() + "），已丢弃该帧"
                    + (mine.defects().dropOnBadFrame() ? "并断开链路" : "，重新轮询"));
        }
        if (mine.defects().dropOnBadFrame()) {
            throw new IOException("应答校验失败，断开链路（缺陷配置）：" + e.getMessage());
        }
        if (consecutiveBad >= BAD_LIMIT) {
            throw new IOException("连续 " + BAD_LIMIT + " 帧校验失败：" + e.getMessage());
        }
    }

    private void resync(DataInputStream in, BufferedOutputStream out, long from, long to) throws IOException {
        ByteArrayOutputStream b = KjCodec.buffer();
        DataOutputStream o = new DataOutputStream(b);
        o.writeInt((int) from);
        o.writeInt((int) to);
        KjCodec.write(out, new KjFrame(FrameType.RESYNC, station(), ++seq & 0xFFFF, b.toByteArray()));
        int got = 0;
        int fresh = 0;
        while (true) {
            KjFrame f = read(in);
            if (f.type() != FrameType.HISTORY) {
                continue;
            }
            List<Sample> batch;
            boolean lastBatch;
            try {
                batch = decodeSamples(f.payload(), true);
                lastBatch = f.payload()[2] != 0;
            } catch (KjFrameException e) {
                // 续传批次损坏：放弃本次续传，重建链路后会按序号缺口重新请求
                badFrame(e);
                throw new IOException("续传数据校验失败：" + e.getMessage());
            }
            for (Sample s : batch) {
                got++;
                if (center.store().put(region.id(), s)) {
                    fresh++;
                    center.archive(region, s);
                }
            }
            if (lastBatch) {
                break;
            }
        }
        state.resynced += fresh;
        center.events().add("续传", region.id(), "请求补传序号 " + from + "~" + to + "（" + (to - from + 1) + " 条），收到 "
                + got + " 条，新增 " + fresh + " 条");
    }

    private void success(Sample s) {
        long now = System.currentTimeMillis();
        state.polls++;
        state.lastReplyAt = now;
        state.latest = s;
        state.latestReceivedAt = now;
        consecutiveFailures = 0;
        if (!state.online) {
            state.online = true;
            state.since = now;
            center.events().add("通信", region.id(), "分站" + region.stationNo() + (state.polls <= 1 ? "上线" : "通信恢复"));
            center.alarms().onStation(region.id(), true, now, center.events());
        }
        center.onSample(region, s, now);
    }

    private void failure(String why) {
        state.failures++;
        consecutiveFailures++;
        if (consecutiveFailures >= FAIL_LIMIT && state.online) {
            long now = System.currentTimeMillis();
            state.online = false;
            state.since = now;
            center.events().add("通信", region.id(), "分站" + region.stationNo() + "不通（连续" + FAIL_LIMIT + "次无应答，" + why + "）");
            center.alarms().onStation(region.id(), false, now, center.events());
        } else if (consecutiveFailures == FAIL_LIMIT && !state.online && state.polls == 0) {
            center.alarms().onStation(region.id(), false, System.currentTimeMillis(), center.events());
        }
    }

    private int station() {
        return Integer.parseInt(region.stationNo());
    }

    private static void sleepUntil(long t) {
        sleep(t - System.currentTimeMillis());
    }

    private static void sleep(long ms) {
        if (ms <= 0) {
            return;
        }
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
