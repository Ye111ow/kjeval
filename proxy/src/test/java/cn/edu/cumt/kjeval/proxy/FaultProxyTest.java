package cn.edu.cumt.kjeval.proxy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 用一个记录每次 read 结果的服务端，验证代理确实按计划改变了数据到达的形态。 */
class FaultProxyTest {
    private ServerSocket server;
    private final List<String> reads = new CopyOnWriteArrayList<>();
    private FaultProxy proxy;

    @BeforeEach
    void startRecordingServer() throws IOException {
        server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread.ofVirtual().start(() -> {
            try {
                while (true) {
                    Socket s = server.accept();
                    Thread.ofVirtual().start(() -> {
                        try (s) {
                            InputStream in = s.getInputStream();
                            OutputStream out = s.getOutputStream();
                            byte[] buf = new byte[1024];
                            int n;
                            while ((n = in.read(buf)) != -1) {
                                reads.add(new String(buf, 0, n, StandardCharsets.ISO_8859_1));
                                out.write(buf, 0, n);
                                out.flush();
                            }
                        } catch (IOException ignored) {
                            // 测试结束
                        }
                    });
                }
            } catch (IOException ignored) {
                // 服务端关闭
            }
        });
    }

    @AfterEach
    void stop() throws IOException {
        if (proxy != null) {
            proxy.close();
        }
        server.close();
    }

    private Socket connectThrough(FaultPlan plan, String framing) throws IOException {
        int port;
        try (ServerSocket probe = new ServerSocket(0)) {
            port = probe.getLocalPort();
        }
        proxy = new FaultProxy("127.0.0.1", port, "127.0.0.1", server.getLocalPort(),
                Framers.fromSpec(framing), plan, new EventRecorder()).start();
        return new Socket("127.0.0.1", port);
    }

    private static String readN(InputStream in, int n) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        while (b.size() < n) {
            int c = in.read();
            if (c == -1) {
                break;
            }
            b.write(c);
        }
        return b.toString(StandardCharsets.ISO_8859_1);
    }

    @Test
    void bandwidthLimitSlowsTransferToConfiguredRate() throws Exception {
        try (Socket c = connectThrough(FaultPlan.none(), "line")) {
            proxy.setBandwidth(2400);
            String line = "X".repeat(119) + "\n";
            long t0 = System.nanoTime();
            c.getOutputStream().write(line.getBytes(StandardCharsets.ISO_8859_1));
            assertEquals(line, readN(c.getInputStream(), 120));
            long ms = (System.nanoTime() - t0) / 1_000_000;
            // 120 字节往返两次经过代理，每次按 2400bit/s、每字节 10bit 约需 500ms
            assertTrue(ms >= 950, "限速后往返用时应约 1s，实际 " + ms + "ms");
            assertEquals(2400, proxy.bandwidthBps());
            proxy.clearRuntime();
            assertEquals(0, proxy.bandwidthBps());
        }
    }

    @Test
    void splitDeliversMessageInTwoReads() throws Exception {
        try (Socket c = connectThrough(new FaultPlan(List.of(FaultEvent.split(1, 3, 200)), 1), "line")) {
            c.getOutputStream().write("ADD 1 2\n".getBytes(StandardCharsets.UTF_8));
            assertEquals("ADD 1 2\n", readN(c.getInputStream(), 8));
        }
        assertEquals(List.of("ADD", " 1 2\n"), reads);
    }

    @Test
    void coalesceDeliversMessagesInOneRead() throws Exception {
        try (Socket c = connectThrough(new FaultPlan(List.of(FaultEvent.coalesce(1, 2)), 1), "line")) {
            OutputStream out = c.getOutputStream();
            out.write("A\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            Thread.sleep(150);
            out.write("B\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            assertEquals("A\nB\n", readN(c.getInputStream(), 4));
        }
        assertEquals(List.of("A\nB\n"), reads);
    }

    @Test
    void corruptFlipsExactlyOneBitAtGivenByte() throws Exception {
        FaultEvent e = new FaultEvent(FaultType.CORRUPT, Direction.UP, 1, 1, 0, 2, 0, 0, 0, 0, 0);
        try (Socket c = connectThrough(new FaultPlan(List.of(e), 5), "line")) {
            c.getOutputStream().write("ABCDEFG\n".getBytes(StandardCharsets.ISO_8859_1));
            readN(c.getInputStream(), 8);
        }
        byte[] got = String.join("", reads).getBytes(StandardCharsets.ISO_8859_1);
        byte[] sent = "ABCDEFG\n".getBytes(StandardCharsets.ISO_8859_1);
        assertEquals(sent.length, got.length, "误码不改变长度");
        int diffBits = 0;
        for (int i = 0; i < sent.length; i++) {
            diffBits += Integer.bitCount((sent[i] ^ got[i]) & 0xFF);
            if (i != 2) {
                assertEquals(sent[i], got[i], "只有第 2 字节被改动");
            }
        }
        assertEquals(1, diffBits, "恰好翻转 1 位");
    }

    @Test
    void headerCutSplitsInsideLengthField() throws Exception {
        byte[] frame = {0, 0, 0, 2, 'h', 'i'};
        try (Socket c = connectThrough(new FaultPlan(List.of(FaultEvent.headerCut(1, 2, 200)), 1), "length:4")) {
            c.getOutputStream().write(frame);
            readN(c.getInputStream(), 6);
        }
        assertEquals(2, reads.size());
        assertEquals(2, reads.get(0).length());
    }

    @Test
    void resetMakesClientSeeConnectionReset() throws Exception {
        FaultPlan plan = new FaultPlan(List.of(FaultEvent.timed(FaultType.RESET, 1, 200, 0)), 1);
        try (Socket c = connectThrough(plan, "line")) {
            c.setSoTimeout(3000);
            assertThrows(SocketException.class, () -> {
                InputStream in = c.getInputStream();
                while (in.read() != -1) {
                    // 等待 RST
                }
                throw new SocketException("只收到 FIN");
            });
        }
    }

    @Test
    void freezeKeepsConnectionOpenButSilent() throws Exception {
        FaultPlan plan = new FaultPlan(List.of(FaultEvent.timed(FaultType.FREEZE, 1, 0, 0)), 1);
        try (Socket c = connectThrough(plan, "line")) {
            Thread.sleep(100);
            c.setSoTimeout(800);
            c.getOutputStream().write("PING\n".getBytes(StandardCharsets.UTF_8));
            long t0 = System.nanoTime();
            assertThrows(SocketTimeoutException.class, () -> c.getInputStream().read());
            assertTrue((System.nanoTime() - t0) / 1_000_000 >= 700);
            assertTrue(reads.isEmpty());
        }
    }
}
