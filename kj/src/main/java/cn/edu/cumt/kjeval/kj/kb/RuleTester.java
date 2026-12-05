package cn.edu.cumt.kjeval.kj.kb;

import cn.edu.cumt.kjeval.kj.model.Defects;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.SensorKind;
import cn.edu.cumt.kjeval.kj.model.Table19;
import cn.edu.cumt.kjeval.kj.model.Thresholds;
import cn.edu.cumt.kjeval.kj.protocol.Status;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 规则回归样例执行器（类似 promtool test rules 与 Sigma 回归数据）：按样例构造一个只含所需角色的区域，
 * 以 1 秒一条送入合成序列，比较实际级别变化与期望（顺序一致、时刻相差不超过 {@link #TOLERANCE_S} 秒）。
 * <p>序列写法：逗号分隔的段，“v x n”为 n 个 v；“a->b x n”为 n 个点从 a 线性变到 b；“a~b x n”为 a、b 交替；
 * v 可写 nan 表示传感器无数据（故障），写 skip 表示这一秒没有采样（数据中断）。
 */
public final class RuleTester {
    public static final int TOLERANCE_S = 3;
    static final long T0 = 1_700_000_000_000L;

    /** 一个样例的结果。 */
    public record Result(String ruleId, String test, boolean passed, List<String> actual, List<String> expected, String message) {
    }

    private RuleTester() {
    }

    public static List<Result> runAll(KnowledgeBase kb) {
        List<Result> out = new ArrayList<>();
        for (KnowledgeBase.CompiledRule r : kb.rules()) {
            if (r.rule().tests() == null) {
                continue;
            }
            for (KbModel.TestCase tc : r.rule().tests()) {
                out.add(run(kb, r, tc));
            }
        }
        return out;
    }

    public static Result run(KnowledgeBase kb, KnowledgeBase.CompiledRule r, KbModel.TestCase tc) {
        try {
            Map<String, double[]> series = new LinkedHashMap<>();
            tc.series().forEach((role, spec) -> series.put(role, parse(spec)));
            Map<String, double[]> status = new LinkedHashMap<>();
            if (tc.status() != null) {
                tc.status().forEach((role, spec) -> status.put(role, parse(spec)));
            }
            int n = series.values().stream().mapToInt(a -> a.length).max().orElse(0);
            List<PointConfig> pts = new ArrayList<>();
            List<String> order = new ArrayList<>(series.keySet());
            for (String role : order) {
                pts.add(point(kb, r, tc, role));
            }
            RegionConfig region = new RegionConfig(18, "样例区域", "01", pts, List.of(), null);
            MineConfig mine = new MineConfig("320311B0010000000001", "样例", "KJEval-SIM", "dev", 1000, 1.0,
                    List.of(region), List.of(), Defects.none(), "runtime/kb-test");
            KnowledgeBase single = kb;
            KbEngine engine = new KbEngine(single, mine);
            List<String> actual = new ArrayList<>();
            engine.addListener(t -> {
                if (t.ruleId().equals(r.id())) {
                    actual.add((t.t() - T0) / 1000 + ":" + t.to());
                }
            });
            for (int i = 0; i < n; i++) {
                final int at = i;
                if (series.values().stream().allMatch(a -> a[Math.min(at, a.length - 1)] == SKIP)) {
                    continue;
                }
                float[] v = new float[order.size()];
                byte[] st = new byte[order.size()];
                for (int k = 0; k < order.size(); k++) {
                    double[] a = series.get(order.get(k));
                    v[k] = (float) a[Math.min(i, a.length - 1)];
                    double[] s = status.get(order.get(k));
                    st[k] = s == null ? 0 : (byte) (int) s[Math.min(i, s.length - 1)];
                    if (Float.isNaN(v[k])) {
                        st[k] |= (byte) Status.SENSOR_FAULT;
                    }
                }
                engine.onSample(18, T0 + i * 1000L, v, st);
            }
            String msg = compare(actual, tc.expect());
            return new Result(r.id(), tc.name(), msg == null, actual, tc.expect(), msg == null ? "通过" : msg);
        } catch (RuntimeException e) {
            return new Result(r.id(), tc.name(), false, List.of(), tc.expect(), "执行出错：" + e.getMessage());
        }
    }

    private static PointConfig point(KnowledgeBase kb, KnowledgeBase.CompiledRule r, KbModel.TestCase tc, String role) {
        String kind;
        String location;
        if (role.equals("self")) {
            KbModel.Each e = r.rule().scope().each();
            kind = e.kind();
            location = tc.locations() != null && tc.locations().containsKey("self") ? tc.locations().get("self")
                    : e.locations() != null ? e.locations().get(0) : "采煤工作面回风隅角";
        } else {
            KbModel.Role ro = kb.ontology().roles().get(role);
            if (ro == null) {
                throw new IllegalArgumentException("样例中的角色 " + role + " 在本体中不存在");
            }
            kind = ro.kind();
            location = ro.location();
        }
        SensorKind k = SensorKind.valueOf(kind);
        return new PointConfig(role, role, k, location, thresholds(k, location), "test:" + role, List.of(), false);
    }

    /** 样例测点的门限：甲烷按表19 设置地点，一氧化碳按第541条。 */
    static Thresholds thresholds(SensorKind k, String location) {
        try {
            return switch (k) {
                case METHANE -> Table19.of(location);
                case CO -> Table19.of("回风巷一氧化碳");
                default -> null;
            };
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String compare(List<String> actual, List<String> expected) {
        if (actual.size() != expected.size()) {
            return "级别变化次数不符：期望 " + expected + "，实际 " + actual;
        }
        for (int i = 0; i < actual.size(); i++) {
            String[] a = actual.get(i).split(":");
            String[] e = expected.get(i).split(":");
            if (!a[1].equals(e[1]) || Math.abs(Long.parseLong(a[0]) - Long.parseLong(e[0])) > TOLERANCE_S) {
                return "第 " + (i + 1) + " 次变化不符：期望 " + expected.get(i) + "，实际 " + actual.get(i) + "（全部：" + actual + "）";
            }
        }
        return null;
    }

    /** 解析合成序列。 */
    public static double[] parse(String spec) {
        List<Double> out = new ArrayList<>();
        for (String seg : spec.split(",")) {
            String s = seg.trim();
            String[] vx = s.split("x");
            if (vx.length != 2) {
                throw new IllegalArgumentException("序列段“" + s + "”应写成 值x次数");
            }
            int n = Integer.parseInt(vx[1].trim());
            String v = vx[0].trim();
            if (v.contains("->")) {
                double a = num(v.substring(0, v.indexOf("->")));
                double b = num(v.substring(v.indexOf("->") + 2));
                for (int i = 0; i < n; i++) {
                    out.add(n == 1 ? b : a + (b - a) * i / (n - 1));
                }
            } else if (v.contains("~")) {
                double a = num(v.substring(0, v.indexOf('~')));
                double b = num(v.substring(v.indexOf('~') + 1));
                for (int i = 0; i < n; i++) {
                    out.add(i % 2 == 0 ? a : b);
                }
            } else {
                double a = num(v);
                for (int i = 0; i < n; i++) {
                    out.add(a);
                }
            }
        }
        return out.stream().mapToDouble(Double::doubleValue).toArray();
    }

    /** “skip”：这一秒不送采样（模拟数据中断）。 */
    static final double SKIP = Double.NEGATIVE_INFINITY;

    private static double num(String s) {
        s = s.trim();
        if (s.equalsIgnoreCase("skip")) {
            return SKIP;
        }
        return s.equalsIgnoreCase("nan") ? Double.NaN : Double.parseDouble(s);
    }
}
