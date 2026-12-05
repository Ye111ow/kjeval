package cn.edu.cumt.kjeval.proxy;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * 消息感知的 TCP 故障注入代理。
 * <p>
 * 代理监听 listenHost:listenPort，把每条入站连接转发到 targetHost:targetPort。
 * 两个方向各用一个虚拟线程搬运数据：读到的字节先交给分帧器切成完整消息，
 * 再按故障计划决定这条消息怎样写出去（原样、切开、合并、逐字节、截断……）。
 * 由于以消息为单位转发，一条消息在凑齐之前不会被转发。
 */
public final class FaultProxy implements AutoCloseable {
    private final String listenHost;
    private final int listenPort;
    private final String targetHost;
    private final int targetPort;
    private final Supplier<Framer> upFramer;
    private final Supplier<Framer> downFramer;
    private final FaultPlan plan;
    private final EventRecorder recorder;
    private final AtomicInteger connCounter = new AtomicInteger();
    private final List<Connection> connections = new CopyOnWriteArrayList<>();
    private final AtomicBoolean closed = new AtomicBoolean();
    private ServerSocket server;
    // ---- 运行时控制（链路故障服务使用） ----
    private volatile boolean down;
    private volatile boolean frozen;
    private volatile long stallUntil;
    private volatile long latencyMs;
    private volatile long jitterMs;
    /** 链路速率限制（bit/s，0 表示不限）。按串口 8N1 每字节 10 bit 计，用于模拟 RS485 等低速总线。 */
    private volatile long bandwidthBps;
    private final ConcurrentLinkedDeque<FaultEvent> oneShotUp = new ConcurrentLinkedDeque<>();
    private final ConcurrentLinkedDeque<FaultEvent> oneShotDown = new ConcurrentLinkedDeque<>();

    public FaultProxy(String listenHost, int listenPort, String targetHost, int targetPort,
                      Supplier<Framer> framer, FaultPlan plan, EventRecorder recorder) {
        this(listenHost, listenPort, targetHost, targetPort, framer, framer, plan, recorder);
    }

    public FaultProxy(String listenHost, int listenPort, String targetHost, int targetPort,
                      Supplier<Framer> upFramer, Supplier<Framer> downFramer,
                      FaultPlan plan, EventRecorder recorder) {
        this.listenHost = listenHost;
        this.listenPort = listenPort;
        this.targetHost = targetHost;
        this.targetPort = targetPort;
        this.upFramer = upFramer;
        this.downFramer = downFramer;
        this.plan = plan;
        this.recorder = recorder;
    }

    public FaultProxy start() throws IOException {
        server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(InetAddress.getByName(listenHost), listenPort), 64);
        Thread.ofVirtual().name("proxy-accept-" + listenPort).start(this::acceptLoop);
        return this;
    }

    /** 链路断开：关闭现有连接并拒绝新连接（模拟线缆中断）；恢复后允许重新建立连接。 */
    public void setDown(boolean on) {
        down = on;
        if (on) {
            for (Connection c : connections) {
                c.closeBoth(true, "链路断开（线缆中断）");
            }
        }
        recorder.note(0, null, "FAULT", on ? "链路断开（线缆中断）" : "链路恢复");
    }

    /** 冻结：不转发也不断开（连接半开）。 */
    public void setFrozen(boolean on) {
        frozen = on;
        recorder.note(0, null, "FAULT", on ? "链路冻结（不转发也不断开）" : "链路解除冻结");
    }

    public void stall(long ms) {
        stallUntil = System.nanoTime() + ms * 1_000_000;
        recorder.note(0, null, "FAULT", "链路停顿 " + ms + "ms");
    }

    public void setLatency(long ms, long jitter) {
        latencyMs = ms;
        jitterMs = jitter;
        recorder.note(0, null, "FAULT", ms == 0 ? "取消延迟" : "延迟 " + ms + "±" + jitter + "ms");
    }

    /** 设置链路速率（bit/s），0 取消限速。 */
    public void setBandwidth(long bps) {
        bandwidthBps = Math.max(0, bps);
        recorder.note(0, null, "FAULT", bps <= 0 ? "取消限速" : "链路限速 " + bps + " bit/s");
    }

    public long bandwidthBps() {
        return bandwidthBps;
    }

    /** 对指定方向接下来的 count 条消息施加消息级故障（切分、合并、逐字节、截断等）。 */
    public void messageFault(FaultEvent e, int count) {
        for (int i = 0; i < count; i++) {
            (e.direction() == Direction.UP ? oneShotUp : oneShotDown).add(e);
        }
        recorder.note(0, e.direction(), "FAULT", "接下来 " + count + " 条消息：" + e.type().label());
    }

    public void clearRuntime() {
        down = false;
        frozen = false;
        stallUntil = 0;
        latencyMs = 0;
        jitterMs = 0;
        bandwidthBps = 0;
        oneShotUp.clear();
        oneShotDown.clear();
        recorder.note(0, null, "FAULT", "清除全部链路故障");
    }

    public boolean isDown() {
        return down;
    }

    public boolean isFrozen() {
        return frozen;
    }

    public long latencyMs() {
        return latencyMs;
    }

    public long jitterMs() {
        return jitterMs;
    }

    public boolean isStalled() {
        return stallUntil > System.nanoTime();
    }

    /** 尚未生效的消息级故障条数。 */
    public int pendingMessageFaults() {
        return oneShotUp.size() + oneShotDown.size();
    }

    public int liveConnections() {
        int n = 0;
        for (Connection c : connections) {
            n += c.done.get() ? 0 : 1;
        }
        return n;
    }

    public int connectionCount() {
        return connCounter.get();
    }

    public EventRecorder recorder() {
        return recorder;
    }

    private void acceptLoop() {
        while (!closed.get()) {
            Socket client;
            try {
                client = server.accept();
            } catch (IOException e) {
                return;
            }
            if (down) {
                try {
                    client.setSoLinger(true, 0);
                } catch (IOException ignored) {
                    // 忽略
                }
                quietClose(client);
                continue;
            }
            connections.removeIf(c -> c.done.get());
            int id = connCounter.incrementAndGet();
            Thread.ofVirtual().name("proxy-conn-" + id).start(() -> openConnection(id, client));
        }
    }

    private void openConnection(int id, Socket client) {
        Socket upstream = new Socket();
        try {
            client.setTcpNoDelay(true);
            upstream.setTcpNoDelay(true);
            // 出站连接绑定代理自己的监听地址（lab 模式为 172.22.N.2），分站看到的源地址与部署图一致
            upstream.bind(new InetSocketAddress(InetAddress.getByName(listenHost), 0));
            upstream.connect(new InetSocketAddress(InetAddress.getByName(targetHost), targetPort), 3000);
        } catch (IOException e) {
            recorder.note(id, null, "ERROR", "无法连接被测端 " + targetHost + ":" + targetPort + "：" + e.getMessage());
            quietClose(client);
            quietClose(upstream);
            return;
        }
        recorder.note(id, null, "OPEN", client.getRemoteSocketAddress() + " → " + targetHost + ":" + targetPort);
        Connection c = new Connection(id, client, upstream);
        connections.add(c);
        c.start();
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        quietClose(server);
        for (Connection c : connections) {
            c.closeBoth(false, "代理关闭");
        }
    }

    static void quietClose(AutoCloseable c) {
        try {
            if (c != null) {
                c.close();
            }
        } catch (Exception ignored) {
            // 关闭阶段的异常不影响结果
        }
    }

    /** 一条被代理的连接。 */
    private final class Connection {
        private final int id;
        private final Socket client;
        private final Socket upstream;
        private final long openNanos = System.nanoTime();
        private final AtomicBoolean done = new AtomicBoolean();
        private final AtomicInteger finishedPumps = new AtomicInteger();
        private final Object pauseLock = new Object();
        private final Random random;
        private volatile boolean frozen;
        private volatile long stalledUntil;

        Connection(int id, Socket client, Socket upstream) {
            this.id = id;
            this.client = client;
            this.upstream = upstream;
            this.random = new Random(plan.seed() * 31 + id);
        }

        void start() {
            for (FaultEvent e : plan.timedEvents(id)) {
                Thread.ofVirtual().name("proxy-timed").start(() -> fireTimed(e));
            }
            Thread.ofVirtual().name("pump-up-" + id).start(() -> pump(Direction.UP));
            Thread.ofVirtual().name("pump-down-" + id).start(() -> pump(Direction.DOWN));
        }

        private void fireTimed(FaultEvent e) {
            long wait = e.atMs() - (System.nanoTime() - openNanos) / 1_000_000;
            if (wait > 0) {
                sleep(wait);
            }
            if (done.get()) {
                return;
            }
            recorder.note(id, e.direction(), "FAULT", e.describe());
            switch (e.type()) {
                case STALL -> stalledUntil = System.nanoTime() + e.durationMs() * 1_000_000;
                case FREEZE -> frozen = true;
                case RESET -> closeBoth(true, "注入RST");
                case CLOSE -> closeBoth(false, "注入正常断开");
                case HALF_CLOSE -> {
                    try {
                        (e.direction() == Direction.UP ? upstream : client).shutdownOutput();
                    } catch (IOException ignored) {
                        // 对端可能已经关闭
                    }
                }
                default -> {
                }
            }
        }

        private void pump(Direction dir) {
            Socket from = dir == Direction.UP ? client : upstream;
            Socket to = dir == Direction.UP ? upstream : client;
            Framer framer = (dir == Direction.UP ? upFramer : downFramer).get();
            List<FaultEvent> wide = plan.wideEvents(id, dir);
            List<byte[]> coalesceBuf = new ArrayList<>();
            int coalesceLeft = 0;
            int msgIndex = 0;
            byte[] buf = new byte[16 * 1024];
            try {
                InputStream in = from.getInputStream();
                OutputStream out = to.getOutputStream();
                int n;
                while ((n = in.read(buf)) != -1) {
                    for (byte[] msg : framer.feed(buf, 0, n)) {
                        msgIndex++;
                        if (coalesceLeft > 0) {
                            coalesceBuf.add(msg);
                            if (--coalesceLeft == 0) {
                                writeJoined(out, dir, wide, coalesceBuf, "合并" + coalesceBuf.size() + "条消息");
                                coalesceBuf.clear();
                            }
                            continue;
                        }
                        List<FaultEvent> evs = plan.messageEvents(id, dir, msgIndex);
                        FaultEvent shot = (dir == Direction.UP ? oneShotUp : oneShotDown).poll();
                        if (shot != null) {
                            evs = List.of(shot);
                        }
                        if (evs.isEmpty()) {
                            send(out, dir, wide, msg, 0, msg.length, null);
                            continue;
                        }
                        FaultEvent e = evs.get(0);
                        recorder.note(id, dir, "FAULT", e.describe());
                        switch (e.type()) {
                            case COALESCE -> {
                                coalesceBuf.add(msg);
                                coalesceLeft = Math.max(0, e.count() - 1);
                                if (coalesceLeft == 0) {
                                    writeJoined(out, dir, wide, coalesceBuf, "合并1条消息");
                                    coalesceBuf.clear();
                                }
                            }
                            case SPLIT, HEADER_CUT -> {
                                int k = Math.max(1, Math.min(e.offset(), msg.length - 1));
                                if (msg.length < 2) {
                                    send(out, dir, wide, msg, 0, msg.length, "消息过短，未切分");
                                } else {
                                    send(out, dir, wide, msg, 0, k, "切分片段1");
                                    sleep(e.delayMs());
                                    send(out, dir, wide, msg, k, msg.length - k, "切分片段2");
                                }
                            }
                            case BYTEWISE -> {
                                for (int i = 0; i < msg.length; i++) {
                                    send(out, dir, wide, msg, i, 1, i == 0 ? "逐字节发送" : null);
                                    if (i < msg.length - 1) {
                                        sleep(e.delayMs());
                                    }
                                }
                            }
                            case CORRUPT -> {
                                // 误码：翻转一个比特。offset>0 时翻转该字节（从 0 起），否则用种子随机数选位置
                                byte[] c = msg.clone();
                                int pos = e.offset() > 0 ? Math.min(e.offset(), c.length - 1) : random.nextInt(c.length);
                                int bit = random.nextInt(8);
                                c[pos] ^= (byte) (1 << bit);
                                send(out, dir, wide, c, 0, c.length, "误码：第 " + pos + " 字节第 " + bit + " 位翻转");
                            }
                            case TRUNCATE -> {
                                int k = Math.max(0, Math.min(e.offset(), msg.length));
                                send(out, dir, wide, msg, 0, k, "截断");
                                closeBoth(false, "截断后断开");
                                return;
                            }
                            case DISCONNECT_AFTER -> {
                                send(out, dir, wide, msg, 0, msg.length, null);
                                closeBoth(false, "消息后断开");
                                return;
                            }
                            case RESET_AFTER -> {
                                send(out, dir, wide, msg, 0, msg.length, null);
                                closeBoth(true, "消息后RST");
                                return;
                            }
                            default -> send(out, dir, wide, msg, 0, msg.length, null);
                        }
                    }
                }
                if (!coalesceBuf.isEmpty()) {
                    writeJoined(out, dir, wide, coalesceBuf, "连接结束前合并发送");
                }
                byte[] rest = framer.remainder();
                if (rest.length > 0) {
                    send(out, dir, wide, rest, 0, rest.length, "不完整的剩余数据");
                }
                recorder.note(id, dir, "CLOSE", "收到FIN，向对侧半关闭");
                to.shutdownOutput();
            } catch (SocketException e) {
                if (!done.get()) {
                    recorder.note(id, dir, "CLOSE", "连接异常: " + e.getMessage());
                    closeBoth(false, null);
                }
            } catch (IOException e) {
                if (!done.get()) {
                    recorder.note(id, dir, "ERROR", e.toString());
                    closeBoth(false, null);
                }
            } finally {
                if (finishedPumps.incrementAndGet() == 2) {
                    closeBoth(false, null);
                }
            }
        }

        private void writeJoined(OutputStream out, Direction dir, List<FaultEvent> wide, List<byte[]> parts,
                                 String note) throws IOException {
            int total = parts.stream().mapToInt(p -> p.length).sum();
            byte[] all = new byte[total];
            int pos = 0;
            for (byte[] p : parts) {
                System.arraycopy(p, 0, all, pos, p.length);
                pos += p.length;
            }
            send(out, dir, wide, all, 0, all.length, note);
        }

        /** 实际写出数据，并在写之前施加停顿、冻结、延迟、限速。 */
        private void send(OutputStream out, Direction dir, List<FaultEvent> wide, byte[] data, int off, int len,
                          String note) throws IOException {
            waitWhilePaused();
            if (latencyMs > 0) {
                long j = jitterMs > 0 ? (long) ((random.nextDouble() * 2 - 1) * jitterMs) : 0;
                sleep(Math.max(0, latencyMs + j));
            }
            long bps = bandwidthBps;
            if (bps > 0) {
                sleep(len * 10_000L / bps);
            }
            for (FaultEvent w : wide) {
                if (w.type() == FaultType.LATENCY) {
                    long jitter = w.jitterMs() > 0 ? (long) ((random.nextDouble() * 2 - 1) * w.jitterMs()) : 0;
                    sleep(Math.max(0, w.delayMs() + jitter));
                } else if (w.type() == FaultType.THROTTLE && w.rate() > 0) {
                    sleep(len * 1000L / w.rate());
                }
            }
            if (done.get()) {
                throw new SocketException("连接已关闭");
            }
            out.write(data, off, len);
            out.flush();
            recorder.record(id, dir, "WRITE", data, off, len, note);
        }

        private void waitWhilePaused() {
            while (!done.get()) {
                if (frozen || FaultProxy.this.frozen) {
                    synchronized (pauseLock) {
                        try {
                            pauseLock.wait(200);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                    continue;
                }
                long remain = Math.max(stalledUntil, stallUntil) - System.nanoTime();
                if (remain > 0) {
                    sleep(Math.max(1, remain / 1_000_000));
                    continue;
                }
                return;
            }
        }

        void closeBoth(boolean reset, String note) {
            if (!done.compareAndSet(false, true)) {
                return;
            }
            if (note != null) {
                recorder.note(id, null, "CLOSE", note);
            }
            synchronized (pauseLock) {
                pauseLock.notifyAll();
            }
            for (Socket s : Arrays.asList(client, upstream)) {
                try {
                    if (reset) {
                        s.setSoLinger(true, 0);
                    }
                } catch (IOException ignored) {
                    // 套接字可能已经关闭
                }
                quietClose(s);
            }
        }
    }

    static void sleep(long ms) {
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
