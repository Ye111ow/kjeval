package cn.edu.cumt.kjeval.eval.capacity;

import cn.edu.cumt.kjeval.common.Args;
import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.eval.harness.ApiClient;
import cn.edu.cumt.kjeval.eval.harness.StationProbe;
import cn.edu.cumt.kjeval.eval.link.LinkFaultService;
import cn.edu.cumt.kjeval.kj.model.CapacityMine;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.Topology;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 巡检周期容量测评：在不同分站数、每站测点数和传输方式下，实测中心站的巡检周期和最大巡检周期。
 * <ul>
 *   <li>以太网并行轮询：中心站与每个分站各有一条 TCP 连接，并行轮询（升级改造方案要求主干网采用工业以太网）；</li>
 *   <li>RS485 串行总线：所有分站共用一条总线，中心站逐站轮询；链路代理按指定速率限速
 *       （默认 2400bit/s，取自 KJ770-F2 分站 RS485 传感器接口的厂商公开参数），每字节按 10bit 计。</li>
 * </ul>
 * 测量方法：
 * <ol>
 *   <li>实际巡检周期：观察窗口内每 100ms 读取中心站状态，统计每个分站相邻两次成功应答的间隔，取平均值与最大值；</li>
 *   <li>最大巡检周期：按 AQ 6201—2019 第3.25条定义（测点值变化到主机显示的最大时间），
 *       对最后一个分站的测点做 3 次阶跃注入，测量中心站显示新值的用时，取最大值；</li>
 *   <li>最坏情况上界 = 最大轮询间隔 + 采样间隔 1s。阶跃次数有限，可能测不到最坏相位，因此以两者中较大者与 20s 上限比较。</li>
 * </ol>
 * 每组实验都重新启动分站机架、链路故障服务和中心站，互不影响。
 */
public final class CapacityExperiment {
    /** 最大巡检周期上限（煤安监函〔2016〕5 号升级改造方案）。 */
    public static final long POLL_LIMIT_MS = 20_000;
    /** 分站采样间隔（分站每秒采样一次）。 */
    public static final long SAMPLE_MS = 1000;

    /** 最坏情况上界：测点在刚采样后变化，要等下一次采样，再等最长的一次轮询间隔才能被中心站取走。 */
    public static long worstBound(Run r) {
        return r.maxCycleMs() < 0 ? -1 : r.maxCycleMs() + SAMPLE_MS;
    }

    /** 判定值：阶跃实测最大值与最坏情况上界中的较大者。 */
    public static long judged(Run r) {
        return Math.max(r.maxDisplayMs(), worstBound(r));
    }

    /** 一组实验条件。 */
    public record Condition(String bus, int stations, int points, long bps) {
        public String label() {
            return ("serial".equals(bus) ? "RS485串行 " + bps + "bit/s" : "以太网并行") + "，" + stations + " 站×" + points + " 点";
        }
    }

    /** 一组实验结果。 */
    public record Run(String bus, int stations, int points, long bps, int transactionBytes, double theoreticalCycleMs,
                      double meanCycleMs, long maxCycleMs, long maxDisplayMs, List<Long> displayRounds, long samples,
                      boolean passed, String note) {
    }

    /** 整份容量测评报告。 */
    public record Report(String title, String started, String mode, long pollMs, long limitMs, List<Run> runs,
                         List<String> method) {
    }

    private final String mode;
    private final long pollMs;
    private final Path work;
    private final Consumer<String> log;

    public CapacityExperiment(String mode, long pollMs, Path work, Consumer<String> log) {
        this.mode = mode;
        this.pollMs = pollMs;
        this.work = work;
        this.log = log;
    }

    /** 标准实验计划：以太网并行与 RS485 串行对比，并考察每站测点数从 16 增加到 32 的影响。 */
    public static List<Condition> standardPlan() {
        List<Condition> plan = new ArrayList<>();
        int[] ns = {1, 4, 8, 12, 16, 19};
        for (int n : ns) {
            plan.add(new Condition("parallel", n, 16, 0));
        }
        for (int n : ns) {
            plan.add(new Condition("serial", n, 16, 2400));
        }
        for (int n : ns) {
            if (n > 1) {
                plan.add(new Condition("serial", n, 32, 2400));
            }
        }
        return plan;
    }

    public Report runAll(List<Condition> plan) throws Exception {
        String started = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        List<Run> runs = new ArrayList<>();
        for (Condition c : plan) {
            log.accept("== " + c.label() + " ==");
            Run r;
            try {
                r = run(c);
            } catch (Exception e) {
                log.accept("实验中止：" + e.getMessage());
                r = new Run(c.bus(), c.stations(), c.points(), c.bps(), CapacityMine.transactionBytes(c.points(), 1),
                        theoretical(c), Double.NaN, -1, -1, List.of(), 0, false, "实验中止：" + e.getMessage());
            }
            runs.add(r);
            log.accept(String.format("结果：实际巡检周期 平均 %.0f ms / 最大 %d ms；最大巡检周期（阶跃）%d ms，最坏上界 %d ms；%s",
                    r.meanCycleMs(), r.maxCycleMs(), r.maxDisplayMs(), worstBound(r), r.passed() ? "≤20s 合格" : "超过 20s 或未完成"));
        }
        List<String> method = List.of(
                "以太网并行：中心站与每个分站各一条 TCP 连接，并行轮询；RS485 串行：全部分站共用总线令牌，逐站轮询，链路代理按速率限速（每字节 10bit）",
                "RS485 速率 2400bit/s 取 KJ770-F2 分站 RS485 传感器接口的公开参数，作为低速总线的保守取值；单站测点数上限 32 取自 KJ370-F(B) 分站公开参数",
                "实际巡检周期：观察窗口内每 100ms 读取中心站状态，统计各分站相邻两次成功应答的间隔",
                "最大巡检周期：AQ 6201—2019 第3.25条定义，对最后一个分站做 3 次测点阶跃，测量中心站显示新值的用时，取最大值",
                "最坏情况上界 = 最大轮询间隔 + 分站采样间隔 1s；阶跃次数有限可能测不到最坏相位，判定取两者较大者与 20s 比较",
                "理论周期：串行时 = 分站数 × 单站事务字节数 × 10 / 速率，并行时 = 配置巡检周期；实测值与理论值的差异来自线程调度与帧处理开销",
                "测点数据复用公开数据集通道；全部数值为本平台在本机实际测得，不代表任何厂商产品的性能");
        return new Report("巡检周期容量测评", started, mode, pollMs, POLL_LIMIT_MS, runs, method);
    }

    double theoretical(Condition c) {
        if (!"serial".equals(c.bus())) {
            return pollMs;
        }
        double perStation = CapacityMine.transactionBytes(c.points(), 1) * 10_000.0 / c.bps();
        return Math.max(pollMs, c.stations() * perStation);
    }

    public Run run(Condition c) throws Exception {
        MineConfig mine = CapacityMine.create(mode, c.stations(), c.points(), pollMs);
        Files.createDirectories(work.resolve("logs"));
        Path cfg = work.resolve("mine-" + c.bus() + "-n" + c.stations() + "-p" + c.points() + ".json");
        Files.writeString(cfg, Json.pretty(mine));
        Topology t = mine.topology();
        List<Process> procs = new ArrayList<>();
        String tag = c.bus() + "-n" + c.stations() + "-p" + c.points();
        try {
            procs.add(java("cn.edu.cumt.kjeval.kj.station.StationRack", tag + "-rack", "--config", cfg.toString()));
            awaitPort(t.stationHost(18 + c.stations() - 1), t.stationTestPort(18 + c.stations() - 1), 30_000, "分站机架");
            procs.add(java("cn.edu.cumt.kjeval.eval.link.LinkFaultService", tag + "-link", "--config", cfg.toString()));
            awaitPort(LinkFaultService.apiHost(mine), LinkFaultService.API_PORT, 20_000, "链路故障服务");
            try (ApiClient link = new ApiClient(LinkFaultService.apiHost(mine), LinkFaultService.API_PORT)) {
                link.call(Packet.of("BANDWIDTH_ALL").put("bps", c.bps())).orThrow();
            }
            if (c.bps() > 0) {
                log.accept("全部链路限速 " + c.bps() + " bit/s");
            }
            procs.add(java("cn.edu.cumt.kjeval.kj.center.CenterStation", tag + "-center", "--config", cfg.toString(),
                    "--role", "A", "--bus", c.bus()));
            awaitPort(t.centerHost('A'), t.centerApiPort('A'), 20_000, "中心站");
            double theo = theoretical(c);
            try (ApiClient center = new ApiClient(t.centerHost('A'), t.centerApiPort('A'))) {
                awaitAllOnline(center, (long) (30_000 + 3 * theo));
                sleep((long) Math.max(3000, 2 * theo));
                // 1. 实际巡检周期
                long window = (long) Math.max(30_000, 4 * theo);
                Map<Integer, Long> last = new HashMap<>();
                List<Long> intervals = new ArrayList<>();
                long end = System.currentTimeMillis() + window;
                log.accept("观察 " + window / 1000 + "s，统计各分站应答间隔");
                while (System.currentTimeMillis() < end) {
                    Packet st = center.call(Packet.of("STATUS")).orThrow();
                    for (JsonNode s : st.node("stations")) {
                        int r = s.get("region").asInt();
                        long at = s.get("lastReplyAt").asLong();
                        Long prev = last.put(r, at);
                        if (prev != null && at > prev) {
                            intervals.add(at - prev);
                        }
                    }
                    sleep(100);
                }
                double mean = intervals.stream().mapToLong(Long::longValue).average().orElse(Double.NaN);
                long max = intervals.stream().mapToLong(Long::longValue).max().orElse(-1);
                // 2. 最大巡检周期（阶跃响应）
                int region = 18 + c.stations() - 1;
                List<Long> rounds = new ArrayList<>();
                double[] steps = {0.31, 0.47, 0.39};
                try (StationProbe p = new StationProbe(region, t.stationHost(region), t.stationTestPort(region))) {
                    p.start();
                    for (int i = 0; i < steps.length; i++) {
                        sleep(700 + 300L * i);
                        long t0 = p.inject("P01", steps[i]);
                        long seen = -1;
                        while (System.currentTimeMillis() - t0 < POLL_LIMIT_MS + 15_000) {
                            if (Math.abs(value(center, region, "P01") - steps[i]) < 0.005) {
                                seen = System.currentTimeMillis();
                                break;
                            }
                            sleep(50);
                        }
                        long dt = seen < 0 ? POLL_LIMIT_MS + 15_000 : seen - t0;
                        rounds.add(dt);
                        log.accept("阶跃 " + (i + 1) + "：分站" + region + " P01 → " + steps[i] + "%，中心站显示用时 "
                                + (seen < 0 ? "超时" : dt + " ms"));
                    }
                    p.clear();
                }
                long worst = rounds.stream().mapToLong(Long::longValue).max().orElse(-1);
                long judged = Math.max(worst, max < 0 ? -1 : max + SAMPLE_MS);
                return new Run(c.bus(), c.stations(), c.points(), c.bps(), CapacityMine.transactionBytes(c.points(), 1), theo,
                        Math.round(mean * 10) / 10.0, max, worst, rounds, intervals.size(), worst >= 0 && judged <= POLL_LIMIT_MS,
                        "");
            }
        } finally {
            for (Process p : procs) {
                p.destroy();
            }
            for (Process p : procs) {
                if (!p.waitFor(5, TimeUnit.SECONDS)) {
                    p.destroyForcibly();
                }
            }
            sleep(1500);
        }
    }

    private static double value(ApiClient center, int region, String point) throws IOException {
        for (JsonNode r : center.call(Packet.of("SNAPSHOT")).orThrow().node("regions")) {
            if (r.get("region").asInt() == region) {
                for (JsonNode p : r.get("points")) {
                    if (point.equals(p.get("id").asText())) {
                        return p.get("value").asDouble();
                    }
                }
            }
        }
        return Double.NaN;
    }

    private void awaitAllOnline(ApiClient center, long timeoutMs) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            Packet st = center.tryCall(Packet.of("STATUS"));
            if (st != null && st.node("active").asBoolean()) {
                boolean all = true;
                for (JsonNode s : st.node("stations")) {
                    all &= s.get("online").asBoolean();
                }
                if (all) {
                    log.accept("全部分站已上线");
                    return;
                }
            }
            sleep(300);
        }
        throw new IOException(timeoutMs / 1000 + "s 内未能全部上线");
    }

    private Process java(String main, String logName, String... args) throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        cmd.add("-Xmx256m");
        cmd.add("-cp");
        cmd.add(System.getProperty("java.class.path"));
        cmd.add(main);
        cmd.addAll(List.of(args));
        File out = work.resolve("logs").resolve(logName + ".log").toFile();
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(out).start();
        Runtime.getRuntime().addShutdownHook(new Thread(p::destroyForcibly));
        return p;
    }

    private static void awaitPort(String host, int port, long timeoutMs, String what) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (portBusy(host, port)) {
                return;
            }
            sleep(200);
        }
        throw new IOException(what + "未能在 " + timeoutMs / 1000 + "s 内启动（" + host + ":" + port + "）");
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(Math.max(0, ms));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 用法：CapacityExperiment [--mode dev|lab] [--poll 2000] [--plan standard|quick] [--out 结果.json]
     */
    public static void main(String[] args) throws Exception {
        Args a = Args.parse(args);
        String mode = a.get("mode", "dev");
        long poll = Long.parseLong(a.get("poll", "2000"));
        List<Condition> plan = "quick".equals(a.get("plan"))
                ? List.of(new Condition("parallel", 4, 16, 0), new Condition("serial", 4, 16, 2400))
                : standardPlan();
        CapacityExperiment e = new CapacityExperiment(mode, poll, Path.of("runtime", "capacity"), System.out::println);
        Report r = e.runAll(plan);
        Path out = Path.of(a.get("out", "runtime/capacity/capacity-" + mode + ".json"));
        if (out.getParent() != null) {
            Files.createDirectories(out.getParent());
        }
        Files.writeString(out, Json.pretty(r));
        System.out.println("容量测评结果已保存：" + out.toAbsolutePath());
    }

    /** 端口是否已被其他进程占用（上一组实验的进程尚未退出时等待）。 */
    private static boolean portBusy(String host, int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(host, port), 200);
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
