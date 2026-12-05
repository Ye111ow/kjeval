package cn.edu.cumt.kjeval.eval.twin;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 演示矿井的简化通风网络（参数为假设值，仅用于展示孪生推演方法，不代表任何真实矿井）：
 * <pre>
 * 1 进风井口 →b0 进风井→ 2 井底车场 →b1 运输大巷→ 3 采区进风
 * 3 →b2 12301进风巷→ 4 工作面下隅角 →b3 12301工作面→ 5 回风隅角 →b4 12301回风巷→ 6 采区回风
 * 3 →b5 12302掘进及联络巷（与工作面并联）→ 6
 * 6 →b6 采区回风巷→ 7 回风井底 →b7 回风井＋主通风机→ 1
 * </pre>
 * 回路：L1 = b2+b3+b4−b5（并联风路），L2 = b0+b1+b5+b6+b7（含主通风机）。
 * 标定：以 12301 回风巷实测风速 × 假设断面 12m² 得到实测风量，按比例缩放全网风量
 * （阻力定律下风量与压力的平方根成正比，相当于等比调整主通风机压力）。
 */
public final class DemoVentilation {
    public static final double RETURN_AREA_M2 = 12.0;
    private static final double[] R = {0.010, 0.030, 0.080, 0.120, 0.080, 0.600, 0.040, 0.012};

    /** 一次推演的输入。 */
    public record Scenario(double faceResistanceFactor, boolean headingFanOff) {
        public static Scenario base() {
            return new Scenario(1.0, false);
        }
    }

    /** 一次推演的输出：各风路风量（m³/min）与解算信息。 */
    public record Output(Map<String, Double> flowsM3PerMin, Map<String, String> names, VentNetwork.Result result,
                         double scale) {
    }

    private DemoVentilation() {
    }

    public static VentNetwork build(Scenario s) {
        VentNetwork n = new VentNetwork();
        n.add(new VentNetwork.Branch("b0", "进风井", 1, 2, R[0], 0, 0, 40));
        n.add(new VentNetwork.Branch("b1", "运输大巷", 2, 3, R[1], 0, 0, 40));
        n.add(new VentNetwork.Branch("b2", "12301进风巷", 3, 4, R[2], 0, 0, 30));
        n.add(new VentNetwork.Branch("b3", "12301工作面", 4, 5, R[3] * s.faceResistanceFactor(), 0, 0, 30));
        n.add(new VentNetwork.Branch("b4", "12301回风巷", 5, 6, R[4], 0, 0, 30));
        n.add(new VentNetwork.Branch("b5", "12302掘进及联络巷", 3, 6, s.headingFanOff() ? R[5] * 25 : R[5], 0, 0, 10));
        n.add(new VentNetwork.Branch("b6", "采区回风巷", 6, 7, R[6], 0, 0, 40));
        n.add(new VentNetwork.Branch("b7", "回风井及主通风机", 7, 1, R[7], 2400, 0.6, 40));
        n.loop(new int[]{2, 3, 4, 5}, new int[]{1, 1, 1, -1});
        n.loop(new int[]{0, 1, 5, 6, 7}, new int[]{1, 1, 1, 1, 1});
        return n;
    }

    /**
     * @param measuredReturnSpeed 12301 回风巷实测风速（m/s），NaN 表示不标定
     */
    public static Output solve(Scenario s, double measuredReturnSpeed) {
        VentNetwork base = build(Scenario.base());
        base.solve(200, 1e-6);
        double scale = 1;
        if (!Double.isNaN(measuredReturnSpeed) && measuredReturnSpeed > 0) {
            scale = measuredReturnSpeed * RETURN_AREA_M2 / base.branch("b4").q;
        }
        VentNetwork n = build(s);
        VentNetwork.Result r = n.solve(200, 1e-6);
        Map<String, Double> flows = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        for (VentNetwork.Branch b : n.branches()) {
            flows.put(b.id, b.q * scale * 60);
            names.put(b.id, b.name);
        }
        return new Output(flows, names, r, scale);
    }
}
