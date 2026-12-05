package cn.edu.cumt.kjeval.kj.kb;

import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.Thresholds;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 知识库规则引擎（流式、事件时间）。
 * <ol>
 *   <li><b>绑定</b>：按本体角色（测点类型 + 设置地点）把规则绑定到各区域的测点，每个绑定独立维护状态，不写死测点号；</li>
 *   <li><b>状态机</b>：每个级别 正常 →（条件成立）待触发 →（满开延时）触发 →（清除条件成立）待清除 →（满关延时）正常，
 *       对应 ISA-18.2 的开/关延时与回差、Prometheus 的 for / keep_firing_for；</li>
 *   <li><b>升级与去重</b>：同一绑定只有一个告警实例，取正在触发的最高级别，级别变化时输出一次变化事件；</li>
 *   <li><b>设计抑制</b>：抑制条件成立时（如标校中）不触发，只记为“非真实报警”标注（国家矿山安监局 2021 通知要求标注非真实报警数据）；</li>
 *   <li><b>证据链</b>：每次变化都附上规则与版本、命中的特征值、绑定的测点、出处条款与处置动作。</li>
 * </ol>
 * 时间取采样时间，因此同一引擎既用于中心站实时分析，也用于历史数据回测。
 */
public final class KbEngine {
    public static final String NORMAL = "正常";
    public static final String ANNOTATED = "非真实报警";

    /** 一次级别变化。 */
    public record Transition(String ruleId, int version, String ruleName, int region, String binding, String from,
                             String to, long t, String evidence, String action, String references) {
    }

    /** 一个告警实例（同一规则、同一绑定）。 */
    public static final class Alert {
        public final long id;
        public final String ruleId;
        public final String ruleName;
        public final int region;
        public final String binding;
        public final long start;
        public volatile long end;
        public volatile String level;
        public volatile String maxLevel;
        public volatile String evidence;
        public final String action;
        public final String references;

        Alert(long id, Transition tr) {
            this.id = id;
            this.ruleId = tr.ruleId();
            this.ruleName = tr.ruleName();
            this.region = tr.region();
            this.binding = tr.binding();
            this.start = tr.t();
            this.level = tr.to();
            this.maxLevel = tr.to();
            this.evidence = tr.evidence();
            this.action = tr.action();
            this.references = tr.references();
        }

        public boolean open() {
            return end == 0;
        }
    }

    private enum State { NORMAL, PENDING, FIRING, CLEARING }

    /** 规则在一个区域内的一个绑定。 */
    private final class Binding implements Expr.Env {
        final KnowledgeBase.CompiledRule rule;
        final RegionConfig region;
        final Map<String, Integer> roles;
        final String label;
        final State[] state;
        final long[] since;
        String active = NORMAL;
        long now;

        Binding(KnowledgeBase.CompiledRule rule, RegionConfig region, Map<String, Integer> roles) {
            this.rule = rule;
            this.region = region;
            this.roles = roles;
            this.state = new State[rule.levels().size()];
            this.since = new long[state.length];
            Arrays.fill(state, State.NORMAL);
            StringBuilder sb = new StringBuilder("区域" + region.id());
            roles.forEach((role, i) -> sb.append(' ').append(role).append('=').append(region.points().get(i).id()));
            this.label = sb.toString();
        }

        @Override
        public double feature(String role, String name, double[] args) {
            Integer i = roles.get(role);
            if (i == null) {
                return Double.NaN;
            }
            PointConfig p = region.points().get(i);
            Thresholds th = p.thresholds();
            return switch (name) {
                case "alarmTh" -> th == null ? Double.NaN : th.alarm();
                case "cutTh" -> th == null || th.cut() == null ? Double.NaN : th.cut();
                case "restoreTh" -> th == null || th.restore() == null ? Double.NaN : th.restore();
                case "rangeHigh" -> p.kind().high();
                default -> series(region.id(), i).feature(name, args, now);
            };
        }

        void evaluate(long t) {
            now = t;
            boolean suppressed = rule.suppress() != null && Expr.truth(rule.suppress().eval(this));
            if (suppressed) {
                boolean any = false;
                for (KnowledgeBase.CompiledLevel l : rule.levels()) {
                    any |= Expr.truth(l.when().eval(this));
                }
                Arrays.fill(state, State.NORMAL);
                String target = any ? ANNOTATED : NORMAL;
                if (!target.equals(active)) {
                    change(target, any ? (rule.rule().suppressNote() == null ? "抑制条件成立" : rule.rule().suppressNote()) : "");
                }
                return;
            }
            int best = -1;
            for (int k = 0; k < state.length; k++) {
                KnowledgeBase.CompiledLevel l = rule.levels().get(k);
                boolean cond = Expr.truth(l.when().eval(this));
                boolean clear = l.clear() != null ? Expr.truth(l.clear().eval(this)) : !cond;
                switch (state[k]) {
                    case NORMAL -> {
                        if (cond) {
                            state[k] = l.onDelayMs() == 0 ? State.FIRING : State.PENDING;
                            since[k] = t;
                        }
                    }
                    case PENDING -> {
                        if (!cond) {
                            state[k] = State.NORMAL;
                        } else if (t - since[k] >= l.onDelayMs()) {
                            state[k] = State.FIRING;
                        }
                    }
                    case FIRING -> {
                        if (clear) {
                            state[k] = l.offDelayMs() == 0 ? State.NORMAL : State.CLEARING;
                            since[k] = t;
                        }
                    }
                    case CLEARING -> {
                        if (!clear) {
                            state[k] = State.FIRING;
                        } else if (t - since[k] >= l.offDelayMs()) {
                            state[k] = State.NORMAL;
                        }
                    }
                }
                if ((state[k] == State.FIRING || state[k] == State.CLEARING)
                        && (best < 0 || l.rank() > rule.levels().get(best).rank())) {
                    best = k;
                }
            }
            String next = best < 0 ? NORMAL : rule.levels().get(best).level();
            if (!next.equals(active)) {
                change(next, best < 0 ? "" : evidence(rule.levels().get(best).when()));
            }
        }

        private void change(String to, String ev) {
            KbModel.Rule r = rule.rule();
            StringBuilder refs = new StringBuilder();
            for (KbModel.Reference ref : r.references()) {
                KbModel.Source s = kb.sources().get(ref.source());
                if (!refs.isEmpty()) {
                    refs.append("；");
                }
                refs.append(s.title()).append(ref.clause() == null ? "" : " " + ref.clause());
            }
            Transition tr = new Transition(r.id(), r.version(), r.name(), region.id(), label, active, to, now, ev,
                    r.rationale().action(), refs.toString());
            active = to;
            emit(tr);
        }

        /** 证据：条件中各特征当前的取值。 */
        private String evidence(Expr.Node n) {
            Map<String, Double> vals = new LinkedHashMap<>();
            collect(n, vals);
            StringBuilder sb = new StringBuilder();
            vals.forEach((k, v) -> {
                if (!sb.isEmpty()) {
                    sb.append("，");
                }
                sb.append(k).append('=').append(Double.isNaN(v) ? "无数据" : Double.isInfinite(v) ? "∞" : fmt(v));
            });
            return sb.toString();
        }

        private void collect(Expr.Node n, Map<String, Double> out) {
            switch (n) {
                case Expr.Feature f -> out.put(f.toString(), f.eval(this));
                case Expr.Unary u -> collect(u.a(), out);
                case Expr.Binary b -> {
                    collect(b.a(), out);
                    collect(b.b(), out);
                }
                default -> {
                }
            }
        }
    }

    private final KnowledgeBase kb;
    private final Map<Integer, Map<Integer, PointSeries>> series = new HashMap<>();
    private final Map<Integer, List<Binding>> bindings = new HashMap<>();
    private final List<Consumer<Transition>> listeners = new CopyOnWriteArrayList<>();
    private final Map<String, Alert> open = new HashMap<>();
    private final List<Alert> history = new CopyOnWriteArrayList<>();
    private long alertIds;
    /** 告警历史在内存中最多保留的条数。 */
    static final int HISTORY_LIMIT = 5000;

    public KbEngine(KnowledgeBase kb, MineConfig mine) {
        this.kb = kb;
        for (RegionConfig r : mine.regions()) {
            Map<Integer, PointSeries> s = new HashMap<>();
            for (int i = 0; i < r.points().size(); i++) {
                s.put(i, new PointSeries(r.points().get(i).kind().high()));
            }
            series.put(r.id(), s);
            List<Binding> list = new ArrayList<>();
            for (KnowledgeBase.CompiledRule rule : kb.rules()) {
                if (!rule.rule().status().equals("deprecated")) {
                    bind(rule, r, list);
                }
            }
            bindings.put(r.id(), list);
        }
    }

    private void bind(KnowledgeBase.CompiledRule rule, RegionConfig region, List<Binding> out) {
        KbModel.Scope sc = rule.rule().scope();
        Map<String, Integer> base = new LinkedHashMap<>();
        List<String> required = sc.roles() == null ? List.of() : sc.roles();
        for (String role : required) {
            int i = resolve(region, kb.ontology().roles().get(role));
            if (i < 0) {
                return;
            }
            base.put(role, i);
        }
        if (sc.optional() != null) {
            for (String role : sc.optional()) {
                int i = resolve(region, kb.ontology().roles().get(role));
                if (i >= 0) {
                    base.put(role, i);
                }
            }
        }
        if (sc.each() == null) {
            out.add(new Binding(rule, region, base));
            return;
        }
        KbModel.Each e = sc.each();
        for (int i = 0; i < region.points().size(); i++) {
            PointConfig p = region.points().get(i);
            if (!p.kind().name().equals(e.kind())) {
                continue;
            }
            if (e.locations() != null && !e.locations().contains(p.location())) {
                continue;
            }
            if (Boolean.TRUE.equals(e.thresholds()) && p.thresholds() == null) {
                continue;
            }
            Map<String, Integer> roles = new LinkedHashMap<>();
            roles.put("self", i);
            roles.putAll(base);
            out.add(new Binding(rule, region, roles));
        }
    }

    private static int resolve(RegionConfig region, KbModel.Role role) {
        if (role == null) {
            return -1;
        }
        for (int i = 0; i < region.points().size(); i++) {
            PointConfig p = region.points().get(i);
            if (p.kind().name().equals(role.kind()) && p.location().equals(role.location())) {
                return i;
            }
        }
        return -1;
    }

    private PointSeries series(int region, int point) {
        return series.get(region).get(point);
    }

    public void addListener(Consumer<Transition> l) {
        listeners.add(l);
    }

    /** 送入一个区域的一条采样（values/status 与区域测点顺序一致）。早于已有数据的采样（如续传补来的历史数据）不参与实时分析。 */
    public synchronized void onSample(int region, long time, float[] values, byte[] status) {
        Map<Integer, PointSeries> s = series.get(region);
        if (s == null) {
            return;
        }
        if (!s.isEmpty() && time <= s.get(0).lastTime()) {
            return;
        }
        for (int i = 0; i < values.length && i < s.size(); i++) {
            s.get(i).add(time, values[i], status[i] & 0xFF);
        }
        for (Binding b : bindings.get(region)) {
            b.evaluate(time);
        }
    }

    private void emit(Transition tr) {
        String key = tr.ruleId() + "|" + tr.binding();
        Alert a = open.get(key);
        if (a == null && !tr.to().equals(NORMAL)) {
            a = new Alert(++alertIds, tr);
            open.put(key, a);
            history.add(a);
            while (history.size() > HISTORY_LIMIT) {
                history.remove(0);
            }
        } else if (a != null) {
            if (tr.to().equals(NORMAL)) {
                a.end = tr.t();
                open.remove(key);
            } else {
                a.level = tr.to();
                if (kb.rank(tr.to()) > kb.rank(a.maxLevel)) {
                    a.maxLevel = tr.to();
                }
                a.evidence = tr.evidence();
            }
        }
        listeners.forEach(l -> l.accept(tr));
    }

    public List<Alert> alerts() {
        return List.copyOf(history);
    }

    /** 每个区域的绑定数（界面展示“规则适用于哪些测点”）。 */
    public synchronized Map<String, List<String>> bindingsByRule() {
        Map<String, List<String>> m = new LinkedHashMap<>();
        bindings.values().forEach(list -> list.forEach(b -> m.computeIfAbsent(b.rule.id(), k -> new ArrayList<>()).add(b.label)));
        return m;
    }

    public KnowledgeBase kb() {
        return kb;
    }

    static String fmt(double v) {
        return Math.abs(v - Math.rint(v)) < 1e-9 ? String.valueOf((long) Math.rint(v)) : String.format("%.3f", v)
                .replaceAll("0+$", "").replaceAll("\\.$", "");
    }
}
