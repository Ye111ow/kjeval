package cn.edu.cumt.kjeval.kj.kb;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 安全监控知识库：出处库、本体（位置类、角色、级别）与规则库。从类路径 kb/ 下的 YAML 文件加载，
 * 加载时编译全部条件表达式并做一致性校验（规则即代码：有任何问题都在加载时报出，而不是运行时）。
 */
public final class KnowledgeBase {
    /** 编译后的一个级别。 */
    public record CompiledLevel(String level, int rank, Expr.Node when, Expr.Node clear, long onDelayMs, long offDelayMs,
                                String whenText) {
    }

    /** 编译后的规则。 */
    public record CompiledRule(KbModel.Rule rule, List<CompiledLevel> levels, Expr.Node suppress, Set<String> roles) {
        public String id() {
            return rule.id();
        }
    }

    public static final Set<String> STATUSES = Set.of("experimental", "test", "stable", "deprecated");
    /** 由测点配置提供的“特征”。 */
    public static final Set<String> POINT_ATTRS = Set.of("alarmTh", "cutTh", "restoreTh", "rangeHigh");

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory())
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);
    private static final Pattern PARAM = Pattern.compile("\\$([A-Z][A-Z0-9_]*)");

    private final Map<String, KbModel.Source> sources = new LinkedHashMap<>();
    private final KbModel.Ontology ontology;
    private final Map<String, Integer> ranks = new LinkedHashMap<>();
    private final List<CompiledRule> rules = new ArrayList<>();

    private KnowledgeBase(List<KbModel.Source> src, KbModel.Ontology onto, List<KbModel.Rule> raw) {
        src.forEach(s -> {
            if (sources.put(s.id(), s) != null) {
                throw new IllegalArgumentException("出处编号重复：" + s.id());
            }
        });
        this.ontology = onto;
        onto.levels().forEach(l -> ranks.put(l.name(), l.rank()));
        Set<String> ids = new HashSet<>();
        for (KbModel.Rule r : raw) {
            if (!ids.add(r.id())) {
                throw new IllegalArgumentException("规则编号重复：" + r.id());
            }
            rules.add(compile(r));
        }
    }

    /** 从类路径加载（kb/sources.yaml、kb/ontology.yaml、kb/index.yaml 列出的规则文件）。 */
    public static KnowledgeBase load() {
        try {
            List<KbModel.Source> src = read("kb/sources.yaml", new TypeReference<>() {
            });
            KbModel.Ontology onto = read("kb/ontology.yaml", new TypeReference<>() {
            });
            List<String> index = read("kb/index.yaml", new TypeReference<>() {
            });
            List<KbModel.Rule> raw = new ArrayList<>();
            for (String f : index) {
                try {
                    raw.add(read("kb/rules/" + f, new TypeReference<>() {
                    }));
                } catch (IOException | RuntimeException e) {
                    throw new IllegalArgumentException("规则文件 " + f + "：" + e.getMessage(), e);
                }
            }
            return new KnowledgeBase(src, onto, raw);
        } catch (IOException e) {
            throw new IllegalStateException("知识库加载失败：" + e.getMessage(), e);
        }
    }

    static <T> T read(String path, TypeReference<T> type) throws IOException {
        try (InputStream in = KnowledgeBase.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IOException("类路径中没有 " + path);
            }
            return YAML.readValue(in, type);
        }
    }

    private CompiledRule compile(KbModel.Rule r) {
        String where = "规则 " + r.id() + "：";
        if (!STATUSES.contains(r.status())) {
            throw new IllegalArgumentException(where + "status 应为 " + STATUSES);
        }
        if (r.levels() == null || r.levels().isEmpty()) {
            throw new IllegalArgumentException(where + "没有级别");
        }
        if (r.references() == null || r.references().isEmpty()) {
            throw new IllegalArgumentException(where + "没有出处（每条规则必须可追溯）");
        }
        for (KbModel.Reference ref : r.references()) {
            if (!sources.containsKey(ref.source())) {
                throw new IllegalArgumentException(where + "出处 " + ref.source() + " 不在出处库中");
            }
        }
        if ((r.status().equals("stable") || r.status().equals("test")) && (r.tests() == null || r.tests().isEmpty())) {
            throw new IllegalArgumentException(where + r.status() + " 状态的规则必须带回归样例");
        }
        if (r.rationale() == null || r.rationale().action() == null) {
            throw new IllegalArgumentException(where + "缺少处置动作（rationale.action）");
        }
        Set<String> roles = new HashSet<>();
        if (r.scope().each() != null) {
            roles.add("self");
        }
        if (r.scope().roles() != null) {
            for (String role : r.scope().roles()) {
                if (!ontology.roles().containsKey(role)) {
                    throw new IllegalArgumentException(where + "本体中没有角色 " + role);
                }
                roles.add(role);
            }
        }
        if (r.scope().optional() != null) {
            roles.addAll(r.scope().optional());
        }
        List<CompiledLevel> lv = new ArrayList<>();
        for (KbModel.LevelRule l : r.levels()) {
            Integer rank = ranks.get(l.level());
            if (rank == null) {
                throw new IllegalArgumentException(where + "未知级别 " + l.level());
            }
            Expr.Node when = expr(r, l.when(), roles, where);
            Expr.Node clear = l.clear() == null ? null : expr(r, l.clear(), roles, where);
            lv.add(new CompiledLevel(l.level(), rank, when, clear, millis(l.onDelay() == null ? null : subst(r, l.onDelay(), where)),
                    millis(l.offDelay() == null ? null : subst(r, l.offDelay(), where)),
                    subst(r, l.when(), where)));
        }
        Expr.Node sup = r.suppress() == null ? null : expr(r, r.suppress(), roles, where);
        if (r.tests() != null) {
            for (KbModel.TestCase tc : r.tests()) {
                for (String e : tc.expect()) {
                    String lvl = e.substring(e.indexOf(':') + 1);
                    if (!lvl.equals(KbEngine.NORMAL) && !lvl.equals(KbEngine.ANNOTATED) && !ranks.containsKey(lvl)) {
                        throw new IllegalArgumentException(where + "样例“" + tc.name() + "”期望了未知级别 " + lvl);
                    }
                }
            }
        }
        return new CompiledRule(r, List.copyOf(lv), sup, Set.copyOf(roles));
    }

    private Expr.Node expr(KbModel.Rule r, String text, Set<String> roles, String where) {
        Expr.Node n = Expr.parse(subst(r, text, where));
        check(n, roles, where);
        return n;
    }

    private static void check(Expr.Node n, Set<String> roles, String where) {
        switch (n) {
            case Expr.Feature f -> {
                if (!roles.contains(f.role())) {
                    throw new IllegalArgumentException(where + "表达式引用了范围外的角色 " + f.role());
                }
                if (!PointSeries.FEATURES.contains(f.name()) && !POINT_ATTRS.contains(f.name())) {
                    throw new IllegalArgumentException(where + "未知特征 " + f.name());
                }
                f.args().forEach(x -> check(x, roles, where));
            }
            case Expr.Unary u -> check(u.a(), roles, where);
            case Expr.Binary b -> {
                check(b.a(), roles, where);
                check(b.b(), roles, where);
            }
            default -> {
            }
        }
    }

    /** 把 $参数名 替换为参数值；引用了未定义的参数则报错。 */
    static String subst(KbModel.Rule r, String text, String where) {
        Matcher m = PARAM.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            KbModel.Param p = r.params() == null ? null : r.params().get(m.group(1));
            if (p == null) {
                throw new IllegalArgumentException(where + "未定义参数 $" + m.group(1));
            }
            if (p.basis() == null || p.basis().isBlank()) {
                throw new IllegalArgumentException(where + "参数 $" + m.group(1) + " 没有写明取值理由");
            }
            m.appendReplacement(sb, Double.toString(p.value()));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    static long millis(String d) {
        return d == null || d.isBlank() ? 0 : (long) (Expr.number(d.trim()) * 1000);
    }

    public List<CompiledRule> rules() {
        return rules;
    }

    public Map<String, KbModel.Source> sources() {
        return sources;
    }

    public KbModel.Ontology ontology() {
        return ontology;
    }

    public int rank(String level) {
        return ranks.getOrDefault(level, -1);
    }
}
