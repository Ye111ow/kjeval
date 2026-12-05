package cn.edu.cumt.kjeval.eval.twin;

import java.util.List;

/**
 * 瓦斯稳态推演（估算）：
 * 由稳态混合质量守恒，回风流甲烷浓度 C(%) ≈ 100 × q / Q，其中 q 为绝对瓦斯涌出量（m³/min），Q 为风量（m³/min）。
 * 先用实测浓度与当前风量反算 q，再按情景风量推演浓度；另用近期测点趋势的线性回归，估计到达门限的时间。
 */
public final class GasProjection {
    private GasProjection() {
    }

    public static double emission(double concPercent, double airM3PerMin) {
        return concPercent / 100.0 * airM3PerMin;
    }

    public static double concentration(double emissionM3PerMin, double airM3PerMin) {
        return airM3PerMin <= 0 ? Double.POSITIVE_INFINITY : 100.0 * emissionM3PerMin / airM3PerMin;
    }

    /**
     * 线性回归估计到达门限的秒数。points 为 [时间毫秒, 浓度]；浓度不上升或已超过门限时返回 NaN 或 0。
     */
    public static double secondsToThreshold(List<double[]> points, double threshold) {
        int n = 0;
        double sx = 0;
        double sy = 0;
        double sxx = 0;
        double sxy = 0;
        double lastT = 0;
        double lastV = Double.NaN;
        for (double[] p : points) {
            if (Double.isNaN(p[1])) {
                continue;
            }
            double x = p[0] / 1000.0;
            n++;
            sx += x;
            sy += p[1];
            sxx += x * x;
            sxy += x * p[1];
            lastT = x;
            lastV = p[1];
        }
        if (n < 10 || Double.isNaN(lastV)) {
            return Double.NaN;
        }
        if (lastV >= threshold) {
            return 0;
        }
        double slope = (n * sxy - sx * sy) / (n * sxx - sx * sx);
        if (slope <= 1e-6) {
            return Double.NaN;
        }
        double intercept = (sy - slope * sx) / n;
        double fitNow = intercept + slope * lastT;
        return Math.max(0, (threshold - fitNow) / slope);
    }
}
