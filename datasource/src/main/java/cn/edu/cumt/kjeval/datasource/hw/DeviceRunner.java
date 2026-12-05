package cn.edu.cumt.kjeval.datasource.hw;

import cn.edu.cumt.kjeval.datasource.Quality;
import cn.edu.cumt.kjeval.datasource.Reading;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * 一台设备的采集与控制（参照 Neuron 的节点状态与降级参数、OpenRemote 的连接状态枚举、ThingsBoard 的不活跃超时）：
 * <ul>
 *   <li>按数据区把相邻点位合并成块读取（寄存器每块 ≤125 个，开关量 ≤2000 位），减少请求次数；</li>
 *   <li>读数按模板换算为工程量并判断质量（断线、超量程），超过 staleMs 没有成功读到的判为“数据过期”；</li>
 *   <li>通信失败时所有点位置为“通信中断”，关闭连接后重连；连续失败 degradeAfter 次进入“降级”，按 degradeMs 间隔重试，
 *       有备用地址时在主备之间切换；</li>
 *   <li>控制输出写入后回读确认，每条命令记入命令日志（时间、点位、值、结果、用时）。</li>
 * </ul>
 */
public final class DeviceRunner implements AutoCloseable {
    public enum State {
        DISCONNECTED("未连接"), CONNECTING("连接中"), CONNECTED("在线"), DEGRADED("降级重试"), DISABLED("停用");

        private final String label;

        State(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** 运行状态快照。 */
    public record Status(String device, State state, String endpoint, boolean onBackup, long polls, long errors,
                         long reconnects, long lastOkAt, long lastRttMs, int consecutiveErrors, String lastError) {
    }

    /** 一条控制命令记录。 */
    public record Command(long time, String point, double value, boolean ok, long ms, String note) {
    }

    private record Block(Resource.Table table, int offset, int count, List<Resource> members) {
    }

    private static final int MAX_REGS = 125;
    private static final int MAX_BITS = 2000;
    private static final int LOG_LIMIT = 200;

    private final DeviceSpec spec;
    private final DeviceProfile profile;
    private final Function<Endpoint, Driver> drivers;
    private final List<Block> blocks;
    private final Map<String, Reading> latest = new ConcurrentHashMap<>();
    private final Deque<Command> commands = new ArrayDeque<>();
    private final Object io = new Object();
    private Driver driver;
    private volatile State state = State.DISCONNECTED;
    private volatile boolean running;
    private volatile boolean onBackup;
    private volatile long polls;
    private volatile long errors;
    private volatile long reconnects;
    private volatile long lastOkAt;
    private volatile long lastRttMs;
    private volatile int consecutive;
    private volatile String lastError = "";

    public DeviceRunner(DeviceSpec spec, DeviceProfile profile) {
        this(spec, profile, Drivers::create);
    }

    public DeviceRunner(DeviceSpec spec, DeviceProfile profile, Function<Endpoint, Driver> drivers) {
        this.spec = spec;
        this.profile = profile;
        this.drivers = drivers;
        this.blocks = plan(profile.resources());
        long now = System.currentTimeMillis();
        for (Resource r : profile.resources()) {
            latest.put(key(r), Reading.bad(key(r), Double.NaN, now, Quality.NO_CONNECTION));
        }
    }

    /** 把可读点位按数据区排序后合并成连续块。 */
    static List<Block> plan(List<Resource> resources) {
        List<Block> out = new ArrayList<>();
        Map<Resource.Table, List<Resource>> byTable = new HashMap<>();
        for (Resource r : resources) {
            if (r.access().contains("R")) {
                byTable.computeIfAbsent(r.table(), k -> new ArrayList<>()).add(r);
            }
        }
        for (Resource.Table t : Resource.Table.values()) {
            List<Resource> rs = new ArrayList<>(byTable.getOrDefault(t, List.of()));
            rs.sort(Comparator.comparingInt(Resource::offset));
            int limit = t == Resource.Table.COIL || t == Resource.Table.DISCRETE ? MAX_BITS : MAX_REGS;
            int start = -1;
            int end = -1;
            List<Resource> members = new ArrayList<>();
            for (Resource r : rs) {
                int rEnd = r.offset() + r.width();
                if (start >= 0 && r.offset() <= end && rEnd - start <= limit) {
                    end = Math.max(end, rEnd);
                    members.add(r);
                    continue;
                }
                if (start >= 0) {
                    out.add(new Block(t, start, end - start, List.copyOf(members)));
                }
                start = r.offset();
                end = rEnd;
                members = new ArrayList<>(List.of(r));
            }
            if (start >= 0) {
                out.add(new Block(t, start, end - start, List.copyOf(members)));
            }
        }
        return out;
    }

    /** 读请求次数（每个采集周期）。 */
    public int requestsPerPoll() {
        return blocks.size();
    }

    public String key(Resource r) {
        return spec.id() + "." + r.name();
    }

    public DeviceSpec spec() {
        return spec;
    }

    public DeviceProfile profile() {
        return profile;
    }

    public void start() {
        running = true;
        Thread.ofVirtual().name("hw-" + spec.id()).start(this::loop);
    }

    private void loop() {
        while (running) {
            long wait = spec.pollMs();
            try {
                pollOnce();
            } catch (Exception e) {
                if (consecutive >= spec.degradeAfter()) {
                    wait = spec.degradeMs();
                }
            }
            sleep(wait);
        }
    }

    /** 采集一次（也用于界面上的“连接测试”）。失败时抛出异常，并已更新状态与读数质量。 */
    public void pollOnce() throws Exception {
        synchronized (io) {
            long t0 = System.currentTimeMillis();
            try {
                ensureConnected();
                for (Block b : blocks) {
                    int[] words = driver.read(spec.unitId(), b.table(), b.offset(), b.count());
                    long now = System.currentTimeMillis();
                    for (Resource r : b.members()) {
                        int[] w = new int[r.width()];
                        System.arraycopy(words, r.offset() - b.offset(), w, 0, w.length);
                        double raw = r.decode(w);
                        Quality q = r.judge(raw);
                        latest.put(key(r), new Reading(key(r), r.toEng(raw), q == Quality.GOOD, now, q));
                    }
                }
                polls++;
                consecutive = 0;
                lastOkAt = System.currentTimeMillis();
                lastRttMs = lastOkAt - t0;
                lastError = "";
                state = State.CONNECTED;
            } catch (Exception e) {
                fail(e);
                throw e;
            }
        }
    }

    private void ensureConnected() throws Exception {
        if (driver != null) {
            return;
        }
        state = State.CONNECTING;
        Endpoint ep = Endpoint.parse(onBackup && spec.backup() != null ? spec.backup() : spec.endpoint());
        Driver d = drivers.apply(ep);
        d.connect(ep, spec.timeoutMs());
        driver = d;
        reconnects++;
    }

    private void fail(Exception e) {
        errors++;
        consecutive++;
        lastError = e.getMessage() == null ? e.toString() : e.getMessage();
        long now = System.currentTimeMillis();
        for (Resource r : profile.resources()) {
            latest.put(key(r), Reading.bad(key(r), Double.NaN, now, Quality.NO_CONNECTION));
        }
        if (driver != null) {
            driver.close();
            driver = null;
        }
        if (consecutive >= spec.degradeAfter()) {
            state = State.DEGRADED;
            if (spec.backup() != null && consecutive % spec.degradeAfter() == 0) {
                onBackup = !onBackup;
            }
        } else {
            state = State.DISCONNECTED;
        }
    }

    /** 各点位最新读数；成功读到的时间超过 staleMs 的判为“数据过期”。 */
    public Map<String, Reading> sample() {
        long now = System.currentTimeMillis();
        Map<String, Reading> out = new HashMap<>();
        latest.forEach((k, r) -> out.put(k, r.valid() && now - r.time() > spec.staleMs()
                ? Reading.bad(k, r.value(), r.time(), Quality.STALE) : r));
        return out;
    }

    /**
     * 写控制输出（工程量），写入后回读确认。返回是否成功；每次调用都记入命令日志。
     */
    public boolean write(String point, double value) {
        Resource r = profile.resource(point);
        long t0 = System.currentTimeMillis();
        String note;
        boolean ok = false;
        if (!r.writable()) {
            note = "点位只读";
        } else {
            synchronized (io) {
                try {
                    ensureConnected();
                    int[] w = r.encode(r.toRaw(value));
                    driver.write(spec.unitId(), r.table(), r.offset(), w);
                    int[] back = driver.read(spec.unitId(), r.table(), r.offset(), r.width());
                    ok = Arrays.equals(w, back);
                    note = ok ? "已写入并回读一致" : "回读不一致：" + Arrays.toString(back);
                } catch (Exception e) {
                    fail(e);
                    note = "写入失败：" + lastError;
                }
            }
        }
        synchronized (commands) {
            commands.addFirst(new Command(t0, point, value, ok, System.currentTimeMillis() - t0, note));
            while (commands.size() > LOG_LIMIT) {
                commands.removeLast();
            }
        }
        return ok;
    }

    public List<Command> commands() {
        synchronized (commands) {
            return List.copyOf(commands);
        }
    }

    public Status status() {
        Endpoint ep = Endpoint.parse(onBackup && spec.backup() != null ? spec.backup() : spec.endpoint());
        return new Status(spec.id(), running || state != State.DISCONNECTED ? state : State.DISCONNECTED, ep.toString(),
                onBackup, polls, errors, reconnects, lastOkAt, lastRttMs, consecutive, lastError);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        running = false;
        synchronized (io) {
            if (driver != null) {
                driver.close();
                driver = null;
            }
            state = State.DISABLED;
        }
    }
}
