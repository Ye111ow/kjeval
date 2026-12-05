package cn.edu.cumt.kjeval.kj.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 《煤矿安全规程》（2025 年版，应急管理部令第 17 号，2026-02-01 施行）第五百三十六条表 19 中
 * 与本平台演示区域有关的甲烷传感器设置地点及报警、断电、复电浓度（%CH4）。数值已对照公报原图核对。
 * 一氧化碳报警浓度取自第五百四十一条（≥0.0024%，即 24ppm）。
 */
public final class Table19 {
    private static final String SRC = "《煤矿安全规程》(2025)第536条表19";
    private static final Map<String, Thresholds> ROWS = new LinkedHashMap<>();

    static {
        ROWS.put("采煤工作面回风隅角", new Thresholds(1.0, 1.5, 1.0, SRC + "·采煤工作面回风隅角"));
        ROWS.put("采煤工作面", new Thresholds(1.0, 1.5, 1.0, SRC + "·低瓦斯和高瓦斯矿井的采煤工作面"));
        ROWS.put("采煤工作面回风巷", new Thresholds(1.0, 1.0, 1.0, SRC + "·采煤工作面回风巷"));
        ROWS.put("采煤机", new Thresholds(1.0, 1.5, 1.0, SRC + "·采煤机"));
        ROWS.put("掘进工作面", new Thresholds(1.0, 1.5, 1.0, SRC + "·煤巷、半煤岩巷和有瓦斯涌出岩巷的掘进工作面"));
        ROWS.put("掘进工作面回风流", new Thresholds(1.0, 1.0, 1.0, SRC + "·掘进工作面回风流中"));
        ROWS.put("采区回风巷", new Thresholds(1.0, 1.0, 1.0, SRC + "·采（盘）区回风巷"));
        ROWS.put("总回风巷", new Thresholds(0.75, null, null, SRC + "·总回风巷（只报警）"));
        ROWS.put("回风巷一氧化碳", new Thresholds(24, null, null, "《煤矿安全规程》(2025)第541条：一氧化碳报警浓度≥0.0024%"));
    }

    private Table19() {
    }

    public static Thresholds of(String location) {
        Thresholds t = ROWS.get(location);
        if (t == null) {
            throw new IllegalArgumentException("表19中没有设置地点：" + location);
        }
        return t;
    }

    public static Map<String, Thresholds> rows() {
        return Map.copyOf(ROWS);
    }
}
