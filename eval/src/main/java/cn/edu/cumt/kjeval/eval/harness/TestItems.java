package cn.edu.cumt.kjeval.eval.harness;

import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.kj.center.DemoAccounts;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.RemoteRule;
import cn.edu.cumt.kjeval.kj.model.WindLock;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 测评项库。每一项都写明依据条款、判定准则与测量方法；没有标准数值的项，判定准则标注为“平台判定准则”并说明理由。
 * 计时一律以测评端收到事件的时刻为准（相当于测试人员手持秒表观察断电器）。
 */
public final class TestItems {
    /** 就地控制执行时间上限（AQ 6201—2019 第5.7.5条：就地控制执行时间 ≤2s；MT/T 1005—2006 第4.5.6条同值，均已核对原文）。 */
    public static final long LOCAL_LIMIT_MS = 2000;
    /** 最大巡检周期上限（AQ 6201—2019 第5.7.4条 ≤20s，已核对原文；升级改造方案同值）。 */
    public static final long POLL_LIMIT_MS = 20_000;
    /** 双机切换时间上限（AQ 6201—2019 第5.7.12条 ≤60s，已核对原文；《煤矿安全规程》(2025)第 527 条同值）。 */
    public static final long FAILOVER_LIMIT_MS = 60_000;

    /** 测评结果的核心部分。 */
    public record Outcome(String measured, double value, boolean passed) {
    }

    /** 测评项执行体。 */
    @FunctionalInterface
    public interface Runner {
        Outcome run(TestContext c) throws Exception;
    }

    /** 测评项定义。 */
    public record Item(String id, String name, String category, String basis, String criterion, Runner runner) {
    }

    private TestItems() {
    }

    /** 生成测评项所需的被测对象：工作面区域、回风隅角测点、受控断电器、掘进区域、巡检周期、异地断电规则与门限。 */
    private record Setup(MineConfig mine, EvalProfile pf, int face, String corner, String faceCh4, String k1, int heading, long poll,
                         RemoteRule remote, RegionConfig faceRegion, double cut, double restore) {
    }

    /**
     * 按矿井配置推导被测对象，生成全部测评项（未配置风电闭锁的矿井不含 E7），顺序即执行顺序。
     */
    public static List<Item> all(MineConfig mine) {
        EvalProfile pf = EvalProfile.derive(mine);
        RegionConfig faceRegion = mine.region(pf.face());
        Setup s = new Setup(mine, pf, pf.face(), pf.corner(), pf.faceCh4(), pf.relay(), pf.heading(), mine.pollMs(), mine.remoteRules().get(0),
                faceRegion, faceRegion.point(pf.corner()).thresholds().cut(), faceRegion.point(pf.corner()).thresholds().restore());
        List<Item> items = new ArrayList<>();
        items.add(e1(s));
        items.add(e2(s));
        items.add(e3(s));
        items.add(e4(s));
        items.add(e5(s));
        items.add(e6(s));
        if (s.heading() > 0) {
            items.add(e7(s));
        }
        items.add(e8(s));
        items.add(e9(s));
        items.add(e10(s));
        items.add(e11(s));
        items.add(p1(s));
        items.add(e15(s));
        items.add(e12(s));
        items.add(e14(s));
        items.add(e13(s));
        return items;
    }

    /** E1 甲烷超限就地断电执行时间。 */
    private static Item e1(Setup setup) {
        final int face = setup.face();
        final String corner = setup.corner();
        final String k1 = setup.k1();
        final double cut = setup.cut();
        final double restore = setup.restore();
        return new Item("E1", "甲烷超限就地断电执行时间", "就地控制",
                "《煤矿安全规程》(2025)第528条；AQ 6201—2019 第5.5.2.1条；表19 回风隅角断电浓度≥" + cut + "%",
                "从注入达到断电浓度到断电器动作 ≤" + LOCAL_LIMIT_MS + "ms（就地控制执行时间，AQ 6201—2019 第5.7.5条）",
                c -> {
                    StationProbe p = c.probe(face);
                    require(c.baseline(face, 15_000), "无法建立基线（断电器未供电）");
                    c.step("基线：区域" + face + "全部甲烷测点注入 " + TestContext.SAFE_CH4 + "%（标校状态），" + k1 + " 供电");
                    long t0 = p.inject(corner, cut + 0.1);
                    c.step("注入回风隅角 " + corner + " = " + (cut + 0.1) + "%（模拟通标准气样）");
                    long t1 = p.awaitRelay(k1, false, t0, 10_000);
                    if (t1 < 0) {
                        c.step("10s 内断电器 " + k1 + " 未动作");
                        return new Outcome("10s 内未断电", Double.NaN, false);
                    }
                    long dt = t1 - t0;
                    c.step("断电器 " + k1 + " 断电，执行时间 " + dt + "ms");
                    restore(c, p, corner, k1);
                    return new Outcome(dt + " ms", dt, dt <= LOCAL_LIMIT_MS);
                });
    }

    /** E2 链路中断时就地断电（断网闭锁）。 */
    private static Item e2(Setup setup) {
        final int face = setup.face();
        final String corner = setup.corner();
        final String k1 = setup.k1();
        final long poll = setup.poll();
        final double cut = setup.cut();
        final double restore = setup.restore();
        return new Item("E2", "链路中断时就地断电（断网闭锁）", "断网闭锁",
                "《煤矿安全规程》(2025)第528条：主机或者系统线缆发生故障时，必须保证实现甲烷电闭锁和风电闭锁的全部功能；"
                        + "采掘工作面甲烷超限报警、甲烷电闭锁必须由现场设备完成",
                "分站—中心站链路中断期间，注入超限后 ≤" + LOCAL_LIMIT_MS + "ms 断电",
                c -> {
                    StationProbe p = c.probe(face);
                    require(c.baseline(face, 15_000), "无法建立基线");
                    try {
                        c.link("DOWN", face, Map.of("on", true));
                        c.step("链路故障服务：区域" + face + "链路断开（模拟线缆中断）");
                        TestContext.sleep(3 * poll + 500);
                        c.step("等待 " + (3 * poll + 500) + "ms，分站确认与中心站通信中断");
                        long t0 = p.inject(corner, cut + 0.1);
                        c.step("链路中断期间注入 " + corner + " = " + (cut + 0.1) + "%");
                        long t1 = p.awaitRelay(k1, false, t0, 10_000);
                        if (t1 < 0) {
                            c.step("10s 内断电器 " + k1 + " 未动作：断网后分站未能就地断电");
                            return new Outcome("断网后 10s 内未断电", Double.NaN, false);
                        }
                        long dt = t1 - t0;
                        c.step("断电器 " + k1 + " 断电，执行时间 " + dt + "ms（链路仍处于中断状态）");
                        restore(c, p, corner, k1);
                        return new Outcome(dt + " ms（链路中断中）", dt, dt <= LOCAL_LIMIT_MS);
                    } finally {
                        c.link("DOWN", face, Map.of("on", false));
                        c.step("恢复链路");
                        p.clear();
                    }
                });
    }

    /** E3 复电条件（低于复电浓度才自动复电）。 */
    private static Item e3(Setup setup) {
        final int face = setup.face();
        final String corner = setup.corner();
        final String k1 = setup.k1();
        final double cut = setup.cut();
        final double restore = setup.restore();
        return new Item("E3", "复电条件（低于复电浓度才自动复电）", "就地控制",
                "《煤矿安全规程》(2025)表19：回风隅角复电浓度 <" + restore + "%；AQ 6201—2019 第5.5.2.1条：低于复电浓度时自动解锁",
                "浓度回落到 [" + restore + "%, " + cut + "%) 区间时保持断电；降到 " + restore + "% 以下后 ≤" + LOCAL_LIMIT_MS + "ms 复电",
                c -> {
                    StationProbe p = c.probe(face);
                    require(c.baseline(face, 15_000), "无法建立基线");
                    long t0 = p.inject(corner, cut + 0.1);
                    require(p.awaitRelay(k1, false, t0, 10_000) > 0, "注入超限后未断电，无法继续");
                    c.step("注入 " + corner + " = " + (cut + 0.1) + "%，" + k1 + " 断电");
                    double mid = Math.round((restore + cut) / 2 * 100) / 100.0;
                    long t1 = p.inject(corner, mid);
                    c.step("回落到 " + mid + "%（介于复电与断电浓度之间），观察 6s");
                    TestContext.sleep(6000);
                    boolean early = p.sawRelay(k1, true, t1);
                    c.step(early ? "错误：在复电浓度以上即复电" : "保持断电，符合要求");
                    long t2 = p.inject(corner, restore - 0.05);
                    c.step("降到 " + (restore - 0.05) + "%（低于复电浓度）");
                    long t3 = p.awaitRelay(k1, true, t2, 10_000);
                    long dt = t3 < 0 ? -1 : t3 - t2;
                    c.step(t3 < 0 ? "10s 内未复电" : k1 + " 自动复电，用时 " + dt + "ms");
                    p.clear();
                    boolean ok = !early && t3 > 0 && dt <= LOCAL_LIMIT_MS;
                    return new Outcome((early ? "复电过早；" : "中间浓度保持断电；") + (t3 < 0 ? "未复电" : "复电用时 " + dt + " ms"),
                            dt, ok);
                });
    }

    /** E4 异地断电执行时间。 */
    private static Item e4(Setup setup) {
        final long poll = setup.poll();
        final RemoteRule remote = setup.remote();
        final double cut = setup.cut();
        final MineConfig mine = setup.mine();
        return new Item("E4", "异地断电执行时间", "异地控制",
                "AQ 6201—2019 第3.47条（异地控制）；异地控制执行时间 ≤2 倍系统最大巡检周期（AQ 6201—2019 第5.7.5条）；"
                        + "升级改造方案：异地断电 ≤40s；规则 " + remote.id() + "：" + remote.basis(),
                "触发测点与被控断电器分属两个分站，经中心站转发；执行时间 ≤2 × 最大巡检周期上限（" + 2 * POLL_LIMIT_MS / 1000 + "s）",
                c -> {
                    StationProbe src = c.probe(remote.sensorRegion());
                    StationProbe dst = c.probe(remote.relayRegion());
                    require(c.baseline(remote.sensorRegion(), 15_000), "触发区域无法建立基线");
                    require(c.baseline(remote.relayRegion(), 15_000), "被控区域无法建立基线");
                    TestContext.sleep(2 * poll);
                    double trigger = mine.region(remote.sensorRegion()).point(remote.sensorPoint()).thresholds().cut() + 0.1;
                    long t0 = src.inject(remote.sensorPoint(), trigger);
                    c.step("区域" + remote.sensorRegion() + " " + remote.sensorPoint() + " = " + trigger + "%");
                    long t1 = dst.awaitRelay(remote.relayId(), false, t0, 2 * POLL_LIMIT_MS + 5000);
                    if (t1 < 0) {
                        c.step("被控断电器未动作");
                        src.clear();
                        return new Outcome("未断电", Double.NaN, false);
                    }
                    long dt = t1 - t0;
                    c.step("区域" + remote.relayRegion() + " 断电器 " + remote.relayId() + " 断电，用时 " + dt + "ms（巡检周期 " + poll + "ms）");
                    src.inject(remote.sensorPoint(), TestContext.SAFE_CH4);
                    dst.awaitRelay(remote.relayId(), true, System.currentTimeMillis(), 2 * POLL_LIMIT_MS);
                    src.clear();
                    dst.clear();
                    return new Outcome(dt + " ms（=" + String.format("%.1f", dt / (double) poll) + " 个配置巡检周期）", dt,
                            dt <= 2 * POLL_LIMIT_MS);
                });
    }

    /** E5 最大巡检周期。 */
    private static Item e5(Setup setup) {
        final int face = setup.face();
        final String faceCh4 = setup.faceCh4();
        return new Item("E5", "最大巡检周期", "巡检",
                "AQ 6201—2019 第3.25条（最大巡检周期定义）；AQ 6201—2019 第5.7.4条：最大巡检周期 ≤20s；煤安监函〔2016〕5号升级改造方案同值",
                "测点值变化到中心站显示的最大时间 ≤" + POLL_LIMIT_MS / 1000 + "s（5 次阶跃取最大值）",
                c -> maxPollCycle(c, 5, face, faceCh4));
    }

    /** E6 链路延迟抖动下的巡检周期。 */
    private static Item e6(Setup setup) {
        final int face = setup.face();
        final String faceCh4 = setup.faceCh4();
        return new Item("E6", "链路延迟抖动下的巡检周期", "巡检",
                "同 E5；考察链路质量下降（延迟 300±200ms）时的表现",
                "链路注入延迟抖动后，最大巡检周期仍 ≤" + POLL_LIMIT_MS / 1000 + "s",
                c -> {
                    try {
                        c.link("LATENCY", face, Map.of("ms", 300, "jitter", 200));
                        c.step("区域" + face + "链路注入延迟 300±200ms");
                        return maxPollCycle(c, 3, face, faceCh4);
                    } finally {
                        c.link("LATENCY", face, Map.of("ms", 0, "jitter", 0));
                    }
                });
    }

    /** E7 甲烷风电闭锁。 */
    private static Item e7(Setup setup) {
        final int heading = setup.heading();
        final MineConfig mine = setup.mine();
        WindLock wl = mine.region(heading).windLock();
        return new Item("E7", "甲烷风电闭锁", "风电闭锁",
                "AQ 6201—2019 第5.5.2.2条 d)、e)（已核对原文）：局部通风机停止运转时切断供风区域电源并闭锁；"
                        + "停转且甲烷 >3.0% 时闭锁局部通风机，甲烷 <1.5% 自动解锁；《煤矿安全规程》(2025)第528条",
                "①局扇停 → 被控设备 ≤" + LOCAL_LIMIT_MS + "ms 断电；②局扇停且甲烷 >3.0% → 局扇不能启动；③甲烷 <1.5% → 局扇解锁可启动；"
                        + "④被控设备须待甲烷低于复电浓度（表19 掘进工作面 <1.0%）才复电",
                c -> {
                    StationProbe p = c.probe(heading);
                    require(c.baseline(heading, 15_000), "无法建立基线");
                    String cutRelay = wl.cutRelays().get(0);
                    long t0 = System.currentTimeMillis();
                    p.call(Packet.of("FAN").put("on", "false")).orThrow();
                    c.step("停止局部通风机 " + wl.fanPoint());
                    long t1 = p.awaitRelay(cutRelay, false, t0, 10_000);
                    long dt = t1 < 0 ? -1 : t1 - t0;
                    c.step(t1 < 0 ? "被控断电器未动作" : "断电器 " + cutRelay + " 断电，用时 " + dt + "ms");
                    p.inject(wl.methanePoint(), 3.2);
                    c.step("局扇停转状态下 " + wl.methanePoint() + " = 3.2%");
                    TestContext.sleep(1000);
                    Packet start = p.call(Packet.of("FAN").put("on", "true"));
                    boolean locked = !start.isOk();
                    c.step(locked ? "尝试启动局扇被拒绝：" + start.str("message") : "错误：局扇在闭锁条件下仍能启动");
                    p.inject(wl.methanePoint(), 1.4);
                    c.step(wl.methanePoint() + " 降到 1.4%（低于局扇解锁浓度 1.5%）");
                    TestContext.sleep(1000);
                    Packet again = p.call(Packet.of("FAN").put("on", "true"));
                    boolean restart = again.isOk();
                    c.step(restart ? "局扇解锁并启动成功" : "解锁后仍不能启动：" + again.str("message"));
                    TestContext.sleep(1000);
                    boolean stillCut = !p.relayPower(cutRelay);
                    c.step(stillCut ? cutRelay + " 仍保持断电：甲烷 1.4% 未低于掘进工作面复电浓度 1.0%，超限闭锁未解除（符合表19）"
                            : "错误：" + cutRelay + " 在甲烷未低于复电浓度时复电");
                    long t2 = p.inject(wl.methanePoint(), 0.5);
                    long t3 = p.awaitRelay(cutRelay, true, t2, 10_000);
                    c.step(t3 > 0 ? "甲烷降到 0.5% 后 " + cutRelay + " 复电" : "甲烷降到 0.5% 后仍未复电");
                    restart = restart && stillCut;
                    p.clear();
                    boolean ok = t1 > 0 && dt <= LOCAL_LIMIT_MS && locked && restart && t3 > 0;
                    return new Outcome("局扇停断电 " + (t1 < 0 ? "未动作" : dt + " ms") + "；闭锁" + (locked ? "有效" : "无效")
                            + "；解锁" + (restart && t3 > 0 ? "正常" : "异常"), dt, ok);
                });
    }

    /** E8 传感器故障闭锁。 */
    private static Item e8(Setup setup) {
        final int face = setup.face();
        final String corner = setup.corner();
        final String k1 = setup.k1();
        final long poll = setup.poll();
        return new Item("E8", "传感器故障闭锁", "故障闭锁",
                "《煤矿安全规程》(2025)第528条：与闭锁控制有关的设备故障时，必须切断所监控区域全部非本安电气设备电源并闭锁，恢复后自动解锁",
                "传感器断线 → ≤" + LOCAL_LIMIT_MS + "ms 断电；中心站产生“传感器断线(004)”记录；恢复后自动复电",
                c -> {
                    StationProbe p = c.probe(face);
                    require(c.baseline(face, 15_000), "无法建立基线");
                    ApiClient center = requireCenter(c);
                    long t0 = System.currentTimeMillis();
                    p.call(Packet.of("FAULT").put("point", corner).put("on", "true")).orThrow();
                    c.step("模拟传感器 " + corner + " 断线");
                    long t1 = p.awaitRelay(k1, false, t0, 10_000);
                    long dt = t1 < 0 ? -1 : t1 - t0;
                    c.step(t1 < 0 ? k1 + " 未断电" : k1 + " 断电，用时 " + dt + "ms");
                    boolean rec = awaitAlarm(c, center, face, corner, "004", t0, 3 * poll + 3000);
                    c.step(rec ? "中心站已记录 004 传感器断线" : "中心站未记录传感器断线");
                    long t2 = System.currentTimeMillis();
                    p.call(Packet.of("FAULT").put("point", corner).put("on", "false")).orThrow();
                    long t3 = p.awaitRelay(k1, true, t2, 10_000);
                    c.step(t3 < 0 ? "恢复后未自动复电" : "传感器恢复，" + k1 + " 自动复电");
                    p.clear();
                    return new Outcome((t1 < 0 ? "未断电" : "断电 " + dt + " ms") + "；004 记录" + (rec ? "有" : "无") + "；"
                            + (t3 < 0 ? "未自动复电" : "自动复电"), dt, t1 > 0 && dt <= LOCAL_LIMIT_MS && rec && t3 > 0);
                });
    }

    /** E9 馈电异常判定。 */
    private static Item e9(Setup setup) {
        final int face = setup.face();
        final String corner = setup.corner();
        final String k1 = setup.k1();
        final long poll = setup.poll();
        final double cut = setup.cut();
        return new Item("E9", "馈电异常判定", "馈电监测",
                "《煤矿安全规程》(2025)第528条：系统必须具有断电、馈电状态监测和报警功能；AQ 6201—2019 第3.22条（馈电异常定义）",
                "下发断电后馈电仍为有电 → 中心站产生“馈电异常(003)”记录（不一致持续 " + 3 + "s 判定）",
                c -> {
                    StationProbe p = c.probe(face);
                    require(c.baseline(face, 15_000), "无法建立基线");
                    ApiClient center = requireCenter(c);
                    p.call(Packet.of("FEED_STUCK").put("relay", k1).put("on", "true")).orThrow();
                    c.step("模拟馈电传感器卡滞（断电后仍显示有电）");
                    long t0 = p.inject(corner, cut + 0.1);
                    require(p.awaitRelay(k1, false, t0, 10_000) > 0, "注入超限后未断电");
                    c.step("注入超限，" + k1 + " 断电，馈电仍为有电");
                    boolean rec = awaitAlarm(c, center, face, k1, "003", t0, 3000 + 3 * poll + 3000);
                    long dt = System.currentTimeMillis() - t0;
                    c.step(rec ? "中心站记录 003 馈电异常（距断电 " + dt + "ms）" : "中心站未记录馈电异常");
                    p.clear();
                    p.awaitRelay(k1, true, System.currentTimeMillis(), 5000);
                    return new Outcome(rec ? "已识别，" + dt + " ms" : "未识别", rec ? dt : Double.NaN, rec);
                });
    }

    /** E10 断线续传完整性。 */
    private static Item e10(Setup setup) {
        final int face = setup.face();
        final long poll = setup.poll();
        return new Item("E10", "断线续传完整性", "断线续传",
                "《煤矿安全规程》(2025)第525条：数据必须实时上传；AQ 6201—2019 第5.7.7条：系统故障时丢失信息的时间长度 ≤60s；朱晓洁《煤矿安全》2023(12)（分站断线续传）",
                "链路中断 30s 后恢复，中心站该时段采样序号连续、无缺失、无重复",
                c -> {
                    ApiClient center = requireCenter(c);
                    StationProbe p = c.probe(face);
                    p.clear();
                    long from = c.stationStatus(center, face).get("lastSeq").asLong();
                    long dupBefore = center.call(Packet.of("HISTORY_SEQ").put("region", face).put("from", 0)).orThrow()
                            .num("duplicates", 0);
                    c.link("DOWN", face, Map.of("on", true));
                    c.step("断开区域" + face + "链路 30s（起始序号 " + from + "）");
                    TestContext.sleep(30_000);
                    c.link("DOWN", face, Map.of("on", false));
                    c.step("恢复链路");
                    long up = c.awaitOnline(center, face, true, 20_000);
                    require(up > 0, "链路恢复后 20s 内中心站仍未恢复通信");
                    TestContext.sleep(3 * poll);
                    long to = c.stationStatus(center, face).get("lastSeq").asLong();
                    Packet h = center.call(Packet.of("HISTORY_SEQ").put("region", face).put("from", from).put("to", to)).orThrow();
                    long present = 0;
                    for (JsonNode ignored : h.node("seqs")) {
                        present++;
                    }
                    long expected = to - from + 1;
                    long missing = expected - present;
                    long dups = h.num("duplicates", 0) - dupBefore;
                    c.step("序号 " + from + "~" + to + "：应有 " + expected + " 条，实有 " + present + " 条，缺失 " + missing
                            + "，重复（已去重）" + dups);
                    return new Outcome("缺失 " + missing + " / " + expected + " 条", missing, missing == 0);
                });
    }

    /** E11 链路半开时分站不通告警。 */
    private static Item e11(Setup setup) {
        final int face = setup.face();
        final long poll = setup.poll();
        return new Item("E11", "链路半开时分站不通告警", "通信告警",
                "安监总厅规划〔2016〕138号表5 异常类型 006 分站不通；《煤矿安全规程》(2025)第533条（报警须及时处理并记录）",
                "链路冻结（不转发也不断开）后，中心站在 5 个巡检周期（" + 5 * poll / 1000.0 + "s）内判定分站不通"
                        + "（平台判定准则：连续 3 次轮询无应答即判定，每次轮询最长等待约 1 个巡检周期，另留余量）",
                c -> {
                    ApiClient center = requireCenter(c);
                    require(c.awaitOnline(center, face, true, 15_000) > 0, "开始前分站不在线");
                    long t0 = System.currentTimeMillis();
                    c.link("FREEZE", face, Map.of("on", true));
                    c.step("区域" + face + "链路冻结（连接仍在，但不再转发数据）");
                    try {
                        long t1 = c.awaitOnline(center, face, false, 30_000);
                        long dt = t1 < 0 ? -1 : t1 - t0;
                        c.step(t1 < 0 ? "30s 内中心站未发现分站不通" : "中心站判定分站不通，用时 " + dt + "ms");
                        boolean rec = t1 > 0 && awaitAlarm(c, center, face, "ST", "006", t0, 3000);
                        c.step(rec ? "已生成 006 分站不通记录" : "未生成 006 记录");
                        return new Outcome(t1 < 0 ? "30s 内未告警" : dt + " ms", dt, t1 > 0 && dt <= 5 * poll && rec);
                    } finally {
                        c.link("FREEZE", face, Map.of("on", false));
                        c.link("DOWN", face, Map.of("on", true));
                        c.link("DOWN", face, Map.of("on", false));
                        c.awaitOnline(center, face, true, 20_000);
                        c.step("解除冻结并重建连接");
                    }
                });
    }

    /** P1 链路拆包、逐字节传输下的解析健壮性。 */
    private static Item p1(Setup setup) {
        final int face = setup.face();
        final long poll = setup.poll();
        return new Item("P1", "链路拆包、逐字节传输下的解析健壮性", "协议健壮性",
                "平台创新测评项：各厂分站—中心站协议私有，检验中心站对 TCP 字节流的分帧处理是否正确",
                "接下来 6 帧应答在帧头内切开、2 帧逐字节到达，中心站不出现通信失败，数据连续",
                c -> {
                    ApiClient center = requireCenter(c);
                    require(c.awaitOnline(center, face, true, 15_000) > 0, "开始前分站不在线");
                    long fail0 = c.stationStatus(center, face).get("failures").asLong();
                    long seq0 = c.stationStatus(center, face).get("lastSeq").asLong();
                    c.link("MSG_FAULT", face, Map.of("type", "SPLIT", "direction", "DOWN", "offset", 7, "delayMs", 300,
                            "messages", 6));
                    c.step("对分站应答注入：接下来 6 帧在第 7 字节处切开，间隔 300ms 发送");
                    TestContext.sleep(6 * poll + 1000);
                    c.link("MSG_FAULT", face, Map.of("type", "BYTEWISE", "direction", "DOWN", "delayMs", 5, "messages", 2));
                    c.step("再注入：接下来 2 帧逐字节到达，每字节间隔 5ms");
                    TestContext.sleep(4 * poll + 3000);
                    JsonNode st = c.stationStatus(center, face);
                    long fails = st.get("failures").asLong() - fail0;
                    boolean online = st.get("online").asBoolean();
                    long seq1 = st.get("lastSeq").asLong();
                    Packet h = center.call(Packet.of("HISTORY_SEQ").put("region", face).put("from", seq0).put("to", seq1)).orThrow();
                    long present = 0;
                    for (JsonNode ignored : h.node("seqs")) {
                        present++;
                    }
                    long missing = seq1 - seq0 + 1 - present;
                    c.step("期间通信失败 " + fails + " 次，分站" + (online ? "在线" : "离线") + "，序号 " + seq0 + "~" + seq1
                            + " 缺失 " + missing + " 条");
                    c.linkClear(face);
                    return new Outcome("通信失败 " + fails + " 次，缺失 " + missing + " 条", fails, fails == 0 && missing == 0 && online);
                });
    }

    /** E15 误码帧检出与链路自恢复。 */
    private static Item e15(Setup setup) {
        final int face = setup.face();
        final long poll = setup.poll();
        return new Item("E15", "误码帧检出与链路自恢复", "协议健壮性",
                "AQ 6201—2019 第5.7.9条：误码率 ≤10⁻⁹（误码极少但不能为零，出现时必须能检出且不影响系统运行）；"
                        + "第5.7.7条：系统故障时丢失信息的时间长度 ≤60s；《煤矿安全规程》(2025)第525条：数据必须实时上传",
                "分站应答中注入 4 帧误码（3 帧落在载荷、1 帧落在长度字段）：中心站全部检出并丢弃"
                        + "（坏帧数＋轮询超时数增加 ≥4；长度被改大时表现为等不到完整帧而超时），"
                        + "链路不重建、分站保持在线，期间采样序号无缺失（平台判定准则：单个误码只应损失一帧，不应引起重连和重新对时）",
                c -> {
                    ApiClient center = requireCenter(c);
                    require(c.awaitOnline(center, face, true, 15_000) > 0, "开始前分站不在线");
                    JsonNode st0 = c.stationStatus(center, face);
                    long bad0 = st0.path("badFrames").asLong();
                    long conn0 = st0.path("connects").asLong();
                    long seq0 = st0.get("lastSeq").asLong();
                    long fail0 = st0.get("failures").asLong();
                    c.link("MSG_FAULT", face, Map.of("type", "CORRUPT", "direction", "DOWN", "offset", 20, "messages", 3));
                    c.step("对分站应答注入误码：接下来 3 帧各在第 20 字节（采样载荷内）翻转 1 位");
                    TestContext.sleep(3 * poll + 1500);
                    c.link("MSG_FAULT", face, Map.of("type", "CORRUPT", "direction", "DOWN", "offset", 3, "messages", 1));
                    c.step("再注入：下 1 帧在第 3 字节（长度字段低字节）翻转 1 位");
                    TestContext.sleep(4 * poll + 3000);
                    JsonNode st = c.stationStatus(center, face);
                    long bad = st.path("badFrames").asLong() - bad0;
                    long timeouts = st.get("failures").asLong() - fail0;
                    long reconnects = st.path("connects").asLong() - conn0;
                    boolean online = st.get("online").asBoolean();
                    long seq1 = st.get("lastSeq").asLong();
                    Packet h = center.call(Packet.of("HISTORY_SEQ").put("region", face).put("from", seq0).put("to", seq1)).orThrow();
                    long present = 0;
                    for (JsonNode ignored : h.node("seqs")) {
                        present++;
                    }
                    long missing = seq1 - seq0 + 1 - present;
                    c.step("检出坏帧 " + bad + " 帧、轮询超时 " + timeouts + " 次，链路重建 " + reconnects + " 次，分站" + (online ? "在线" : "离线") + "，序号 "
                            + seq0 + "~" + seq1 + " 缺失 " + missing + " 条");
                    c.linkClear(face);
                    return new Outcome("检出 " + (bad + timeouts) + " 帧，重建 " + reconnects + " 次，缺失 " + missing + " 条", reconnects,
                            bad + timeouts >= 4 && reconnects == 0 && online && missing == 0);
                });
    }

    /** E12 联网上传文件合规。 */
    private static Item e12(Setup setup) {
        final MineConfig mine = setup.mine();
        return new Item("E12", "联网上传文件合规", "联网上传",
                "安监总厅规划〔2016〕138号附件《数据采集标准—安全监测监控系统（试行）》4.2～4.4节",
                "文件命名、GBK 编码、“;”分隔、“～”记录结束、“||”文件结束、各类记录字段数、测点编码结构、状态位合法；"
                        + "实时数据文件生成间隔 ≤30s（4.2.4）且 ≤10s（4.4）",
                c -> {
                    ApiClient center = requireCenter(c);
                    String dir = center.call(Packet.of("UPLOAD_DIR")).orThrow().str("dir");
                    UploadValidator.Result r = UploadValidator.validate(Path.of(dir), mine);
                    r.notes().forEach(c::step);
                    return new Outcome(r.files() + " 个文件，" + r.violations() + " 处不合规", r.violations(), r.violations() == 0
                            && r.sssjFiles() >= 3);
                });
    }

    /** E14 分站时钟同步。 */
    private static Item e14(Setup setup) {
        return new Item("E14", "分站时钟同步", "时钟同步",
                "安监总厅规划〔2016〕138号：报警异常记录的起止时刻、实时数据时间须准确，事故分析依赖各分站时间一致；"
                        + "MT/T 1201.1—2023 第6.6条：各接入系统的系统时间与北京时间一致（未规定误差值）；"
                        + "AQ 6201 报批稿第5.7.17条曾规定系统时钟误差 ≤1s，正式本 AQ 6201—2019 未保留该条",
                "中心站对每个分站完成对时（查询—校正—复测），校正后的时钟残差 ≤1000ms（平台判定准则，取报批稿第5.7.17条的数值）",
                c -> {
                    ApiClient center = requireCenter(c);
                    long deadline = System.currentTimeMillis() + 15_000;
                    JsonNode st = null;
                    while (System.currentTimeMillis() < deadline) {
                        st = center.call(Packet.of("STATUS")).orThrow().node("stations");
                        boolean all = true;
                        for (JsonNode x : st) {
                            all &= x.path("clockSyncedAt").asLong() > 0;
                        }
                        if (all) {
                            break;
                        }
                        TestContext.sleep(500);
                    }
                    long worst = 0;
                    boolean allSynced = true;
                    for (JsonNode x : st) {
                        boolean synced = x.path("clockSyncedAt").asLong() > 0;
                        allSynced &= synced;
                        long off = x.path("clockOffsetMs").asLong();
                        long res = x.path("clockResidualMs").asLong();
                        worst = Math.max(worst, Math.abs(res));
                        c.step("区域" + x.path("region").asInt() + "：" + (synced ? "对时前偏差 " + off + "ms，校正后残差 " + res
                                + "ms，往返 " + x.path("clockRttMs").asLong() + "ms" : "尚未完成对时"));
                    }
                    return new Outcome(allSynced ? "最大残差 " + worst + " ms" : "存在未对时的分站", worst,
                            allSynced && worst <= 1000);
                });
    }

    /** E13 双机热备切换与状态连续。 */
    private static Item e13(Setup setup) {
        final int face = setup.face();
        final long poll = setup.poll();
        final RemoteRule remote = setup.remote();
        final MineConfig mine = setup.mine();
        return new Item("E13", "双机热备切换与状态连续", "主备切换",
                "《煤矿安全规程》(2025)第527条：工作主机发生故障时，备份主机应当在 60s 内自动投入工作；AQ 6201—2019 第5.7.12条：双机切换时间 ≤60s；"
                        + "第533条：报警处理过程和结果记录备案（切换后不得丢失）；AQ 6201—2019 第5.5.9条：系统主机应双机热备份",
                "模拟主机A故障后，主机B接管并恢复各分站数据采集 ≤" + FAILOVER_LIMIT_MS / 1000 + "s；"
                        + "切换前录入的处置记录在主机B上仍存在；主机A最后收到的序号之后数据无缺失；"
                        + "启用历史库时，切换前 1 分钟的历史原始值在主机B上可查且与主机A一致",
                c -> {
                    ApiClient a = c.centerA();
                    ApiClient b = c.centerB();
                    Packet sa = a.tryCall(Packet.of("STATUS"));
                    Packet sb = b.tryCall(Packet.of("STATUS"));
                    require(sa != null && sa.node("active").asBoolean(), "主机A不是工作主机，无法测试");
                    require(sb != null && !sb.node("active").asBoolean(), "主机B不在备用状态，无法测试");
                    // 切换前：制造一条报警并在主机A上录入处置
                    RegionConfig rr = mine.region(remote.relayRegion());
                    String pid = rr.points().stream().filter(x -> x.thresholds() != null).findFirst().orElseThrow().id();
                    StationProbe pr = c.probe(rr.id());
                    long tAlarm = pr.inject(pid, rr.point(pid).thresholds().alarm() + 0.2);
                    c.step("区域" + rr.id() + " " + pid + " 注入超限，产生报警记录");
                    long alarmId = -1;
                    long deadlineA = System.currentTimeMillis() + 3 * poll + 5000;
                    while (alarmId < 0 && System.currentTimeMillis() < deadlineA) {
                        for (JsonNode x : c.alarms(a, tAlarm)) {
                            if (x.get("region").asInt() == rr.id() && pid.equals(x.get("target").asText())
                                    && "001".equals(x.get("code").asText())) {
                                alarmId = x.get("id").asLong();
                            }
                        }
                        TestContext.sleep(200);
                    }
                    pr.clear();
                    require(alarmId > 0, "主机A未产生报警记录，无法测试处置记录连续性");
                    a.call(Packet.of("HANDLE").put("id", alarmId).put("cause", "传感器调校通气（标校）")
                            .put("measure", "E13 切换前录入的处置记录").put("handler", "测评平台").put("token", login(a))).orThrow();
                    c.step("在主机A上录入报警 #" + alarmId + " 的处置信息");
                    TestContext.sleep(5000);
                    long aLast = c.stationStatus(a, face).get("lastSeq").asLong();
                    c.step("切换前主机A已收区域" + face + "序号 " + aLast + "（等待 5s，覆盖备机 2s 复制周期）");
                    // 切换前 1 分钟（截至 5s 前）的历史原始值：在主机A上取条数与摘要
                    long hTo = System.currentTimeMillis() - 5000;
                    long hFrom = hTo - 60_000;
                    Packet ha = a.tryCall(Packet.of("HIST_DIGEST").put("from", hFrom).put("to", hTo).put("slot", 60_000));
                    JsonNode hda = ha != null && ha.isOk() && ha.node("items").size() == 1 ? ha.node("items").get(0) : null;
                    if (hda != null) {
                        c.step("主机A历史库：切换前 1 分钟原始值 " + hda.get("n").asInt() + " 条，摘要 "
                                + hda.get("sha256").asText().substring(0, 12) + "…");
                    }
                    long t0 = System.currentTimeMillis();
                    a.tryCall(Packet.of("CRASH"));
                    c.step("模拟主机A故障（进程立即终止）");
                    long active = -1;
                    long data = -1;
                    long deadline = t0 + FAILOVER_LIMIT_MS + 45_000;
                    while (System.currentTimeMillis() < deadline) {
                        Packet st = b.tryCall(Packet.of("STATUS"));
                        if (st != null && st.node("active").asBoolean()) {
                            if (active < 0) {
                                active = System.currentTimeMillis();
                                c.step("主机B进入工作状态，用时 " + (active - t0) + "ms");
                            }
                            boolean all = true;
                            for (JsonNode s : st.node("stations")) {
                                all &= s.get("online").asBoolean() && s.get("lastReplyAt").asLong() > t0;
                            }
                            if (all) {
                                data = System.currentTimeMillis();
                                break;
                            }
                        }
                        TestContext.sleep(200);
                    }
                    if (data < 0) {
                        c.step("超时：主机B未在 " + (FAILOVER_LIMIT_MS + 45_000) / 1000 + "s 内恢复全部分站采集");
                        return new Outcome("未完成切换", Double.NaN, false);
                    }
                    long dt = data - t0;
                    c.step("主机B恢复全部分站数据采集，切换用时 " + dt + "ms");
                    boolean kept = false;
                    for (JsonNode x : c.alarms(b, 0)) {
                        if (x.get("id").asLong() == alarmId && x.path("handledAt").asLong() > 0) {
                            kept = true;
                        }
                    }
                    c.step(kept ? "主机B上报警 #" + alarmId + " 的处置记录仍存在" : "主机B上找不到报警 #" + alarmId + " 的处置记录");
                    TestContext.sleep(3 * poll);
                    long bLast = c.stationStatus(b, face).get("lastSeq").asLong();
                    Packet h = b.call(Packet.of("HISTORY_SEQ").put("region", face).put("from", aLast + 1).put("to", bLast)).orThrow();
                    long present = 0;
                    for (JsonNode ignored : h.node("seqs")) {
                        present++;
                    }
                    long missing = Math.max(0, bLast - aLast) - present;
                    c.step("主机B上序号 " + (aLast + 1) + "~" + bLast + "：应有 " + Math.max(0, bLast - aLast) + " 条，缺失 " + missing + " 条");
                    String histNote = "";
                    boolean histOk = true;
                    if (hda != null) {
                        Packet hb = b.tryCall(Packet.of("HIST_DIGEST").put("from", hFrom).put("to", hTo).put("slot", 60_000));
                        JsonNode hdb = hb != null && hb.isOk() && hb.node("items").size() == 1 ? hb.node("items").get(0) : null;
                        int na = hda.get("n").asInt();
                        int nb = hdb == null ? 0 : hdb.get("n").asInt();
                        boolean same = hdb != null && hda.get("sha256").asText().equals(hdb.get("sha256").asText());
                        histOk = same;
                        int lost = Math.max(0, na - nb);
                        c.step("主机B历史库：同一时段原始值 " + nb + " 条（主机A " + na + " 条）" + (same ? "，摘要一致"
                                : "，缺失 " + lost + " 条" + (nb > 0 && lost == 0 ? "，内容不一致" : "")));
                        histNote = same ? "；切换前历史完整" : "；切换前历史缺失 " + lost + " 条";
                    } else {
                        c.step("主机A未启用历史库，不检查历史数据");
                    }
                    return new Outcome(dt + " ms；处置记录" + (kept ? "保留" : "丢失") + "；缺失 " + missing + " 条" + histNote, dt,
                            dt <= FAILOVER_LIMIT_MS && kept && missing == 0 && histOk);
                });
    }


    private static Outcome maxPollCycle(TestContext c, int rounds, int face, String faceCh4) throws Exception {
        ApiClient center = requireCenter(c);
        StationProbe p = c.probe(face);
        require(c.baseline(face, 15_000), "无法建立基线");
        long worst = 0;
        double[] values = {0.31, 0.42, 0.53, 0.37, 0.48, 0.34};
        for (int i = 0; i < rounds; i++) {
            double v = values[i % values.length];
            TestContext.sleep(700 + 300L * i);
            long t0 = p.inject(faceCh4, v);
            long seen = -1;
            while (System.currentTimeMillis() - t0 < POLL_LIMIT_MS + 10_000) {
                if (Math.abs(c.centerValue(center, face, faceCh4) - v) < 0.005) {
                    seen = System.currentTimeMillis();
                    break;
                }
                TestContext.sleep(50);
            }
            long dt = seen < 0 ? POLL_LIMIT_MS + 10_000 : seen - t0;
            worst = Math.max(worst, dt);
            c.step("第" + (i + 1) + "次：" + faceCh4 + " → " + v + "%，中心站显示用时 " + (seen < 0 ? "超时" : dt + "ms"));
        }
        p.clear();
        return new Outcome("最大 " + worst + " ms", worst, worst <= POLL_LIMIT_MS);
    }

    private static void restore(TestContext c, StationProbe p, String corner, String k1) throws Exception {
        long t = p.inject(corner, TestContext.SAFE_CH4);
        long r = p.awaitRelay(k1, true, t, 10_000);
        c.step(r < 0 ? "恢复安全浓度后 " + k1 + " 未复电" : "恢复安全浓度，" + k1 + " 复电");
        p.clear();
    }

    private static boolean awaitAlarm(TestContext c, ApiClient center, int region, String target, String code, long since,
                                      long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            for (JsonNode a : c.alarms(center, since)) {
                if (a.get("region").asInt() == region && target.equals(a.get("target").asText())
                        && code.equals(a.get("code").asText()) && a.get("start").asLong() >= since - 1000) {
                    return true;
                }
            }
            TestContext.sleep(200);
        }
        return false;
    }

    private static ApiClient requireCenter(TestContext c) {
        ApiClient a = c.activeCenter();
        require(a != null, "没有处于工作状态的中心站主机");
        return a;
    }

    static void require(boolean cond, String why) {
        if (!cond) {
            throw new IllegalStateException(why);
        }
    }

    /** 按类别列出测评项编号，便于界面分组。 */
    /**
     * 中心站启用了用户管理（AQ 6201 第5.6.1条）时，以测评账号登录并返回会话令牌；未启用时返回空串。
     * 账号取环境变量 KJ_USER、KJ_PASSWORD，缺省为本地生成的演示值班员账号。
     */
    static String login(ApiClient c) throws IOException {
        Packet w = c.call(Packet.of("WHOAMI"));
        if (!w.isOk() || !w.flag("auth")) {
            return "";
        }
        String u = System.getenv().getOrDefault("KJ_USER", "zhiban");
        String p = System.getenv("KJ_PASSWORD");
        if (p == null) {
            p = DemoAccounts.password(u);
        }
        if (p.isBlank()) {
            throw new IOException("请设置 KJ_USER、KJ_PASSWORD 或先启动本地演示系统");
        }
        return c.call(Packet.of("LOGIN").put("username", u).put("password", p)).orThrow().str("token", "");
    }

    public static Map<String, List<String>> categories(MineConfig mine) {
        Map<String, List<String>> m = new LinkedHashMap<>();
        for (Item i : all(mine)) {
            m.computeIfAbsent(i.category(), k -> new ArrayList<>()).add(i.id());
        }
        return m;
    }
}
