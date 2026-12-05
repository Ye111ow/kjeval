package cn.edu.cumt.kjeval.common;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * 出站连接工具。每个进程代表部署图中的一个节点，启动时登记本节点地址（例如测评控制台 172.22.17.20、
 * 中心站主机 A 172.22.17.10）；之后建立的出站连接都先绑定该地址再连接，使对端看到的源地址与部署图一致，
 * 访问控制按网段判断也就准确。未登记时由操作系统选择源地址。
 */
public final class Net {
    private static volatile String localNode;

    private Net() {
    }

    /** 登记本进程所在节点的地址。 */
    public static void setLocalNode(String host) {
        localNode = host;
    }

    public static String localNode() {
        return localNode;
    }

    /** 以本节点地址为源地址建立连接。 */
    public static Socket connect(String host, int port, int timeoutMs) throws IOException {
        return connect(localNode, host, port, timeoutMs);
    }

    /** 以指定源地址建立连接（local 为空时由系统选择）。 */
    public static Socket connect(String local, String host, int port, int timeoutMs) throws IOException {
        Socket s = new Socket();
        try {
            if (local != null && !local.isBlank()) {
                s.bind(new InetSocketAddress(InetAddress.getByName(local), 0));
            }
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            return s;
        } catch (IOException e) {
            s.close();
            throw e;
        }
    }
}
