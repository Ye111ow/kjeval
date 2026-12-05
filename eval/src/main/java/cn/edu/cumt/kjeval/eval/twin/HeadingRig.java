package cn.edu.cumt.kjeval.eval.twin;

import java.util.ArrayList;
import java.util.List;

/**
 * 掘进工作面设备工况模型：悬臂式掘进机（EBZ160）与压入式对旋局部通风机（FBD No6.3/2×15）。
 * <p>
 * 被测系统没有采集设备内部量（电机电流、绕组温度、振动、喷雾压力），这里按公开产品参数与物理关系计算，结果标为“工况仿真”：
 * <ul>
 *   <li>截割循环：钻进（伸缩 0→0.55 m）、自下而上 S 形横扫、调位；截割负载随截割阶段变化，并决定截割臂摆角与俯仰角；</li>
 *   <li>电机电流 I = P / (√3·U·cosφ·η)，U＝1140 V；</li>
 *   <li>绕组温度为一阶热模型 dT/dt = (T_amb + ΔT_N·(I/I_N)² − T) / τ，额定温升取 80 K（F 级绝缘按 B 级温升考核的常见做法）；</li>
 *   <li>机壳表面温度取环境与绕组温度之间的比例值；振动速度有效值随负载增大；</li>
 *   <li>局扇风量为风机特性（237～410 m³/min 对应 4775～400 Pa，按直线近似）与风筒阻力 p = R·Q² 的交点；</li>
 *   <li>掘进机受断电器 K2 控制，K2 断电或局扇停止时全部电机停转、温度按热时间常数下降、喷雾压力归零。</li>
 * </ul>
 * 判定门限及依据见 {@link Limit}：绕组温度按 IEC 60034-1（F 级 155 ℃），机壳表面温度按 IEC 60079-0（Ⅰ类 150 ℃），
 * 振动按 ISO 20816-3（第 2 组，15～300 kW），喷雾压力按《煤矿安全规程》第 142 条，机载甲烷断电仪按 AQ 1029—2019 表 1，
 * 掘进巷道风速按规程第 157 条表 6。液压油温门限无对应标准条款，标为平台设定。
 */
public final class HeadingRig {
    // 掘进机（三一重装 EBZ160 公开参数）
    public static final double CUT_KW = 160;
    public static final double PUMP_KW = 90;
    public static final double VOLT = 1140;
    public static final double CUT_RPM = 46;
    public static final double TELESCOPE_M = 0.55;
    // 局部通风机（FBD No6.3/2×15 公开参数）
    public static final double FAN_KW = 15;
    public static final double FAN_RATED_A = 9.6;
    public static final double FAN_Q_MIN = 237;
    public static final double FAN_P_AT_QMIN = 4775;
    public static final double FAN_Q_MAX = 410;
    public static final double FAN_P_AT_QMAX = 400;
    /** 风筒阻力系数 Pa/(m³/min)²：使 120 m 风筒工况点落在约 330 m³/min（平台设定）。 */
    public static final double DUCT_R = 0.02225;
    /** 掘进巷道净断面（m²），与巷道模型 4.5 m × 3.2 m 一致。 */
    public static final double AREA = 4.5 * 3.2;

    private static final double COS_PHI = 0.86;
    private static final double ETA = 0.94;
    private static final double RISE_K = 80;
    private static final double TAU_WIND = 1200;
    private static final double TAU_OIL = 1800;
    private static final double CYCLE = 180;

    /** 一项读数的判定门限。lowIsBad 为真时低于门限为异常（如喷雾压力、风速）。 */
    public record Limit(double warn, double alarm, boolean lowIsBad, String basis) {
        /** 0 正常、1 预警、2 超限。 */
        public int zone(double v) {
            if (Double.isNaN(v)) {
                return 0;
            }
            if (lowIsBad) {
                return v < alarm ? 2 : v < warn ? 1 : 0;
            }
            return v >= alarm ? 2 : v >= warn ? 1 : 0;
        }
    }

    /** 一项读数：名称、值、单位、门限（可为 null）、量程上限（画表盘用）。 */
    public record Reading(String name, double value, String unit, Limit limit, double max) {
        public int zone() {
            return limit == null ? 0 : limit.zone(value);
        }
    }

    public static final Limit WINDING = new Limit(120, 155, false, "IEC 60034-1：F 级绝缘极限 155 ℃；按 B 级温升 80 K＋40 ℃ 设 120 ℃ 预警");
    public static final Limit SURFACE = new Limit(120, 150, false, "IEC 60079-0：Ⅰ类设备有煤尘堆积时表面最高温度 150 ℃；预警为其 80%");
    public static final Limit VIB_MOBILE = new Limit(4.5, 7.1, false, "ISO 20816-3 第 2 组柔性支承：B/C 4.5 mm/s、C/D 7.1 mm/s");
    public static final Limit VIB_FAN = new Limit(2.8, 4.5, false, "ISO 20816-3 第 2 组刚性支承：B/C 2.8 mm/s、C/D 4.5 mm/s");
    public static final Limit SPRAY_IN = new Limit(2.2, 2.0, true, "《煤矿安全规程》第 142 条：内喷雾工作压力不得小于 2 MPa");
    public static final Limit SPRAY_OUT = new Limit(4.4, 4.0, true, "《煤矿安全规程》第 142 条：外喷雾工作压力不得小于 4 MPa");
    public static final Limit OIL = new Limit(60, 70, false, "平台设定（无对应标准条款，取液压油常用上限）");
    public static final Limit ONBOARD_CH4 = new Limit(1.0, 1.5, false, "AQ 1029—2019 表 1：掘进机机载断电仪报警 1.0%、断电 1.5%，断电范围为掘进机电源");
    public static final Limit HEADING_WIND = new Limit(0.3, 0.25, true, "《煤矿安全规程》第 157 条表 6：掘进中的煤巷最低风速 0.25 m/s");

    private double t;
    private boolean running;
    private boolean fanOn = true;
    private double load;
    private double pumpLoad;
    private double boomYaw;
    private double boomPitch;
    private double telescope;
    private double cutAngle;
    private double cutWinding;
    private double pumpWinding;
    private double oil;
    private double fan1;
    private double fan2;
    private double ambient = 26;
    private double faceCh4 = 0.3;
    private String phase = "停机";

    public HeadingRig() {
        // 按连续运行 1 h、平均负载 0.75 的稳态初始化，避免启动时显示冷机值
        cutWinding = ambient + RISE_K * 0.75 * 0.75;
        pumpWinding = ambient + RISE_K * 0.6 * 0.6;
        oil = ambient + 22;
        fan1 = ambient + RISE_K * 0.85 * 0.85;
        fan2 = fan1 - 2;
    }

    /**
     * 推进 dt 秒。
     *
     * @param powered K2 供电（掘进机电源）
     * @param fan     局部通风机运行（JF1）
     * @param ch4     迎头甲烷（T3，%）
     */
    public void step(double dt, boolean powered, boolean fan, double ch4) {
        t += dt;
        fanOn = fan;
        faceCh4 = ch4;
        running = powered && fan;
        cutAngle = (cutAngle + (running ? CUT_RPM / 60 * 2 * Math.PI * dt : 0)) % (2 * Math.PI);
        if (running) {
            double c = t % CYCLE;
            if (c < 20) {                                           // 钻进：截割头在底部伸出
                phase = "钻进";
                telescope = TELESCOPE_M * c / 20;
                boomYaw = -0.38;
                boomPitch = -0.12;
                load = 0.92;
            } else if (c < 160) {                                   // 自下而上 S 形横扫，每层 20 s
                phase = "横扫截割";
                telescope = TELESCOPE_M;
                double k = (c - 20) / 20;
                int layer = (int) k;
                double f = k - layer;
                boomYaw = (layer % 2 == 0 ? -0.38 + 0.76 * f : 0.38 - 0.76 * f);
                boomPitch = -0.12 + 0.07 * (layer + f * 0.15);
                load = 0.62 + 0.18 * Math.max(0, 1 - layer / 6.0) + 0.06 * Math.sin(t * 1.7);   // 底部煤层较硬
            } else {                                                // 调位：缩回、截割头落到底部
                phase = "调位";
                double f = (c - 160) / 20;
                telescope = TELESCOPE_M * (1 - f);
                boomYaw = 0.38 - 0.76 * f;
                boomPitch = boomPitch + (-0.12 - boomPitch) * Math.min(1, dt * 0.5);
                load = 0.3;
            }
            pumpLoad = 0.55 + (phase.equals("调位") ? 0.2 : 0.05);
        } else {
            phase = powered ? "停机（局扇停止，风电闭锁）" : "停机（K2 断电）";
            load = 0;
            pumpLoad = 0;
        }
        cutWinding += (ambient + RISE_K * load * load - cutWinding) / TAU_WIND * dt;
        pumpWinding += (ambient + RISE_K * pumpLoad * pumpLoad - pumpWinding) / TAU_WIND * dt;
        oil += (ambient + (running ? 22 + 10 * pumpLoad : 0) - oil) / TAU_OIL * dt;
        double fl = fanOn ? 0.85 : 0;
        fan1 += (ambient + RISE_K * fl * fl - fan1) / TAU_WIND * dt;
        fan2 += (ambient + RISE_K * fl * fl * 0.95 - fan2) / TAU_WIND * dt;
    }

    /** 电机线电流：I = P / (√3·U·cosφ·η)。 */
    public static double current(double kw) {
        return kw * 1000 / (Math.sqrt(3) * VOLT * COS_PHI * ETA);
    }

    /** 局扇工况点风量（m³/min）：风机特性直线与风筒阻力曲线 R·Q² 的交点。 */
    public static double fanFlow(double r) {
        double k = (FAN_P_AT_QMIN - FAN_P_AT_QMAX) / (FAN_Q_MAX - FAN_Q_MIN);
        // FAN_P_AT_QMIN − k·(Q − FAN_Q_MIN) = r·Q²
        double a = r;
        double b = k;
        double c = -(FAN_P_AT_QMIN + k * FAN_Q_MIN);
        return (-b + Math.sqrt(b * b - 4 * a * c)) / (2 * a);
    }

    public boolean running() {
        return running;
    }

    public String phase() {
        return phase;
    }

    public double boomYaw() {
        return boomYaw;
    }

    public double boomPitch() {
        return boomPitch;
    }

    public double telescope() {
        return telescope;
    }

    public double cutAngle() {
        return cutAngle;
    }

    public double load() {
        return load;
    }

    public double airflow() {
        return fanOn ? fanFlow(DUCT_R) : 0;
    }

    private static double vib(double l, double base, double k, double t, double f) {
        return l <= 0 ? 0.1 : base + k * l + 0.12 * Math.sin(t * f) + 0.05 * Math.sin(t * f * 3.1);
    }

    /** 某个部件的读数。device：RH-CUT、RH-PUMP、RH-SPRAY、RH-CH4、RH（整机）、FAN、DUCT。 */
    public List<Reading> readings(String device) {
        List<Reading> out = new ArrayList<>();
        switch (device) {
            case "RH-CUT" -> {
                double p = CUT_KW * load;
                out.add(new Reading("截割电机功率", p, "kW", null, CUT_KW * 1.2));
                out.add(new Reading("截割电机电流", current(p), "A", new Limit(current(CUT_KW), current(CUT_KW) * 1.15, false,
                        "额定电流 " + String.format("%.0f", current(CUT_KW)) + " A（160 kW、1140 V、cosφ 0.86、η 0.94）；超过额定 15% 为超限（平台设定）"),
                        current(CUT_KW) * 1.3));
                out.add(new Reading("绕组温度", cutWinding, "℃", WINDING, 180));
                out.add(new Reading("机壳表面温度", ambient + 0.5 * (cutWinding - ambient), "℃", SURFACE, 180));
                out.add(new Reading("前轴承振动速度", vib(load, 0.9, 1.7, t, 2.3), "mm/s", VIB_MOBILE, 10));
                out.add(new Reading("截割头转速", running ? CUT_RPM : 0, "r/min", null, 60));
            }
            case "RH-PUMP" -> {
                double p = PUMP_KW * pumpLoad;
                out.add(new Reading("油泵电机功率", p, "kW", null, PUMP_KW * 1.2));
                out.add(new Reading("油泵电机电流", current(p), "A", null, current(PUMP_KW) * 1.3));
                out.add(new Reading("绕组温度", pumpWinding, "℃", WINDING, 180));
                out.add(new Reading("液压油温", oil, "℃", OIL, 90));
                out.add(new Reading("泵组振动速度", vib(pumpLoad, 0.8, 1.2, t, 3.1), "mm/s", VIB_MOBILE, 10));
            }
            case "RH-SPRAY" -> {
                out.add(new Reading("内喷雾压力", running ? 2.5 + 0.1 * Math.sin(t * 0.7) : 0, "MPa", running ? SPRAY_IN : null, 4));
                out.add(new Reading("外喷雾压力", running ? 4.6 + 0.15 * Math.sin(t * 0.5) : 0, "MPa", running ? SPRAY_OUT : null, 6));
            }
            case "RH-CH4" -> out.add(new Reading("截割头附近甲烷", faceCh4, "%CH4", ONBOARD_CH4, 4));
            case "RH" -> {
                out.add(new Reading("总功率", CUT_KW * load + PUMP_KW * pumpLoad, "kW", null, 300));
                out.add(new Reading("截割负载率", load * 100, "%", null, 120));
                out.add(new Reading("截割臂摆角", Math.toDegrees(boomYaw), "°", null, 30));
                out.add(new Reading("截割臂伸缩", telescope * 1000, "mm", null, 600));
            }
            case "FAN" -> {
                double l = fanOn ? 0.85 : 0;
                out.add(new Reading("一级电机电流", fanOn ? FAN_RATED_A * l : 0, "A", new Limit(FAN_RATED_A, FAN_RATED_A * 1.15, false,
                        "额定电流 9.6 A（1140 V）；超过额定 15% 为超限（平台设定）"), 12));
                out.add(new Reading("二级电机电流", fanOn ? FAN_RATED_A * l * 0.97 : 0, "A", null, 12));
                out.add(new Reading("一级绕组温度", fan1, "℃", WINDING, 180));
                out.add(new Reading("二级绕组温度", fan2, "℃", WINDING, 180));
                out.add(new Reading("轴承振动速度", vib(l, 0.7, 0.9, t, 4.4), "mm/s", VIB_FAN, 7));
                double q = airflow();
                out.add(new Reading("风量", q, "m³/min", null, 450));
                out.add(new Reading("全压", fanOn ? DUCT_R * q * q : 0, "Pa", null, 5000));
            }
            case "DUCT" -> {
                double q = airflow();
                out.add(new Reading("风筒末端风量", q * 0.9, "m³/min", null, 450));
                out.add(new Reading("掘进巷道平均风速", q / 60 / AREA, "m/s", HEADING_WIND, 1));
            }
            default -> {
            }
        }
        return out;
    }
}
