package cn.edu.cumt.kjeval.kj.station;

import cn.edu.cumt.kjeval.kj.model.Defects;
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
import java.util.List;

/**
 * 分站数据端口：处理中心站发来的 KJ 帧（主从方式，分站只应答不主动发送）。
 * <ul>
 *   <li>POLL：载荷为中心站已收到的最后序号，返回其后的新采样（最多 10 条），缺口更大时只返回最新一条；</li>
 *   <li>CTRL：异地断电或复电命令，执行后应答 CTRL_ACK；</li>
 *   <li>RESYNC：按序号区间从本地缓冲中分批回送历史采样（断线续传）；</li>
 *   <li>TIME：对时，查询或按中心站测得的偏差校正时钟。</li>
 * </ul>
 * 新的中心站连接会取代旧连接（主备切换后由新的工作主机连接）。
 */
final class LinkPort {
    static final int POLL_BATCH = 10;
    /** 连续坏帧上限，达到后断开连接。 */
    static final int BAD_LIMIT = 5;
    private static final int HISTORY_BATCH = 200;
    private final Substation st;
    private final Defects defects;
    private final StationClock clock;
    private final int station;

    LinkPort(Substation st, Defects defects, StationClock clock, int station) {
        this.st = st;
        this.defects = defects;
        this.clock = clock;
        this.station = station;
    }

    void serve(Socket s) {
        st.replaceLink(s);
        Substation.log("中心站已连接：" + s.getRemoteSocketAddress());
        try (s; DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
             BufferedOutputStream out = new BufferedOutputStream(s.getOutputStream())) {
            int bad = 0;
            while (st.running()) {
                KjFrame f;
                try {
                    f = KjCodec.read(in);
                    bad = 0;
                } catch (KjFrameException e) {
                    // 单帧误码：丢弃并从同步头之后重新找帧；连续多帧出错才断开
                    bad++;
                    if (bad == 1) {
                        Substation.log("收到校验失败的帧（" + e.getMessage() + "），已丢弃");
                    }
                    if (bad >= BAD_LIMIT) {
                        throw new IOException("连续 " + BAD_LIMIT + " 帧校验失败");
                    }
                    continue;
                }
                st.touchPoll();
                switch (f.type()) {
                    case POLL -> {
                        long have = f.payload().length >= 4
                                ? new DataInputStream(new ByteArrayInputStream(f.payload())).readInt() & 0xFFFFFFFFL : 0;
                        List<Sample> send = st.samplesAfter(have, POLL_BATCH);
                        ByteArrayOutputStream b = KjCodec.buffer();
                        DataOutputStream o = new DataOutputStream(b);
                        o.writeShort(send.size());
                        for (Sample x : send) {
                            x.write(o);
                        }
                        KjCodec.write(out, new KjFrame(FrameType.DATA, station, f.seq(), b.toByteArray()));
                    }
                    case CTRL -> {
                        if (f.payload().length < 2) {
                            Substation.log("控制命令载荷不完整，已忽略");
                            continue;
                        }
                        int relay = f.payload()[0] & 0xFF;
                        boolean cut = (f.payload()[1] & 0xFF) == 0;
                        boolean ok = st.remoteCommand(relay, cut);
                        KjCodec.write(out, new KjFrame(FrameType.CTRL_ACK, station, f.seq(), new byte[]{(byte) relay, (byte) (ok ? 1 : 0)}));
                    }
                    case RESYNC -> {
                        if (f.payload().length < 8) {
                            Substation.log("续传请求载荷不完整，已忽略");
                            continue;
                        }
                        DataInputStream p = new DataInputStream(new ByteArrayInputStream(f.payload()));
                        long from = p.readInt() & 0xFFFFFFFFL;
                        long to = p.readInt() & 0xFFFFFFFFL;
                        List<Sample> hist = defects.noResume() ? List.of() : st.history(from, to);
                        sendHistory(out, f.seq(), hist);
                        Substation.log("续传请求 " + from + "~" + to + "，发送 " + hist.size() + " 条"
                                + (defects.noResume() ? "（缺陷配置：不续传）" : ""));
                    }
                    case TIME -> KjCodec.write(out, new KjFrame(FrameType.TIME_ACK, station, f.seq(), timeSync(f.payload())));
                    default -> {
                    }
                }
            }
        } catch (IOException e) {
            if (st.isActiveLink(s)) {
                Substation.log("与中心站的连接断开：" + e.getMessage());
            }
        }
    }

    private void sendHistory(BufferedOutputStream out, int seq, List<Sample> hist) throws IOException {
        int i = 0;
        do {
            int end = Math.min(hist.size(), i + HISTORY_BATCH);
            ByteArrayOutputStream b = KjCodec.buffer();
            DataOutputStream o = new DataOutputStream(b);
            o.writeShort(end - i);
            o.writeBoolean(end >= hist.size());
            for (int k = i; k < end; k++) {
                hist.get(k).write(o);
            }
            KjCodec.write(out, new KjFrame(FrameType.HISTORY, station, seq, b.toByteArray()));
            i = end;
        } while (i < hist.size());
    }

    /**
     * 对时（两步法）。TIME 载荷：1 字节方式（0 查询，1 校正）+ 8 字节数值。
     * 查询：数值为中心站发送时刻 t1，分站回送 t1、收到时刻 t2、回复时刻 t3（均为分站时钟），中心站据此算出偏差与往返时延；
     * 校正：数值为中心站算出的偏差，分站据此调整时钟后回送同样格式的三个时刻。
     */
    private byte[] timeSync(byte[] payload) throws IOException {
        long t2 = clock.now();
        long t1 = 0;
        if (payload.length >= 9) {
            DataInputStream p = new DataInputStream(new ByteArrayInputStream(payload));
            int mode = p.readUnsignedByte();
            long v = p.readLong();
            if (mode == 0) {
                t1 = v;
            } else if (!defects.noTimeSync()) {
                clock.adjust(v);
                t2 = clock.now();
                Substation.log("对时：按中心站测得的偏差 " + v + "ms 校正时钟");
            } else {
                Substation.log("对时：收到校正命令（偏差 " + v + "ms），缺陷配置下未执行");
            }
        }
        ByteArrayOutputStream b = KjCodec.buffer();
        DataOutputStream o = new DataOutputStream(b);
        o.writeLong(t1);
        o.writeLong(t2);
        o.writeLong(clock.now());
        return b.toByteArray();
    }
}
