package cn.edu.cumt.kjeval.kj.kb;

import cn.edu.cumt.kjeval.kj.model.SensorKind;
import com.fasterxml.jackson.core.type.TypeReference;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 知识库总入口：规则库（{@link KnowledgeBase}）＋条款文本库（{@link ClauseCorpus}）＋处置预案＋检索索引（{@link TextIndex}）
 * ＋关系图（{@link KbGraph}）。加载时做一致性校验：规则和预案引用的条款必须能在原文中找到（“引用可解析”），
 * 预案触发的规则、测点类型、异常编码必须存在。
 */
public final class KbLibrary {
    /** 预案的一步，依据已解析到条款。 */
    public record ResolvedStep(KbModel.Step step, List<ClauseCorpus.Cite> cites) {
    }

    /** 138 号文表5 中本平台产生的异常类型编码。 */
    public static final Set<String> ALARM_CODES = Set.of("001", "002", "003", "004", "006", "008");

    private static volatile KbLibrary shared;

    private final KnowledgeBase kb;
    private final ClauseCorpus corpus;
    private final List<List<String>> dictionary;
    private final List<KbModel.Playbook> playbooks;
    private final List<TextIndex.Doc> docs = new ArrayList<>();
    private final TextIndex index;
    private final KbGraph graph = new KbGraph();

    private KbLibrary(KnowledgeBase kb, ClauseCorpus corpus, List<List<String>> thesaurus, List<KbModel.Playbook> playbooks) {
        this.kb = kb;
        this.corpus = corpus;
        this.playbooks = List.copyOf(playbooks);
        List<List<String>> dict = new ArrayList<>(thesaurus);
        kb.ontology().locations().forEach(l -> dict.add(List.of(l.name())));
        for (SensorKind k : SensorKind.values()) {
            if (dict.stream().noneMatch(g -> g.contains(k.label()))) {
                dict.add(List.of(k.label()));
            }
        }
        this.dictionary = List.copyOf(dict);
        validate();
        buildDocs();
        this.index = new TextIndex(docs, dictionary, TextIndex.Mode.FULL);
        buildGraph();
    }

    /** 从类路径加载。 */
    public static KbLibrary load() {
        KnowledgeBase kb = KnowledgeBase.load();
        try {
            List<KbModel.CorpusDoc> cd = KnowledgeBase.read("kb/corpus.yaml", new TypeReference<>() {
            });
            List<List<String>> th = KnowledgeBase.read("kb/thesaurus.yaml", new TypeReference<>() {
            });
            List<KbModel.Playbook> pb = KnowledgeBase.read("kb/playbooks.yaml", new TypeReference<>() {
            });
            return new KbLibrary(kb, ClauseCorpus.load(cd, kb.sources()), th, pb);
        } catch (IOException e) {
            throw new IllegalStateException("知识库加载失败：" + e.getMessage(), e);
        }
    }

    /** 进程内共享的一份（加载约需数百毫秒）。 */
    public static KbLibrary shared() {
        KbLibrary s = shared;
        if (s == null) {
            synchronized (KbLibrary.class) {
                if (shared == null) {
                    shared = load();
                }
                s = shared;
            }
        }
        return s;
    }

    /** 检索评测用的标注查询集（kb/qrels.yaml）。 */
    public static List<KbModel.Qrel> qrels() {
        return qrels("kb/qrels.yaml");
    }

    /** 指定类路径中的标注查询集，如 kb/qrels-holdout.yaml（留出集）。 */
    public static List<KbModel.Qrel> qrels(String resource) {
        try {
            return KnowledgeBase.read(resource, new TypeReference<>() {
            });
        } catch (IOException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    public KnowledgeBase rules() {
        return kb;
    }

    public ClauseCorpus corpus() {
        return corpus;
    }

    public List<KbModel.Playbook> playbooks() {
        return playbooks;
    }

    public TextIndex index() {
        return index;
    }

    /** 以指定模式另建一份索引（消融对比用）。 */
    public TextIndex index(TextIndex.Mode mode) {
        return mode == TextIndex.Mode.FULL ? index : new TextIndex(docs, dictionary, mode);
    }

    /** 以指定模式和参数另建一份索引（调参用）。 */
    public TextIndex index(TextIndex.Mode mode, TextIndex.Options options) {
        return new TextIndex(docs, dictionary, mode, options);
    }

    public KbGraph graph() {
        return graph;
    }

    public KbModel.Source source(String id) {
        return kb.sources().get(id);
    }

    /** 规则某条出处解析到的条款（出处不在语料中，如论文，则为空表）。 */
    public List<ClauseCorpus.Cite> cites(KbModel.Reference ref) {
        return corpus.resolve(ref.source(), ref.clause());
    }

    /** “GZ2025 第533条”形式的依据解析为条款。 */
    public List<ClauseCorpus.Cite> cites(String ref) {
        int sp = ref.indexOf(' ');
        return sp < 0 ? List.of() : corpus.resolve(ref.substring(0, sp), ref.substring(sp + 1));
    }

    /**
     * 适用的处置预案：异常编码与测点类型都匹配（预案未限定的维度视为匹配），或规则编号在预案触发列表中。
     *
     * @param code 138 号文异常编码，可空
     * @param kind 测点类型（SensorKind 名），可空
     * @param rule 知识库规则编号，可空
     */
    public List<KbModel.Playbook> playbooksFor(String code, String kind, String rule) {
        List<KbModel.Playbook> out = new ArrayList<>();
        for (KbModel.Playbook p : playbooks) {
            KbModel.Trigger t = p.trigger();
            boolean byRule = rule != null && t.rules() != null && t.rules().contains(rule);
            boolean byCode = code != null && t.codes() != null && t.codes().contains(code)
                    && (t.kinds() == null || kind == null || t.kinds().contains(kind));
            if (byRule || byCode) {
                out.add(p);
            }
        }
        return out;
    }

    public List<ResolvedStep> resolve(KbModel.Playbook p) {
        List<ResolvedStep> out = new ArrayList<>();
        for (KbModel.Step s : p.steps()) {
            List<ClauseCorpus.Cite> c = new ArrayList<>();
            s.refs().forEach(r -> c.addAll(cites(r)));
            out.add(new ResolvedStep(s, c));
        }
        return out;
    }

    private static final Pattern DOC_MENTION = Pattern.compile(
            "(《煤矿安全规程》|安全规程|规程|防治煤与瓦斯突出细则|防突细则|煤矿防灭火细则|防灭火细则|AQ ?6201 ?报批稿|AQ ?6201[-—]\\d{4}|AQ ?1029(?:[-—]\\d{4})?)");
    private static final Pattern CLAUSE_MENTION = Pattern.compile("第(\\d{1,3})条((?:（[一二三四五六七八九十]+）)?)|第?(\\d{1,2}(?:\\.\\d{1,2}){1,4})条?");

    /**
     * 从一段自由文本（如测评项的“依据”）中找出对语料条款的引用：先认出文件名，其后出现的“第N条”“5.7.5条”都归到该文件，
     * 直到出现下一个文件名。AQ 6201—2019 正式本不在语料中，其后的条号不解析。
     */
    public List<ClauseCorpus.Cite> findCitations(String text) {
        List<ClauseCorpus.Cite> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        Matcher d = DOC_MENTION.matcher(text);
        List<int[]> spans = new ArrayList<>();
        List<String> srcs = new ArrayList<>();
        while (d.find()) {
            String m = d.group(1);
            String src = m.contains("规程") ? "GZ2025" : m.contains("突出") ? "FT2019" : m.contains("防灭火") ? "FMH2021"
                    : m.contains("报批稿") ? "AQ6201P" : m.contains("1029") ? "AQ1029" : null;
            spans.add(new int[]{d.start(), d.end()});
            srcs.add(src);
        }
        for (int i = 0; i < spans.size(); i++) {
            String src = srcs.get(i);
            if (src == null) {
                continue;
            }
            int to = i + 1 < spans.size() ? spans.get(i + 1)[0] : text.length();
            Matcher c = CLAUSE_MENTION.matcher(text.substring(spans.get(i)[1], to));
            while (c.find()) {
                String ref = c.group(1) != null ? "第" + c.group(1) + "条" + c.group(2) : c.group(3);
                for (ClauseCorpus.Cite x : corpus.resolve(src, ref)) {
                    if (out.stream().noneMatch(y -> y.clauseId().equals(x.clauseId()))) {
                        out.add(x);
                    }
                }
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- 构建

    private void validate() {
        List<String> bad = new ArrayList<>();
        for (KnowledgeBase.CompiledRule r : kb.rules()) {
            for (KbModel.Reference ref : r.rule().references()) {
                if (corpus.covers(ref.source()) && cites(ref).isEmpty()) {
                    bad.add(r.id() + " 引用的 " + ref.source() + " " + ref.clause() + " 在原文中找不到");
                }
            }
        }
        Set<String> ruleIds = new HashSet<>();
        kb.rules().forEach(r -> ruleIds.add(r.id()));
        Set<String> kinds = new HashSet<>();
        Arrays.stream(SensorKind.values()).forEach(k -> kinds.add(k.name()));
        Set<String> ids = new HashSet<>();
        for (KbModel.Playbook p : playbooks) {
            if (!ids.add(p.id())) {
                bad.add("预案编号重复：" + p.id());
            }
            KbModel.Trigger t = p.trigger();
            if (t.rules() != null) {
                t.rules().stream().filter(x -> !ruleIds.contains(x)).forEach(x -> bad.add(p.id() + " 触发的规则 " + x + " 不存在"));
            }
            if (t.kinds() != null) {
                t.kinds().stream().filter(x -> !kinds.contains(x)).forEach(x -> bad.add(p.id() + " 的测点类型 " + x + " 不存在"));
            }
            if (t.codes() != null) {
                t.codes().stream().filter(x -> !ALARM_CODES.contains(x)).forEach(x -> bad.add(p.id() + " 的异常编码 " + x + " 不在表5范围"));
            }
            for (KbModel.Step s : p.steps()) {
                if (s.refs() == null || s.refs().isEmpty()) {
                    bad.add(p.id() + " 的步骤“" + s.text() + "”没有依据");
                    continue;
                }
                for (String ref : s.refs()) {
                    if (cites(ref).isEmpty()) {
                        bad.add(p.id() + " 的依据 " + ref + " 在原文中找不到");
                    }
                }
            }
        }
        if (!bad.isEmpty()) {
            throw new IllegalArgumentException("知识库一致性校验失败：\n" + String.join("\n", bad));
        }
    }

    private void buildDocs() {
        for (ClauseCorpus.Clause c : corpus.all()) {
            String head = String.join(" ", c.path()) + " " + c.label() + " " + c.title();
            docs.add(new TextIndex.Doc(c.id(), "条款", c.source(), head, c.text()));
        }
        for (KnowledgeBase.CompiledRule r : kb.rules()) {
            KbModel.Rule x = r.rule();
            String body = x.rationale().cause() + "。" + x.rationale().consequence() + "。" + x.rationale().action()
                    + (x.falsePositives() == null ? "" : "。" + String.join("；", x.falsePositives()));
            docs.add(new TextIndex.Doc(x.id(), "规则", null, x.name() + " " + x.type(), body));
        }
        for (KbModel.Playbook p : playbooks) {
            StringBuilder sb = new StringBuilder();
            p.steps().forEach(s -> sb.append(s.who()).append("：").append(s.text()).append("。\n"));
            docs.add(new TextIndex.Doc(p.id(), "处置", null, p.name(), sb.toString().strip()));
        }
    }

    private void buildGraph() {
        KbGraph g = graph;
        kb.sources().values().forEach(s -> g.node("S:" + s.id(), "出处", s.title(), s.verify()));
        for (ClauseCorpus.Clause c : corpus.all()) {
            g.node("C:" + c.id(), "条款", c.source() + " " + c.label(), c.title());
            g.edge("C:" + c.id(), "出自", "S:" + c.source(), "");
        }
        kb.ontology().locations().forEach(l -> g.node("L:" + l.name(), "地点", l.name(), l.group()));
        kb.ontology().locations().forEach(l -> {
            if (l.upstream() != null) {
                l.upstream().forEach(u -> g.edge("L:" + u, "上风侧", "L:" + l.name(), "沿风流"));
            }
        });
        for (SensorKind k : SensorKind.values()) {
            g.node("K:" + k.name(), "测点类型", k.label(), k.name());
        }
        kb.ontology().levels().forEach(l -> g.node("V:" + l.name(), "级别", l.name(), l.meaning()));
        kb.ontology().roles().forEach((id, r) -> {
            g.node("O:" + id, "角色", r.desc(), id);
            g.edge("O:" + id, "位于", "L:" + r.location(), "");
            if (g.get("K:" + r.kind()) != null) {
                g.edge("O:" + id, "测点类型", "K:" + r.kind(), "");
            }
        });
        for (KnowledgeBase.CompiledRule cr : kb.rules()) {
            KbModel.Rule r = cr.rule();
            String rid = "R:" + r.id();
            g.node(rid, "规则", r.id() + " " + r.name(), r.status());
            if (r.scope().each() != null) {
                g.edge(rid, "作用于", "K:" + r.scope().each().kind(), "每个测点");
                if (r.scope().each().locations() != null) {
                    r.scope().each().locations().forEach(l -> g.edge(rid, "作用于", "L:" + l, ""));
                }
            }
            if (r.scope().roles() != null) {
                r.scope().roles().forEach(x -> g.edge(rid, "作用于", "O:" + x, ""));
            }
            cr.levels().forEach(l -> g.edge(rid, "输出", "V:" + l.level(), ""));
            for (KbModel.Reference ref : r.references()) {
                List<ClauseCorpus.Cite> cs = cites(ref);
                if (cs.isEmpty()) {
                    g.edge(rid, "引用", "S:" + ref.source(), ref.clause());
                }
                cs.forEach(c -> g.edge(rid, "引用", "C:" + c.clauseId(), c.sub()));
            }
        }
        for (KbModel.Playbook p : playbooks) {
            String pid = "P:" + p.id();
            g.node(pid, "预案", p.name(), p.id());
            if (p.trigger().rules() != null) {
                p.trigger().rules().forEach(x -> g.edge(pid, "处置", "R:" + x, ""));
            }
            if (p.trigger().kinds() != null) {
                p.trigger().kinds().forEach(x -> g.edge(pid, "处置", "K:" + x, ""));
            }
            for (ResolvedStep s : resolve(p)) {
                s.cites().forEach(c -> g.edge(pid, "依据", "C:" + c.clauseId(), s.step().who()));
            }
        }
        // 实体链接：条款正文中提到的设置地点和测点类型（本体词典匹配，取最长匹配）
        Map<String, String> terms = new LinkedHashMap<>();
        kb.ontology().locations().stream().filter(l -> l.note() == null).forEach(l -> terms.put(l.name(), "L:" + l.name()));
        terms.put("回风隅角", "L:采煤工作面回风隅角");
        terms.put("一氧化碳传感器", "K:CO");
        terms.put("甲烷传感器", "K:METHANE");
        terms.put("风速传感器", "K:WIND");
        terms.put("温度传感器", "K:TEMP");
        terms.put("局部通风机", "K:FAN");
        for (ClauseCorpus.Clause c : corpus.all()) {
            for (Map.Entry<String, String> e : terms.entrySet()) {
                if (c.text().contains(e.getKey())) {
                    g.edge("C:" + c.id(), "提及", e.getValue(), e.getKey());
                }
            }
        }
    }

    /** 测评项（由 eval 模块提供）挂到关系图上：依据文本中能解析到的条款都连一条“依据”边。 */
    public synchronized void linkTestItem(String id, String name, String basis) {
        String nid = "T:" + id;
        if (graph.get(nid) != null) {
            return;
        }
        graph.node(nid, "测评项", id + " " + name, "");
        for (ClauseCorpus.Cite c : findCitations(basis)) {
            graph.edge(nid, "依据", "C:" + c.clauseId(), c.sub());
        }
    }
}
