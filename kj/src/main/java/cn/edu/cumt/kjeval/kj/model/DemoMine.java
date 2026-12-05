package cn.edu.cumt.kjeval.kj.model;

import cn.edu.cumt.kjeval.common.Json;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 演示矿井配置（虚拟矿井）。区域 18 的测点与公开数据集论文图 1 中的原始位置一一对应；
 * 区域 19、20 复用数据集其他通道作为数据驱动，位置为演示映射（见数据片段 README）。
 * <ul>
 *   <li>区域 18：12301 综采工作面（回风隅角、工作面、回风巷甲烷，回风巷风速、温度、一氧化碳，采煤机开停）；</li>
 *   <li>区域 19：12302 掘进工作面（掘进工作面甲烷、回风流甲烷，局部通风机开停，风电闭锁）；</li>
 *   <li>区域 20：一采区回风巷及采区变电所（采区回风巷甲烷；接受 12301 回风巷的异地断电）。</li>
 * </ul>
 * 运行 main 可把配置导出为 config/mine-dev.json 与 config/mine-lab.json。
 */
public final class DemoMine {
    private DemoMine() {
    }

    public static MineConfig create(String mode) {
        RegionConfig r18 = new RegionConfig(18, "12301综采工作面", "01", List.of(
                new PointConfig("T0", "12301回风隅角甲烷", SensorKind.METHANE, "采煤工作面回风隅角",
                        Table19.of("采煤工作面回风隅角"), "dataset:MM263", List.of("K1"), true),
                new PointConfig("T1", "12301工作面甲烷", SensorKind.METHANE, "采煤工作面",
                        Table19.of("采煤工作面"), "dataset:MM262", List.of("K1"), true),
                new PointConfig("T2", "12301回风巷甲烷", SensorKind.METHANE, "采煤工作面回风巷",
                        Table19.of("采煤工作面回风巷"), "dataset:MM256", List.of("K1"), true),
                new PointConfig("FS1", "12301回风巷风速", SensorKind.WIND, "采煤工作面回风巷", null,
                        "dataset:AN422", List.of(), false),
                new PointConfig("WD1", "12301回风巷温度", SensorKind.TEMP, "采煤工作面回风巷", null,
                        "dataset:TP1711", List.of(), false),
                new PointConfig("CO1", "12301回风巷一氧化碳", SensorKind.CO, "采煤工作面回风巷",
                        Table19.of("回风巷一氧化碳"), "sim:CO1", List.of(), false),
                new PointConfig("KT1", "12301采煤机开停", SensorKind.EQUIPMENT, "采煤机", null,
                        "dataset:AMP1_IR>50", List.of(), false),
                new PointConfig("CJ1", "12301采煤机牵引速度", SensorKind.FREQ, "采煤机", null,
                        "dataset:V", List.of(), false),
                new PointConfig("CJ2", "12301采煤机牵引方向", SensorKind.SHEARER_DIR, "采煤机", null,
                        "dataset:F_SIDE>0.75", List.of(), false)),
                List.of(new RelayConfig("K1", "12301工作面断电器", "工作面及其回风巷内全部非本质安全型电气设备电源", false)),
                null);
        RegionConfig r19 = new RegionConfig(19, "12302掘进工作面", "02", List.of(
                new PointConfig("T3", "12302掘进工作面甲烷", SensorKind.METHANE, "掘进工作面",
                        Table19.of("掘进工作面"), "dataset:MM264", List.of("K2"), true),
                new PointConfig("T4", "12302掘进回风流甲烷", SensorKind.METHANE, "掘进工作面回风流",
                        Table19.of("掘进工作面回风流"), "dataset:MM261", List.of("K2"), true),
                new PointConfig("JF1", "12302局部通风机开停", SensorKind.FAN, "掘进工作面", null,
                        "sim:JF1", List.of(), false)),
                List.of(new RelayConfig("K2", "12302掘进断电器", "掘进巷道内全部非本质安全型电气设备电源", false),
                        new RelayConfig("K3", "12302局部通风机控制", "局部通风机", true)),
                new WindLock("JF1", "T3", List.of("K2"), "K3"));
        RegionConfig r20 = new RegionConfig(20, "一采区回风巷及变电所", "03", List.of(
                new PointConfig("T5", "一采区回风巷甲烷", SensorKind.METHANE, "采区回风巷",
                        Table19.of("采区回风巷"), "dataset:MM261", List.of("K4"), true),
                new PointConfig("FS2", "一采区回风巷风速", SensorKind.WIND, "采区回风巷", null,
                        "dataset:AN311", List.of(), false)),
                List.of(new RelayConfig("K4", "一采区变电所馈出开关", "采（盘）区回风巷内全部非本质安全型电气设备电源", false)),
                null);
        List<RemoteRule> remote = List.of(new RemoteRule("R1", 18, "T2", 20, "K4",
                "异地控制（AQ 6201—2019 第3.47条）：12301回风巷甲烷超限时，由中心站转发命令切断一采区变电所馈出电源"));
        return new MineConfig("320311B0010000000001", "演示矿井（虚拟）", "KJEval-SIM", mode, 2000, 1.0,
                List.of(r18, r19, r20), remote, Defects.none(), "runtime/upload");
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args.length > 0 ? args[0] : "config");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("mine-dev.json"), Json.pretty(create("dev")));
        Files.writeString(dir.resolve("mine-lab.json"), Json.pretty(create("lab")));
        System.out.println("已导出 " + dir.resolve("mine-dev.json") + " 和 mine-lab.json");
    }
}
