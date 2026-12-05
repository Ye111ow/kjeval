package cn.edu.cumt.kjeval.kj.protocol;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;

/**
 * 分站—中心站链路帧格式（模拟厂商私有协议，各厂实际格式未公开）：
 * <pre>
 * +------+------+---------+------+------+--------+---------+--------+
 * | 0x55 | 0xAA | 长度 2B | 类型 | 分站 | 序号2B | 载荷 N  | CRC16  |
 * +------+------+---------+------+------+--------+---------+--------+
 * 长度 = 1(类型)+1(分站)+2(序号)+N+2(CRC)；CRC 为 CRC-16/MODBUS，覆盖类型至载荷。多字节均为大端。
 * </pre>
 * 读取时按长度字段读满一帧（readFully），并在同步头错位时逐字节重新同步。
 * <p>容错：读到同步头后先做标记；长度非法、帧类型未知或 CRC 校验失败时抛出 {@link KjFrameException}，并回退到同步头之后，
 * 下一次读取从那里重新找同步头。这样一个误码只损失它所在的一帧：即使误码落在长度字段，也不会把后面的完好帧当作本帧载荷吞掉。
 * 读超时或连接在帧中途结束（长度字段被改大、等不到足够字节）时同样回退：前者原样抛出超时，后者按坏帧抛出，
 * 已经缓冲的后续完好帧仍可解析。
 */
public final class KjCodec {
    public static final int SYNC1 = 0x55;
    public static final int SYNC2 = 0xAA;
    public static final int MAX_LEN = 64 * 1024;

    private KjCodec() {
    }

    public static byte[] encode(KjFrame f) {
        if (f.payload().length > MAX_LEN - 6 || f.payload().length > 0xFFFF - 6) {
            throw new IllegalArgumentException("载荷过长：" + f.payload().length + " 字节，超过一帧上限 " + (0xFFFF - 6));
        }
        int len = 1 + 1 + 2 + f.payload().length + 2;
        ByteBuffer b = ByteBuffer.allocate(4 + len);
        b.put((byte) SYNC1).put((byte) SYNC2).putShort((short) len);
        int start = b.position();
        b.put((byte) f.type().code()).put((byte) f.station()).putShort((short) f.seq()).put(f.payload());
        int crc = crc16(b.array(), start, b.position() - start);
        b.putShort((short) crc);
        return b.array();
    }

    public static void write(OutputStream out, KjFrame f) throws IOException {
        byte[] data = encode(f);
        synchronized (out) {
            out.write(data);
            out.flush();
        }
    }

    /** 标准读取：按长度字段读满一帧。 */
    public static KjFrame read(DataInputStream in) throws IOException {
        // 找同步头：前一字节为 0x55 且当前字节为 0xAA。按相邻字节判断，“55 55 AA”这样的序列不会漏掉真正的同步头
        int prev = -1;
        while (true) {
            int b = in.read();
            if (b < 0) {
                throw new EOFException("链路已关闭");
            }
            if (prev == SYNC1 && b == SYNC2) {
                break;
            }
            prev = b;
        }
        boolean mark = in.markSupported();
        if (mark) {
            in.mark(MAX_LEN + 8);
        }
        try {
            int len = in.readUnsignedShort();
            if (len < 6 || len > MAX_LEN) {
                throw new KjFrameException("帧长度非法：" + len);
            }
            int type = in.readUnsignedByte();
            if (FrameType.find(type) == null) {
                throw new KjFrameException("未知帧类型 0x" + Integer.toHexString(type));
            }
            byte[] body = new byte[len];
            body[0] = (byte) type;
            in.readFully(body, 1, len - 1);
            return parseBody(body);
        } catch (KjFrameException | InterruptedIOException e) {
            if (mark) {
                in.reset();
            }
            throw e;
        } catch (EOFException e) {
            // 连接在帧中途关闭：可能是长度字段被改大。回退后按坏帧处理，已缓冲的后续完好帧仍可解析
            if (!mark) {
                throw e;
            }
            in.reset();
            throw new KjFrameException("帧不完整（数据在帧中途结束）");
        }
    }

    /**
     * 缺陷实现：把一次 read 读到的字节当作一帧解析（典型错误，拆包、粘包时会出错）。
     * 仅用于“缺陷配置”的中心站，演示测评平台的协议健壮性测评。
     */
    public static KjFrame readNaive(InputStream in) throws IOException {
        byte[] buf = new byte[MAX_LEN];
        int n = in.read(buf);
        if (n < 0) {
            throw new EOFException("链路已关闭");
        }
        if (n < 10 || (buf[0] & 0xFF) != SYNC1 || (buf[1] & 0xFF) != SYNC2) {
            throw new IOException("帧头错误（读到 " + n + " 字节）");
        }
        int len = ((buf[2] & 0xFF) << 8) | (buf[3] & 0xFF);
        if (len + 4 != n) {
            throw new IOException("帧长度与读取字节数不一致：声明 " + (len + 4) + "，读到 " + n);
        }
        byte[] body = new byte[len];
        System.arraycopy(buf, 4, body, 0, len);
        return parseBody(body);
    }

    private static KjFrame parseBody(byte[] body) throws IOException {
        int len = body.length;
        int crc = ((body[len - 2] & 0xFF) << 8) | (body[len - 1] & 0xFF);
        if (crc16(body, 0, len - 2) != crc) {
            throw new KjFrameException("CRC 校验失败");
        }
        FrameType type = FrameType.find(body[0] & 0xFF);
        if (type == null) {
            throw new KjFrameException("未知帧类型 0x" + Integer.toHexString(body[0] & 0xFF));
        }
        int station = body[1] & 0xFF;
        int seq = ((body[2] & 0xFF) << 8) | (body[3] & 0xFF);
        byte[] payload = new byte[len - 6];
        System.arraycopy(body, 4, payload, 0, payload.length);
        return new KjFrame(type, station, seq, payload);
    }

    /** CRC-16/MODBUS（多项式 0xA001 反射，初值 0xFFFF）。 */
    public static int crc16(byte[] data, int off, int len) {
        int crc = 0xFFFF;
        for (int i = off; i < off + len; i++) {
            crc ^= data[i] & 0xFF;
            for (int k = 0; k < 8; k++) {
                crc = (crc & 1) != 0 ? (crc >>> 1) ^ 0xA001 : crc >>> 1;
            }
        }
        return crc & 0xFFFF;
    }

    /** 小工具：构造载荷。 */
    public static ByteArrayOutputStream buffer() {
        return new ByteArrayOutputStream(256);
    }
}
