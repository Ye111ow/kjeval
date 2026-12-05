package cn.edu.cumt.kjeval.kj;

import cn.edu.cumt.kjeval.datasource.hw.DeviceSpec;
import cn.edu.cumt.kjeval.datasource.hw.HwConfig;
import cn.edu.cumt.kjeval.kj.center.DeviceLedger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 设备台账：调校周期按规程第531条、对照超差8h内调校（第532条）、故障与检修、状态与报废（AQ 1029 8.7）、备件比例（8.6）、记录持久化。 */
class DeviceLedgerTest {
    private static DeviceSpec.Ledger l(String category, String principle, String lastCal, String state) {
        return new DeviceSpec.Ledger(category, principle, "示例", "示例", "SN", "MA", "Ex", "地点", "2026-01-01", null, lastCal, state, "张三");
    }

    private static long at(String date, int hour) {
        return LocalDate.parse(date).atStartOfDay(ZoneId.systemDefault()).plusHours(hour).toInstant().toEpochMilli();
    }

    private static HwConfig cfg() {
        return new HwConfig(List.of(), List.of(), List.of(), List.of(), List.of(), List.of(
                new HwConfig.Equipment("C1", "载体催化", 18, "T0", l("甲烷传感器", "载体催化", "2026-11-10", "在用")),
                new HwConfig.Equipment("L1", "激光", 18, "T2", l("甲烷传感器", "激光", "2026-05-10", "在用")),
                new HwConfig.Equipment("C2", "载体催化2", 19, "T3", l("甲烷传感器", "载体催化", "2026-11-20", "在用")),
                new HwConfig.Equipment("S1", "备用", 0, null, l("甲烷传感器", "载体催化", "2026-11-20", "备用")),
                new HwConfig.Equipment("ST", "分站", 20, null, l("分站", "", "2026-09-15", "在用")),
                new HwConfig.Equipment("CO", "一氧化碳", 18, "C0", l("一氧化碳传感器", "电化学", "2026-10-20", "在用"))));
    }

    private static DeviceLedger.View view(DeviceLedger g, String id, long now) {
        return g.views(now).stream().filter(v -> v.id().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void periodsAndDueDatesFollowRegulation(@TempDir Path tmp) throws Exception {
        DeviceLedger g = new DeviceLedger(cfg(), tmp.resolve("m.jsonl"));
        long now = at("2026-11-24", 12);
        DeviceLedger.View c1 = view(g, "C1", now);
        assertEquals(15, c1.periodDays());
        assertTrue(c1.periodBasis().contains("第531条"));
        assertEquals("即将到期", c1.level(), "11-10 调校，11-25 到期");
        DeviceLedger.View l1 = view(g, "L1", now);
        assertEquals(180, l1.periodDays());
        assertEquals("已超期", l1.level(), "05-10 调校，180 天后 11-06 到期");
        assertEquals("正常", view(g, "C2", now).level());
        assertEquals("停用", view(g, "S1", now).level());
        assertEquals(180, view(g, "ST", now).periodDays(), "其他设备每半年至少调校或测试1次");
        DeviceLedger.View co = view(g, "CO", now);
        assertEquals(30, co.periodDays(), "其他传感器按 AQ 1029 第8.3.1条每月至少调校1次");
        assertEquals("已超期", co.level(), "10-20 调校，30 天后 11-19 到期");
    }

    @Test
    void calibrationRecordResetsDueAndCompareTriggers8hRule(@TempDir Path tmp) throws Exception {
        DeviceLedger g = new DeviceLedger(cfg(), tmp.resolve("m.jsonl"));
        long t = at("2026-11-24", 8);
        assertThrows(IllegalArgumentException.class,
                () -> g.add("C1", DeviceLedger.Kind.CALIBRATION, t, "张三", "缺数值", true, Map.of(), null));
        g.add("C1", DeviceLedger.Kind.CALIBRATION, t, "张三", "零点与 2.0% 标准气", true,
                Map.of("zero", 0.0, "gas", 2.0, "span", 2.01), null);
        assertEquals("正常", view(g, "C1", t + 3_600_000).level());
        g.add("C1", DeviceLedger.Kind.COMPARE, t + 7_200_000, "李四", "每日对照", null,
                Map.of("portable", 0.52, "sensor", 0.30, "tolerance", 0.1), null);
        DeviceLedger.View v = view(g, "C1", t + 3 * 3_600_000);
        assertEquals("8h内须调校", v.level());
        assertTrue(v.note().contains("第532条"));
        assertEquals("已超期", view(g, "C1", t + 11 * 3_600_000).level(), "对照后 8h 未调校");
        g.add("C1", DeviceLedger.Kind.COMPARE, t + 12 * 3_600_000, "李四", "复核", null,
                Map.of("portable", 0.31, "sensor", 0.30, "tolerance", 0.1), null);
        assertEquals("已超期", view(g, "C1", t + 13 * 3_600_000).level(), "后来的对照合格不能抵消未调校");
    }

    @Test
    void faultsStateScrapAndSpares(@TempDir Path tmp) throws Exception {
        Path log = tmp.resolve("m.jsonl");
        DeviceLedger g = new DeviceLedger(cfg(), log);
        long t = at("2026-11-24", 9);
        g.add("C2", DeviceLedger.Kind.FAULT, t, "王五", "示值漂移", null, Map.of(), null);
        assertEquals(1, view(g, "C2", t).openFaults());
        g.add("C2", DeviceLedger.Kind.REPAIR, t + 1000, "王五", "更换元件", true, Map.of(), null);
        assertEquals(0, view(g, "C2", t).openFaults());
        assertThrows(IllegalArgumentException.class, () -> g.add("C2", DeviceLedger.Kind.STATE, t, "王五", "", null, Map.of(), "报废"));
        assertThrows(IllegalArgumentException.class, () -> g.add("C2", DeviceLedger.Kind.STATE, t, "王五", "x", null, Map.of(), "丢失"));
        assertThrows(IllegalArgumentException.class, () -> g.add("NOPE", DeviceLedger.Kind.INSPECTION, t, "王五", "", null, Map.of(), null));
        DeviceLedger.Spare sp = g.spares(t).stream().filter(x -> x.category().equals("甲烷传感器")).findFirst().orElseThrow();
        assertEquals(3, sp.inUse());
        assertEquals(1, sp.spare());
        assertTrue(sp.ok(), "1/3 ≥ 20%");
        g.add("S1", DeviceLedger.Kind.STATE, t + 2000, "王五", "领用到 12301 工作面", null, Map.of(), "在用");
        DeviceLedger.Spare sp2 = g.spares(t).stream().filter(x -> x.category().equals("甲烷传感器")).findFirst().orElseThrow();
        assertEquals(0, sp2.spare());
        assertTrue(!sp2.ok(), "没有备件，低于 20%");
        // 重新加载后记录仍在
        DeviceLedger g2 = new DeviceLedger(cfg(), log);
        assertEquals(2, g2.entries("C2").size(), "校验失败的记录不写入");
        assertEquals("在用", view(g2, "S1", t + 3000).state());
    }
}
