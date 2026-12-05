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
import java.util.ArrayList;
import java.util.List;

/**
 * 分站测试探针：相当于现场闭锁测试时的“通标准气样 + 观察断电器”。
 * 一条连接下发注入命令，另一条连接订阅断电器、馈电与通信状态事件；
 * 事件按测评端收到的时刻记时，因此计时不依赖分站与测评端的时钟同步。
 */
public final class StationProbe implements AutoCloseable {
    /** 一条事件及测评端收到它的时刻。 */
    public record Event(long receivedAt, Packet packet) {
    }

    private final int region;
    private final ApiClient cmd;
    private final List<Event> events = new ArrayList<>();
    private final String host;
    private final int port;
    private volatile boolean running = true;
    private Socket sub;

    public StationProbe(int region, String host, int port) {
        this.region = region;
        this.host = host;
        this.port = port;
        this.cmd = new ApiClient(host, port);
    }

    public int region() {
        return region;
    }

    public void start() throws IOException {
        sub = Net.connect(host, port, 2000);
        sub.setTcpNoDelay(true);
        DataInputStream in = new DataInputStream(new BufferedInputStream(sub.getInputStream()));
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(sub.getOutputStream()));
        Wire.write(out, Packet.of("SUBSCRIBE"));
        Wire.read(in).orThrow();
        Thread.ofVirtual().name("probe-events").start(() -> {
            try {
                while (running) {
                    Packet p = Wire.read(in);
                    synchronized (events) {
                        events.add(new Event(System.currentTimeMillis(), p));
                        events.notifyAll();
                    }
                }
            } catch (IOException ignored) {
                // 探针关闭
            }
        });
    }

    public Packet call(Packet p) throws IOException {
        return cmd.call(p);
    }

    /** 注入测点值（模拟通标准气样），返回发出命令的时刻。 */
    public long inject(String point, double value) throws IOException {
        long t = System.currentTimeMillis();
        cmd.call(Packet.of("INJECT").put("point", point).put("value", String.valueOf(value))).orThrow();
        return t;
    }

    public void clear() throws IOException {
        cmd.call(Packet.of("CLEAR")).orThrow();
    }

    public Packet state() throws IOException {
        return cmd.call(Packet.of("STATE")).orThrow();
    }

    /**
     * 等待某断电器变为指定状态，返回收到该事件的时刻；超时返回 -1。
     * 只认 since 之后收到的事件。
     */
    public long awaitRelay(String relay, boolean power, long since, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (events) {
            while (true) {
                for (Event e : events) {
                    Packet p = e.packet();
                    if (e.receivedAt() >= since && "RELAY".equals(p.op()) && relay.equals(p.str("relay"))
                            && p.node("power").asBoolean() == power) {
                        return e.receivedAt();
                    }
                }
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    return -1;
                }
                try {
                    events.wait(left);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    return -1;
                }
            }
        }
    }

    /** since 之后是否出现过该断电器的某状态事件。 */
    public boolean sawRelay(String relay, boolean power, long since) {
        synchronized (events) {
            return events.stream().anyMatch(e -> e.receivedAt() >= since && "RELAY".equals(e.packet().op())
                    && relay.equals(e.packet().str("relay")) && e.packet().node("power").asBoolean() == power);
        }
    }

    /** 当前断电器是否供电（以分站状态为准）。 */
    public boolean relayPower(String relay) throws IOException {
        for (var r : state().node("state").get("relays")) {
            if (relay.equals(r.get("id").asText())) {
                return r.get("power").asBoolean();
            }
        }
        throw new IllegalArgumentException("没有断电器 " + relay);
    }

    public List<Event> eventsSince(long since) {
        synchronized (events) {
            return events.stream().filter(e -> e.receivedAt() >= since).toList();
        }
    }

    @Override
    public void close() {
        running = false;
        cmd.close();
        try {
            if (sub != null) {
                sub.close();
            }
        } catch (IOException ignored) {
            // 已关闭
        }
    }
}
