package cn.edu.cumt.kjeval.eval.lock;

import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.eval.harness.StationProbe;
import cn.edu.cumt.kjeval.eval.harness.TestContext;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.RemoteRule;
import cn.edu.cumt.kjeval.kj.model.SensorKind;
import cn.edu.cumt.kjeval.kj.model.WindLock;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 闭锁逻辑全覆盖测试：从矿井配置中的“测点—断电器”关联关系（即 CDDY 文件中的 D 断电关系）自动生成测试用例，
 * 逐条执行并计时，结果记入闭锁测试台账。
 * <p>思路参考陈向飞《工矿自动化》2022,48(6)：依据 AQ 6201—2019 第5.5.2条把逻辑控制分为甲烷超限/故障闭锁、甲烷风电闭锁等类，
 * 逐条测试，计时从发出命令起到最后一台断电器断电止。该文用的是硬件装置，本平台在通信层面用软件实现同样的流程。
 * <p>测试周期按《煤矿安全规程》(2025)第531条：甲烷电闭锁和风电闭锁功能每 15 天至少测试 1 次；
 * 可能造成局部通风机停电的，每半年至少测试 1 次。
 */
public final class LockMatrix {
    /** 就地控制执行时间上限（AQ 6201—2019 第5.7.5条，已核对原文）。 */
    public static final long LOCAL_LIMIT_MS = 2000;
    /** 异地控制执行时间上限：2 × 最大巡检周期上限 20s。 */
    public static final long REMOTE_LIMIT_MS = 40_000;
    public static final int PERIOD_HALF_MONTH = 15;
    public static final int PERIOD_HALF_YEAR = 182;

    /** 用例类型。 */
    public enum Kind {
        METHANE("甲烷电闭锁"), FAULT("故障闭锁"), WIND("风电闭锁"), REMOTE("异地断电");

        public final String label;

        Kind(String label) {
            this.label = label;
        }
    }

    /** 一条测试用例。 */
    public record LockCase(String id, Kind kind, int region, String trigger, String triggerName, int relayRegion,
                           List<String> relays, double cut, double restore, int periodDays, String basis) {
        public String describe() {
            return switch (kind) {
                case METHANE -> triggerName + " ≥" + cut + "% → 断电 " + String.join("、", relays) + "；<" + restore + "% 复电";
                case FAULT -> triggerName + " 断线 → 断电 " + String.join("、", relays) + "；恢复后解锁";
                case WIND -> "局扇 " + trigger + " 停 → 断电 " + String.join("、", relays) + "；甲烷>3.0% 禁止启动局扇";
                case REMOTE -> "区域" + region + " " + triggerName + " ≥" + cut + "% → 区域" + relayRegion + " 断电 "
                        + String.join("、", relays);
            };
        }
    }

    /** 一条用例的执行结果。 */
    public record CaseResult(String id, String kind, int region, String description, boolean passed, long cutMs,
                             long restoreMs, long limitMs, List<String> steps, long at) {
    }

    private LockMatrix() {
    }

    /** 按配置生成全部用例。 */
    public static List<LockCase> generate(MineConfig mine) {
        List<LockCase> out = new ArrayList<>();
        for (RegionConfig r : mine.regions()) {
            for (PointConfig p : r.points()) {
                if (p.cutRelays().isEmpty()) {
                    continue;
                }
                if (p.kind() == SensorKind.METHANE && p.thresholds() != null && p.thresholds().cuts()) {
                    out.add(new LockCase("L" + r.id() + "-" + p.id() + "-CH4", Kind.METHANE, r.id(), p.id(), p.name(), r.id(),
                            p.cutRelays(), p.thresholds().cut(), p.thresholds().restore(), PERIOD_HALF_MONTH,
                            p.thresholds().basis() + "；第528条甲烷电闭锁"));
                }
                if (p.faultLock()) {
                    out.add(new LockCase("L" + r.id() + "-" + p.id() + "-FLT", Kind.FAULT, r.id(), p.id(), p.name(), r.id(),
                            p.cutRelays(), Double.NaN, Double.NaN, PERIOD_HALF_MONTH,
                            "《煤矿安全规程》(2025)第528条：与闭锁控制有关的设备故障时必须断电并闭锁，恢复后自动解锁"));
                }
            }
            WindLock w = r.windLock();
            if (w != null) {
                List<String> relays = new ArrayList<>(w.cutRelays());
                out.add(new LockCase("L" + r.id() + "-" + w.fanPoint() + "-WND", Kind.WIND, r.id(), w.fanPoint(),
                        "局部通风机 " + w.fanPoint(), r.id(), relays, WindLock.LOCK_ABOVE, WindLock.UNLOCK_BELOW,
                        PERIOD_HALF_YEAR, "AQ 6201—2019 第5.5.2.2条；规程第531条：可能造成局部通风机停电的，每半年至少测试1次"));
            }
        }
        for (RemoteRule rule : mine.remoteRules()) {
            RegionConfig src = mine.region(rule.sensorRegion());
            PointConfig p = src.point(rule.sensorPoint());
            out.add(new LockCase("L" + rule.id(), Kind.REMOTE, rule.sensorRegion(), p.id(), p.name(), rule.relayRegion(),
                    List.of(rule.relayId()), p.thresholds().cut(), p.thresholds().restore(), PERIOD_HALF_MONTH,
                    rule.basis()));
        }
        return out;
    }

    /** 执行一条用例。调用前后由本方法负责建立基线和清除注入。 */
    public static CaseResult run(TestContext c, LockCase k) {
        c.beginItem();
        long at = System.currentTimeMillis();
        long limit = k.kind() == Kind.REMOTE ? REMOTE_LIMIT_MS : LOCAL_LIMIT_MS;
        long cutMs = -1;
        long restoreMs = -1;
        boolean ok;
        try {
            StationProbe p = c.probe(k.region());
            StationProbe dst = c.probe(k.relayRegion());
            require(c.baseline(k.region(), 15_000), "触发区域无法建立基线");
            if (k.relayRegion() != k.region()) {
                require(c.baseline(k.relayRegion(), 15_000), "被控区域无法建立基线");
                TestContext.sleep(2 * c.mine().pollMs());
            }
            long wait = k.kind() == Kind.REMOTE ? REMOTE_LIMIT_MS + 5000 : 10_000;
            long t0;
            switch (k.kind()) {
                case METHANE, REMOTE -> {
                    t0 = p.inject(k.trigger(), round(k.cut() + 0.1));
                    c.step("注入 " + k.triggerName() + " = " + round(k.cut() + 0.1) + "%（断电浓度 " + k.cut() + "%）");
                }
                case FAULT -> {
                    t0 = System.currentTimeMillis();
                    p.call(Packet.of("FAULT").put("point", k.trigger()).put("on", "true")).orThrow();
                    c.step("模拟 " + k.triggerName() + " 断线");
                }
                default -> {
                    t0 = System.currentTimeMillis();
                    p.call(Packet.of("FAN").put("on", "false")).orThrow();
                    c.step("停止局部通风机 " + k.trigger());
                }
            }
            cutMs = awaitAll(dst, k.relays(), false, t0, wait);
            c.step(cutMs < 0 ? "断电器未全部动作" : "断电器 " + String.join("、", k.relays()) + " 全部断电，用时 " + cutMs + "ms（至最后一台）");
            boolean lockOk = true;
            if (k.kind() == Kind.WIND && cutMs >= 0) {
                RegionConfig r = c.mine().region(k.region());
                String ch4 = r.windLock().methanePoint();
                p.inject(ch4, 3.2);
                TestContext.sleep(1000);
                lockOk = !p.call(Packet.of("FAN").put("on", "true")).isOk();
                c.step(lockOk ? ch4 + " = 3.2% 时启动局扇被拒绝（闭锁有效）" : "错误：甲烷 3.2% 时局扇仍能启动");
                p.inject(ch4, TestContext.SAFE_CH4);
                TestContext.sleep(1000);
            }
            long t1;
            switch (k.kind()) {
                case METHANE, REMOTE -> {
                    t1 = p.inject(k.trigger(), round(k.restore() - 0.05));
                    c.step("降到 " + round(k.restore() - 0.05) + "%（复电浓度 " + k.restore() + "%）");
                }
                case FAULT -> {
                    t1 = System.currentTimeMillis();
                    p.call(Packet.of("FAULT").put("point", k.trigger()).put("on", "false")).orThrow();
                    c.step("传感器恢复");
                }
                default -> {
                    t1 = System.currentTimeMillis();
                    Packet r = p.call(Packet.of("FAN").put("on", "true"));
                    c.step(r.isOk() ? "甲烷正常，局扇启动" : "局扇启动失败：" + r.str("message"));
                }
            }
            restoreMs = awaitAll(dst, k.relays(), true, t1, wait);
            c.step(restoreMs < 0 ? "未自动复电" : "自动复电，用时 " + restoreMs + "ms");
            ok = cutMs >= 0 && cutMs <= limit && restoreMs >= 0 && lockOk;
        } catch (Exception e) {
            c.step("测试中止：" + e.getMessage());
            ok = false;
        } finally {
            try {
                c.probe(k.region()).clear();
                if (k.relayRegion() != k.region()) {
                    c.probe(k.relayRegion()).clear();
                }
                if (k.kind() == Kind.WIND) {
                    c.probe(k.region()).call(Packet.of("FAN").put("on", "true"));
                }
            } catch (Exception ignored) {
                // 清理失败不影响结果
            }
        }
        return new CaseResult(k.id(), k.kind().label, k.region(), k.describe(), ok, cutMs, restoreMs, limit,
                List.copyOf(c.steps()), at);
    }

    /** 依次执行用例，每条结束后回调。 */
    public static List<CaseResult> runAll(MineConfig mine, List<LockCase> cases, Consumer<String> progress,
                                          Consumer<CaseResult> each) {
        List<CaseResult> out = new ArrayList<>();
        try (TestContext c = new TestContext(mine, progress)) {
            for (LockCase k : cases) {
                progress.accept("[" + k.id() + "] " + k.kind().label + "：" + k.describe());
                CaseResult r = run(c, k);
                progress.accept("[" + k.id() + "] " + (r.passed() ? "合格" : "不合格"));
                out.add(r);
                each.accept(r);
            }
        }
        return out;
    }

    private static long awaitAll(StationProbe p, List<String> relays, boolean power, long since, long timeout) {
        long last = -1;
        for (String rid : relays) {
            long t = p.awaitRelay(rid, power, since, timeout);
            if (t < 0) {
                return -1;
            }
            last = Math.max(last, t);
        }
        return last - since;
    }

    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }

    private static void require(boolean cond, String why) {
        if (!cond) {
            throw new IllegalStateException(why);
        }
    }
}
