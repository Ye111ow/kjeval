package cn.edu.cumt.kjeval.common;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 出站连接绑定本节点地址：服务端看到的源地址就是登记的节点地址。 */
class NetTest {
    @Test
    void outboundConnectionUsesRegisteredNodeAddress() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            Net.setLocalNode("127.0.0.1");
            try (Socket c = Net.connect("127.0.0.1", server.getLocalPort(), 2000); Socket peer = server.accept()) {
                assertEquals("127.0.0.1", peer.getInetAddress().getHostAddress());
                assertEquals("127.0.0.1", c.getLocalAddress().getHostAddress());
            } finally {
                Net.setLocalNode(null);
            }
        }
    }
}
