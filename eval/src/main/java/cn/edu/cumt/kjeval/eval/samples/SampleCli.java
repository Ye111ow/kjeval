package cn.edu.cumt.kjeval.eval.samples;

import cn.edu.cumt.kjeval.common.Args;
import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.eval.harness.ApiClient;
import cn.edu.cumt.kjeval.eval.harness.StationProbe;
import cn.edu.cumt.kjeval.eval.harness.TestContext;
import cn.edu.cumt.kjeval.eval.lock.LockLedger;
import cn.edu.cumt.kjeval.eval.lock.LockMatrix;
import cn.edu.cumt.kjeval.kj.center.DemoAccounts;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import com.fasterxml.jackson.databind.JsonNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/**
 * 样例数据：让各页面打开时就有内容，验收时不必自己先制造数据。
 * <ul>
 *   <li>首次运行：把 samples/ 中真实运行得到的检测报告（合规、缺陷）、容量测评结果、知识库回测结果复制到桌面端默认读取的位置，
 *       并执行一遍闭锁全覆盖测试，写入闭锁测试台账；</li>
 *   <li>每次启动：经分站测试接口与链路故障服务，在三个区域同时制造几个典型事件——回风隅角甲烷超限断电、传感器断线（故障闭锁）、
 *       局部通风机停风（风电闭锁）、分站通信中断，再以调度主任身份录入一条处置记录、下发一次遥控断电与复电。
 *       这些事件由被测系统真实处理，报警台账、历史记录、日（班）报表和操作记录中因此都有当天的数据。</li>
 * </ul>
 * 报警台账只保存在中心站内存中，重启后清空，所以事件每次启动都重新制造；历史库与闭锁台账会保留。
 * 处置记录和遥控原因都以“样例”开头，便于与真实操作区分。
 * <p>用法：SampleCli [--config config/mine-dev.json] [--user diaodu] [--first true|false]
 */
public final class SampleCli {
    private static final Path MARK = Path.of("runtime", "samples", "installed.txt");

    private SampleCli() {
    }

    public static void main(String[] args) throws Exception {
        Args a = Args.parse(args);
        MineConfig mine = Json.read(Path.of(a.get("config", "config/mine-dev.json")), MineConfig.class);
        boolean first = a.has("first") ? a.flag("first", false) : !Files.exists(MARK);
        String user = a.get("user", "diaodu");
        String password = a.get("password", System.getenv("KJ_PASSWORD"));
        if (password == null) {
            password = DemoAccounts.password(user);
        }
        run(mine, user, password, first, System.out::println);
    }

    /** 生成样例数据；first 为 true 时另外复制样例结果并执行闭锁全覆盖测试。 */
    public static void run(MineConfig mine, String user, String password, boolean first, Consumer<String> log) throws Exception {
        long t0 = System.currentTimeMillis();
        if (first) {
            copySamples(log);
        }
        try (TestContext ctx = new TestContext(mine, s -> { })) {
            ApiClient center = waitCenter(ctx, log);
            if (center == null) {
                log.accept("样例数据：中心站未就绪，跳过（被测系统启动后可再次运行 bin\\kj-samples.cmd）");
                return;
            }
            events(ctx, mine, log);
            operations(ctx, center, user, password, log);
            if (first) {
                lockTests(mine, log);
                Files.createDirectories(MARK.getParent());
                Files.writeString(MARK, "样例数据已于 " + LocalDateTime.now() + " 安装\n");
            }
        }
        log.accept("样例数据已生成，用时 " + (System.currentTimeMillis() - t0) / 1000 + " s");
    }

    // ---------- 样例结果文件 ----------

    private static void copySamples(Consumer<String> log) throws Exception {
        Map<String, Path> files = Map.of(
                "compliant.json", Path.of("runtime", "reports", "compliant.json"),
                "defect.json", Path.of("runtime", "reports", "defect.json"),
                "capacity-dev.json", Path.of("runtime", "capacity", "capacity-dev.json"),
                "kb-backtest.json", Path.of("runtime", "kb", "backtest.json"));
        for (Map.Entry<String, Path> e : files.entrySet()) {
            Path src = Path.of("samples", e.getKey());
            if (Files.exists(src) && !Files.exists(e.getValue())) {
                Files.createDirectories(e.getValue().getParent());
                Files.copy(src, e.getValue());
            }
        }
        log.accept("样例数据：已载入检测报告（合规、缺陷）、容量测评结果与知识库回测结果（samples 目录，均为实际运行结果）");
    }

    // ---------- 现场事件 ----------

    private static ApiClient waitCenter(TestContext ctx, Consumer<String> log) {
        for (int i = 0; i < 60; i++) {
            ApiClient c = ctx.activeCenter();
            if (c != null) {
                boolean all = true;
                for (RegionConfig r : ctx.mine().regions()) {
                    try {
                        JsonNode s = ctx.stationStatus(c, r.id());
                        all &= s != null && s.path("online").asBoolean();
                    } catch (Exception e) {
                        all = false;
                    }
                }
                if (all) {
                    return c;
                }
            }
            if (i == 0) {
                log.accept("样例数据：等待分站上线……");
            }
            TestContext.sleep(1000);
        }
        return null;
    }

    /** 三个区域同时制造事件，约 20 s。 */
    private static void events(TestContext ctx, MineConfig mine, Consumer<String> log) throws Exception {
        List<RegionConfig> rs = mine.regions();
        ExecutorService pool = Executors.newFixedThreadPool(rs.size());
        List<Future<?>> fs = new ArrayList<>();
        log.accept("样例数据：制造甲烷超限、传感器断线、局扇停风与通信中断事件（约 20 s）……");
        // 先建立基线：甲烷测点处于安全浓度、各断电器供电（分站刚启动时断电器可能尚未复电）
        for (int i = 0; i < rs.size() - 1; i++) {
            ctx.baseline(rs.get(i).id(), 15_000);
        }
        for (int i = 0; i < rs.size(); i++) {
            RegionConfig r = rs.get(i);
            int role = i;
            fs.add(pool.submit(() -> {
                try {
                    if (role == rs.size() - 1 && rs.size() > 1) {
                        linkDown(ctx, r, log);
                    } else if (r.windLock() != null) {
                        sensorFault(ctx, r, log);
                        fanStop(ctx, r, log);
                    } else {
                        overrun(ctx, r, log);
                    }
                } catch (Exception e) {
                    log.accept("  区域 " + r.id() + " 事件未完成：" + e.getMessage());
                }
                return null;
            }));
        }
        for (Future<?> f : fs) {
            f.get();
        }
        pool.shutdown();
    }

    /** 新建分站探针（每个事件单独连接，用完关闭）。 */
    private static StationProbe probe(TestContext ctx, int region) throws java.io.IOException {
        var topo = ctx.mine().topology();
        StationProbe p = new StationProbe(region, topo.stationHost(region), topo.stationTestPort(region));
        p.start();
        return p;
    }

    /** 断电浓度最高的甲烷测点注入超限值（相当于通标准气样），断电后保持 5 s 再恢复。 */
    private static void overrun(TestContext ctx, RegionConfig r, Consumer<String> log) throws Exception {
        var p = r.points().stream().filter(x -> x.thresholds() != null && x.thresholds().cuts() && !x.cutRelays().isEmpty())
                .max((x, y) -> Double.compare(x.thresholds().cut(), y.thresholds().cut())).orElse(null);
        if (p == null) {
            return;
        }
        String relay = p.cutRelays().get(0);
        double v = Math.round((p.thresholds().cut() + 0.1) * 100) / 100.0;
        try (StationProbe sp = probe(ctx, r.id())) {
            long t = sp.inject(p.id(), v);
            long cut = sp.awaitRelay(relay, false, t, 10_000);
            log.accept("  区域 " + r.id() + "：" + p.name() + " 注入 " + v + "%，" + relay + (cut > 0 ? " 断电" : " 未断电"));
            TestContext.sleep(5000);
            sp.clear();
            sp.awaitRelay(relay, true, System.currentTimeMillis(), 10_000);
        }
    }

    /** 带故障闭锁的甲烷测点断线 4 s，再恢复。 */
    private static void sensorFault(TestContext ctx, RegionConfig r, Consumer<String> log) throws Exception {
        var p = r.points().stream().filter(x -> x.faultLock() && !x.cutRelays().isEmpty())
                .reduce((x, y) -> y).orElse(null);
        if (p == null) {
            return;
        }
        String relay = p.cutRelays().get(0);
        try (StationProbe sp = probe(ctx, r.id())) {
            long t = System.currentTimeMillis();
            sp.call(Packet.of("FAULT").put("point", p.id()).put("on", "true")).orThrow();
            long cut = sp.awaitRelay(relay, false, t, 10_000);
            log.accept("  区域 " + r.id() + "：" + p.name() + " 断线，" + relay + (cut > 0 ? " 断电（故障闭锁）" : " 未断电"));
            TestContext.sleep(4000);
            sp.call(Packet.of("FAULT").put("point", p.id()).put("on", "false")).orThrow();
            sp.clear();
            sp.awaitRelay(relay, true, System.currentTimeMillis(), 10_000);
        }
    }

    /** 局部通风机停 3 s，再启动。 */
    private static void fanStop(TestContext ctx, RegionConfig r, Consumer<String> log) throws Exception {
        String relay = r.windLock().cutRelays().get(0);
        try (StationProbe sp = probe(ctx, r.id())) {
            long t = System.currentTimeMillis();
            sp.call(Packet.of("FAN").put("on", "false")).orThrow();
            long cut = sp.awaitRelay(relay, false, t, 10_000);
            log.accept("  区域 " + r.id() + "：局部通风机停风，" + relay + (cut > 0 ? " 断电（风电闭锁）" : " 未断电"));
            TestContext.sleep(3000);
            sp.call(Packet.of("FAN").put("on", "true")).orThrow();
            sp.awaitRelay(relay, true, System.currentTimeMillis(), 10_000);
        }
    }

    /** 链路中断到中心站判定分站不通，保持 3 s 后恢复。 */
    private static void linkDown(TestContext ctx, RegionConfig r, Consumer<String> log) throws Exception {
        if (!ctx.linkAvailable()) {
            return;
        }
        ApiClient c = ctx.activeCenter();
        ctx.link("DOWN", r.id(), Map.of("on", "true"));
        long off = c == null ? -1 : ctx.awaitOnline(c, r.id(), false, 20_000);
        log.accept("  区域 " + r.id() + "：链路中断，" + (off > 0 ? "中心站判定分站不通" : "中心站未判定分站不通"));
        TestContext.sleep(3000);
        ctx.link("DOWN", r.id(), Map.of("on", "false"));
        if (c != null) {
            ctx.awaitOnline(c, r.id(), true, 20_000);
        }
    }

    // ---------- 处置与遥控 ----------

    private static void operations(TestContext ctx, ApiClient center, String user, String password, Consumer<String> log) {
        try {
            Packet login = center.call(Packet.of("LOGIN").put("username", user).put("password", password));
            if (!login.isOk()) {
                log.accept("样例数据：登录失败，跳过处置与遥控（" + login.str("message", "") + "）");
                return;
            }
            String token = login.str("token", "");
            // 超限报警、传感器故障、分站不通各录入一条处置记录，其余留作待处置
            Map<String, String[]> how = Map.of(
                    "001", new String[]{"样例：回风隅角甲烷浓度升高（标准气样注入）", "样例：核查通风与传感器，浓度回落后复电"},
                    "004", new String[]{"样例：甲烷传感器断线", "样例：检查传感器电缆与接线盒，恢复后复测"},
                    "006", new String[]{"样例：分站通信线路中断", "样例：检查交换机与光缆，恢复后核对断网期间续传数据"});
            Map<String, Long> pick = new java.util.HashMap<>();
            for (JsonNode a : center.call(Packet.of("ALARMS").put("since", 0)).orThrow().list("items")) {
                String code = a.path("code").asText();
                if (how.containsKey(code) && a.path("handledAt").asLong() == 0 && a.path("end").asLong() > 0) {
                    pick.putIfAbsent(code, a.path("id").asLong());
                }
            }
            for (Map.Entry<String, Long> e : pick.entrySet()) {
                String[] cm = how.get(e.getKey());
                center.call(Packet.of("HANDLE").put("id", e.getValue()).put("token", token).put("cause", cm[0]).put("measure", cm[1]))
                        .orThrow();
            }
            log.accept("  已为 " + pick.size() + " 条报警录入处置记录（其余留作待处置）");
            RegionConfig last = ctx.mine().regions().get(ctx.mine().regions().size() - 1);
            if (!last.relays().isEmpty()) {
                String relay = last.relays().get(0).id();
                for (boolean cut : new boolean[]{true, false}) {
                    center.call(Packet.of("REMOTE_CONTROL").put("region", last.id()).put("relay", relay).put("cut", cut)
                            .put("reason", "样例：遥控" + (cut ? "断电" : "复电") + "演示").put("password", password).put("token", token))
                            .orThrow();
                    TestContext.sleep(3000);
                }
                log.accept("  已下发区域 " + last.id() + " 断电器 " + relay + " 的遥控断电与复电（记入操作记录）");
            }
        } catch (Exception e) {
            log.accept("样例数据：处置与遥控未完成：" + e.getMessage());
        }
    }

    // ---------- 闭锁全覆盖测试 ----------

    private static void lockTests(MineConfig mine, Consumer<String> log) throws Exception {
        List<LockMatrix.LockCase> all = LockMatrix.generate(mine);
        LockLedger ledger = new LockLedger(Path.of("runtime", "ledger", "lock-tests.json"));
        log.accept("样例数据：执行闭锁全覆盖测试（" + all.size() + " 条用例，约 30 s），结果写入闭锁测试台账……");
        List<LockMatrix.CaseResult> rs = LockMatrix.runAll(mine, all, s -> { }, r -> {
            try {
                ledger.append(r, all.stream().filter(k -> k.id().equals(r.id())).findFirst().orElseThrow(), "KJEval 自动测试");
            } catch (Exception e) {
                log.accept("  台账写入失败：" + e.getMessage());
            }
        });
        log.accept("  闭锁用例合格 " + rs.stream().filter(LockMatrix.CaseResult::passed).count() + " / " + rs.size());
    }
}
