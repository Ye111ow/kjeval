package cn.edu.cumt.kjeval.kj.kb;

import cn.edu.cumt.kjeval.kj.protocol.Status;

import java.util.Set;

/**
 * 一个测点的时间序列缓冲（环形，最多保留 {@link #CAPACITY} 条）与窗口特征。时间单位：毫秒；窗口参数：秒。
 * <p>可用特征（规则表达式中写作 角色.特征(参数)）：
 * <ul>
 *   <li>value 当前有效值（传感器故障或超量程时为 NaN）；raw 原始值；</li>
 *   <li>avg(w) max(w) min(w) range(w) delta(w)：窗口内有效值的均值、最大、最小、极差、首末差；</li>
 *   <li>slope(w)：窗口内最小二乘斜率，单位“每分钟”；timeTo(th, w)：按 slope(w) 外推到达 th 的秒数；</li>
 *   <li>reversals(w, eps)：窗口内幅度不小于 eps 的升降方向反转次数（“忽大忽小”）；</li>
 *   <li>flatFor、zeroFor：当前值连续不变、连续为 0 的秒数；</li>
 *   <li>spike(eps)：最近三点构成幅度不小于 eps 的单点尖峰；gap(w)：窗口内相邻采样的最大间隔（秒）；</li>
 *   <li>fault、overRange、calibrating(w)：故障、超量程、窗口内出现标校状态位；</li>
 *   <li>calibSuspect(w)：w 秒内识别出符合标校伪数据特征的过程（判据见 {@link #detectCalibration}）。</li>
 * </ul>
 * 窗口内数据不足（覆盖不到窗口的 80%）时，窗口特征为 NaN，规则不会因数据不足而误报。
 */
public final class PointSeries {
    public static final int CAPACITY = 2400;
    private final long[] t = new long[CAPACITY];
    private final double[] v = new double[CAPACITY];
    private final byte[] st = new byte[CAPACITY];
    private final double rangeHigh;
    private int head;
    private int size;
    private long flatSince;
    private long zeroSince = -1;
    private double lastRaw = Double.NaN;
    /** 标校伪数据识别：候选起点（升幅超过阈值处）在缓冲中的绝对序号；-1 表示无候选。 */
    private long candidate = -1;
    private long seq;
    private long calibDetectedAt = Long.MIN_VALUE;

    /** 标校伪数据判据参数（专利 CN107100674B 权利要求，按“采样次数”计）。 */
    static final double CAL_STEP = 0.25;
    static final int CAL_PEAK_WINDOW = 60;
    static final int CAL_MEAN_WINDOW = 120;
    static final double CAL_DROP = 0.5;
    static final int CAL_HOLD = 3;
    static final double CAL_PEAK_LOW = 1.8;
    static final double CAL_PEAK_HIGH = 2.2;

    public PointSeries(double rangeHigh) {
        this.rangeHigh = rangeHigh;
    }

    /** 追加一条采样（时间须单调不减）。 */
    public void add(long time, double raw, int status) {
        // 采样以 float 传输，0.5f−0.3f 会得到 0.19999999；按万分位取整，避免“变化超过 0.2”这类判据因舍入误差漏判
        if (!Double.isNaN(raw) && !Double.isInfinite(raw)) {
            raw = Math.round(raw * 10000) / 10000.0;
        }
        boolean valid = valid(raw, status);
        if (size > 0 && !(raw == lastRaw || (Double.isNaN(raw) && Double.isNaN(lastRaw)))) {
            flatSince = time;
        } else if (size == 0) {
            flatSince = time;
        }
        if (valid && raw == 0) {
            if (zeroSince < 0) {
                zeroSince = time;
            }
        } else {
            zeroSince = -1;
        }
        lastRaw = raw;
        int i = (head + size) % CAPACITY;
        if (size == CAPACITY) {
            head = (head + 1) % CAPACITY;
        } else {
            size++;
        }
        t[i] = time;
        v[i] = raw;
        st[i] = (byte) status;
        seq++;
        detectCalibration(time);
    }

    private boolean valid(double raw, int status) {
        return !Double.isNaN(raw) && (status & (Status.SENSOR_FAULT | Status.OVER_RANGE)) == 0 && raw <= rangeHigh;
    }

    private int idx(int k) {
        return (head + k) % CAPACITY;
    }

    public int size() {
        return size;
    }

    public long lastTime() {
        return size == 0 ? Long.MIN_VALUE : t[idx(size - 1)];
    }

    /** 求特征；未知特征抛出异常（在加载规则时即被发现）。 */
    public double feature(String name, double[] a, long now) {
        if (size == 0) {
            return Double.NaN;
        }
        int last = idx(size - 1);
        boolean lastValid = valid(v[last], st[last]);
        return switch (name) {
            case "value" -> lastValid ? v[last] : Double.NaN;
            case "raw" -> v[last];
            case "fault" -> (st[last] & Status.SENSOR_FAULT) != 0 || Double.isNaN(v[last]) ? 1 : 0;
            case "overRange" -> (st[last] & Status.OVER_RANGE) != 0 || v[last] > rangeHigh ? 1 : 0;
            case "flatFor" -> (now - flatSince) / 1000.0;
            case "zeroFor" -> zeroSince < 0 ? 0 : (now - zeroSince) / 1000.0;
            case "calibrating" -> any(now, arg(a, 0, 600), Status.CALIBRATE) ? 1 : 0;
            case "calibSuspect" -> calibDetectedAt != Long.MIN_VALUE && now - calibDetectedAt <= arg(a, 0, 600) * 1000 ? 1 : 0;
            case "avg", "max", "min", "range", "delta" -> window(name, now, arg(a, 0, 60));
            case "slope" -> slope(now, arg(a, 0, 300));
            case "timeTo" -> timeTo(arg(a, 0, Double.NaN), now, arg(a, 1, 300), lastValid ? v[last] : Double.NaN);
            case "reversals" -> reversals(now, arg(a, 0, 120), arg(a, 1, 0.1));
            case "spike" -> spike(arg(a, 0, 0.5));
            case "gap" -> gap(now, arg(a, 0, 600));
            default -> throw new IllegalArgumentException("未知特征“" + name + "”");
        };
    }

    /** 所有可用特征名（加载规则时校验用）。 */
    public static final Set<String> FEATURES = Set.of("value", "raw", "fault", "overRange", "flatFor",
            "zeroFor", "calibrating", "calibSuspect", "avg", "max", "min", "range", "delta", "slope", "timeTo", "reversals",
            "spike", "gap");

    private static double arg(double[] a, int i, double def) {
        return a != null && a.length > i ? a[i] : def;
    }

    /** 窗口起点在缓冲中的位置；数据覆盖不到窗口 80% 时返回 -1。 */
    private int windowStart(long now, double seconds) {
        long from = now - (long) (seconds * 1000);
        if (t[idx(0)] > now - (long) (seconds * 800)) {
            return -1;
        }
        int lo = 0;
        int hi = size - 1;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (t[idx(mid)] < from) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    private double window(String kind, long now, double seconds) {
        int s = windowStart(now, seconds);
        if (s < 0) {
            return Double.NaN;
        }
        double sum = 0;
        double mx = Double.NEGATIVE_INFINITY;
        double mn = Double.POSITIVE_INFINITY;
        double first = Double.NaN;
        double lastV = Double.NaN;
        int n = 0;
        for (int k = s; k < size; k++) {
            int i = idx(k);
            if (!valid(v[i], st[i])) {
                continue;
            }
            double x = v[i];
            if (n == 0) {
                first = x;
            }
            lastV = x;
            sum += x;
            mx = Math.max(mx, x);
            mn = Math.min(mn, x);
            n++;
        }
        if (n == 0) {
            return Double.NaN;
        }
        return switch (kind) {
            case "avg" -> sum / n;
            case "max" -> mx;
            case "min" -> mn;
            case "range" -> mx - mn;
            default -> lastV - first;
        };
    }

    private double slope(long now, double seconds) {
        int s = windowStart(now, seconds);
        if (s < 0) {
            return Double.NaN;
        }
        long t0 = t[idx(s)];
        double sx = 0;
        double sy = 0;
        double sxx = 0;
        double sxy = 0;
        int n = 0;
        for (int k = s; k < size; k++) {
            int i = idx(k);
            if (!valid(v[i], st[i])) {
                continue;
            }
            double x = (t[i] - t0) / 60000.0;
            sx += x;
            sy += v[i];
            sxx += x * x;
            sxy += x * v[i];
            n++;
        }
        double den = n * sxx - sx * sx;
        return n < 3 || den == 0 ? Double.NaN : (n * sxy - sx * sy) / den;
    }

    private double timeTo(double th, long now, double seconds, double cur) {
        if (Double.isNaN(th) || Double.isNaN(cur)) {
            return Double.NaN;
        }
        if (cur >= th) {
            return 0;
        }
        double k = slope(now, seconds);
        if (Double.isNaN(k)) {
            return Double.NaN;
        }
        return k <= 0 ? Double.POSITIVE_INFINITY : (th - cur) / k * 60;
    }

    /**
     * 升降反转次数：先在区间内找到第一次幅度不小于 eps 的上升或下降，之后跟踪当前方向的极值，
     * 从极值反向变化不小于 eps 记为一次反转。比较时留 1e-9 容差，避免浮点舍入漏判。
     */
    private double reversals(long now, double seconds, double eps) {
        int s = windowStart(now, seconds);
        if (s < 0) {
            return Double.NaN;
        }
        double e = eps - 1e-9;
        int dir = 0;
        int count = 0;
        double lo = Double.NaN;
        double hi = Double.NaN;
        double ext = Double.NaN;
        for (int k = s; k < size; k++) {
            int i = idx(k);
            if (!valid(v[i], st[i])) {
                continue;
            }
            double x = v[i];
            if (Double.isNaN(lo)) {
                lo = x;
                hi = x;
                continue;
            }
            if (dir == 0) {
                lo = Math.min(lo, x);
                hi = Math.max(hi, x);
                if (x - lo >= e) {
                    dir = 1;
                    ext = x;
                } else if (hi - x >= e) {
                    dir = -1;
                    ext = x;
                }
            } else if (dir > 0) {
                if (x > ext) {
                    ext = x;
                } else if (ext - x >= e) {
                    count++;
                    dir = -1;
                    ext = x;
                }
            } else {
                if (x < ext) {
                    ext = x;
                } else if (x - ext >= e) {
                    count++;
                    dir = 1;
                    ext = x;
                }
            }
        }
        return count;
    }

    private double spike(double eps) {
        if (size < 3) {
            return Double.NaN;
        }
        double a = v[idx(size - 3)];
        double b = v[idx(size - 2)];
        double c = v[idx(size - 1)];
        if (Double.isNaN(a) || Double.isNaN(b) || Double.isNaN(c)) {
            return 0;
        }
        return (b - a >= eps && b - c >= eps) || (a - b >= eps && c - b >= eps) ? 1 : 0;
    }

    private double gap(long now, double seconds) {
        long from = now - (long) (seconds * 1000);
        long mx = 0;
        for (int k = size - 1; k > 0; k--) {
            long b = t[idx(k)];
            if (b < from) {
                break;
            }
            mx = Math.max(mx, b - t[idx(k - 1)]);
        }
        mx = Math.max(mx, now - t[idx(size - 1)]);
        return mx / 1000.0;
    }

    private boolean any(long now, double seconds, int bit) {
        long from = now - (long) (seconds * 1000);
        for (int k = size - 1; k >= 0; k--) {
            int i = idx(k);
            if (t[i] < from) {
                return false;
            }
            if ((st[i] & bit) != 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * 标校伪数据识别（屈世甲、贺耀宜、邢呈呈等，专利 CN107100674B 权利要求的判据，按采样次数计）：
     * 相邻两次采样升幅大于 0.25 且前值不是 0 或故障值时记为候选起点；起点后 60 次采样内取峰值 M1；
     * 峰值后 120 次采样取均值 M2；若 M1−M2 ≥ 0.5、峰值保持超过 3 次采样、且 1.8 &lt; M1 &lt; 2.2（约 2% 标准气样），
     * 判为标校过程产生的伪数据。
     */
    private void detectCalibration(long now) {
        if (size < 2) {
            return;
        }
        double prev = v[idx(size - 2)];
        double cur = v[idx(size - 1)];
        if (candidate < 0 && cur - prev > CAL_STEP && prev != 0 && valid(prev, st[idx(size - 2)])) {
            candidate = seq - 2;
        }
        if (candidate < 0) {
            return;
        }
        long need = candidate + CAL_PEAK_WINDOW + CAL_MEAN_WINDOW + 1;
        if (seq - 1 < need || seq - candidate >= CAPACITY) {
            if (seq - candidate >= CAPACITY) {
                candidate = -1;
            }
            return;
        }
        int base = size - (int) (seq - candidate);
        int peakK = base;
        double m1 = Double.NEGATIVE_INFINITY;
        for (int k = base; k <= base + CAL_PEAK_WINDOW && k < size; k++) {
            double x = v[idx(k)];
            if (!Double.isNaN(x) && x > m1) {
                m1 = x;
                peakK = k;
            }
        }
        if (peakK + CAL_MEAN_WINDOW >= size) {
            return;
        }
        double sum = 0;
        int n = 0;
        for (int k = peakK + 1; k <= peakK + CAL_MEAN_WINDOW; k++) {
            double x = v[idx(k)];
            if (!Double.isNaN(x)) {
                sum += x;
                n++;
            }
        }
        double m2 = n == 0 ? Double.NaN : sum / n;
        int hold = 0;
        for (int k = peakK; k < size && v[idx(k)] >= (m1 + m2) / 2; k++) {
            hold++;
        }
        if (m1 - m2 >= CAL_DROP && hold > CAL_HOLD && m1 > CAL_PEAK_LOW && m1 < CAL_PEAK_HIGH) {
            calibDetectedAt = now;
        }
        candidate = -1;
    }
}
