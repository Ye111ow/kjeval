package cn.edu.cumt.kjeval.eval.harness;

import cn.edu.cumt.kjeval.common.Net;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.common.Wire;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;

/** 一问一答的控制/查询客户端（中心站查询接口、链路故障服务、分站测试接口共用）。断线后下次调用自动重连。 */
public final class ApiClient implements AutoCloseable {
    private final String host;
    private final int port;
    private Socket socket;
    private DataInputStream in;
    private DataOutputStream out;

    public ApiClient(String host, int port) {
        this.host = host;
        this.port = port;
    }

    public String endpoint() {
        return host + ":" + port;
    }

    private void ensure() throws IOException {
        if (socket == null || socket.isClosed()) {
            socket = Net.connect(host, port, 2000);
            socket.setSoTimeout(10_000);
            socket.setTcpNoDelay(true);
            in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
        }
    }

    public synchronized Packet call(Packet req) throws IOException {
        try {
            ensure();
            Wire.write(out, req);
            return Wire.read(in);
        } catch (IOException e) {
            close();
            throw e;
        }
    }

    /** 调用失败时返回 null（用于探测对端是否存活）。 */
    public Packet tryCall(Packet req) {
        try {
            return call(req);
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public synchronized void close() {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // 已关闭
            }
            socket = null;
        }
    }
}
