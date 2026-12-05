package cn.edu.cumt.kjeval.common;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 平台通信协议的线路格式（长度前缀分帧，避免拆包粘包问题）：
 * <pre>
 * +-------------+------------------+-------------+-----------+
 * | 头部长度 4B | 头部 JSON(UTF-8) | 载荷长度 4B | 载荷字节  |
 * +-------------+------------------+-------------+-----------+
 * </pre>
 * 头部不超过 4MB，载荷不超过 8MB，超过即视为协议错误并断开。
 */
public final class Wire {
    public static final int MAX_HEADER = 4 * 1024 * 1024;
    public static final int MAX_BODY = 8 * 1024 * 1024;

    private Wire() {
    }

    public static void write(DataOutputStream out, Packet p) throws IOException {
        byte[] h = p.header().toString().getBytes(StandardCharsets.UTF_8);
        byte[] b = p.body();
        synchronized (out) {
            out.writeInt(h.length);
            out.write(h);
            out.writeInt(b.length);
            out.write(b);
            out.flush();
        }
    }

    public static Packet read(DataInputStream in) throws IOException {
        int hl = in.readInt();
        if (hl <= 0 || hl > MAX_HEADER) {
            throw new IOException("报文头部长度非法: " + hl);
        }
        byte[] h = new byte[hl];
        in.readFully(h);
        int bl = in.readInt();
        if (bl < 0 || bl > MAX_BODY) {
            throw new IOException("报文载荷长度非法: " + bl);
        }
        byte[] b = new byte[bl];
        in.readFully(b);
        ObjectNode header = (ObjectNode) Json.tree(new String(h, StandardCharsets.UTF_8));
        return new Packet(header, b);
    }
}
