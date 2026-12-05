package cn.edu.cumt.kjeval.kj.kb;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 离线全文检索：BM25（k1=1.2，b=0.75），idf 按条款（整条）计算。中文不分词，按“字二元组”切分，并以较低权重同时输出单字
 * （同 Lucene CJKBigramFilter 的 outputUnigrams 思路，补上“挂”“查”这类单字动词）；本体与同义词表中的领域词作为整词
 * “概念记号”（瓦斯、CH4 都归到“甲烷”）；长条文按“整条得分与最佳段落得分加权”打分（父子分段）；
 * 查询中出现“规程第193条”“5.7.17”时直接定位条款；最好结果覆盖的查询信息量不足时提示“依据不足”。
 * <p>六种模式用于消融对比，逐级叠加：UNIGRAM（单字）、BIGRAM（二元组）、BIGRAM_UNI（＋单字）、DICT（＋领域词与同义词归一）、
 * PARENT_CHILD（＋父子分段）、FULL（＋问句词过滤、条号定位、依据不足提示）。
 */
public final class TextIndex {
    public enum Mode { UNIGRAM, BIGRAM, BIGRAM_UNI, DICT, PARENT_CHILD, FULL }

    /**
     * 可调参数。
     *
     * @param unigramWeight 二元组之外附加单字记号的查询权重（0 表示不加单字）
     * @param parentBlend   父子分段时整条得分的权重，其余给最佳段落得分（1 表示只看整条）
     * @param minCoverage   依据不足阈值：第一名覆盖的查询信息量（IDF 加权，不计单字记号）低于此值时提示
     */
    public record Options(double unigramWeight, double parentBlend, double minCoverage) {
        /** 在调参集（qrels.yaml 与 qrels-holdout.yaml 共 78 条）上网格搜索选定，见 RetrievalEval.tune 与设计文档 6.5。 */
        public static final Options DEFAULT = new Options(0.3, 0.5, 0.41);
    }

    /** 被检索的文档：type 为 条款 / 规则 / 处置。 */
    public record Doc(String id, String type, String source, String head, String text) {
    }

    /** 命中：marks 为摘要中需要高亮的区间（成对的起止下标）。 */
    public record Hit(Doc doc, double score, double coverage, boolean exact, String snippet, List<int[]> marks) {
    }

    /** 检索结果：grounded=false 表示知识库中没有足够依据。 */
    public record Result(String query, List<Hit> hits, boolean grounded, String note) {
    }

    private static final double K1 = 1.2;
    private static final double B = 0.75;
    /** 当前采用的依据不足阈值。 */
    public static final double MIN_COVERAGE = Options.DEFAULT.minCoverage();
    private static final int SNIPPET = 110;
    private static final String UNI = "¹";
    private static final Pattern ASCII = Pattern.compile("[a-z]+[0-9]*|\\d+(?:\\.\\d+)?");
    private static final Pattern Q_ARTICLE = Pattern.compile("第?(\\d{1,3}|[零一二三四五六七八九十百]+)条");
    private static final Pattern Q_NUMBER = Pattern.compile("(?<![\\d.])(\\d{1,2}(?:\\.\\d{1,2}){2,4})(?![\\d.])");
    private static final Map<String, String> ALIAS = new LinkedHashMap<>();
    private static final Pattern QUESTION = Pattern.compile(
            "什么意思|是什么|什么|怎么办|怎么|如何|要不要|能不能|会不会|是不是|是否|应该|有哪些|哪些|哪里|多长时间|多久|多大|多少|吗|呢|[？?]");

    static {
        ALIAS.put("防突细则", "FT2019");
        ALIAS.put("突出细则", "FT2019");
        ALIAS.put("防灭火细则", "FMH2021");
        ALIAS.put("安全规程", "GZ2025");
        ALIAS.put("规程", "GZ2025");
        ALIAS.put("6201", "AQ6201P");
        ALIAS.put("1029", "AQ1029");
    }

    private final Mode mode;
    private final Options opt;
    private final boolean unigrams;
    private final List<Doc> docs;
    private final Map<String, String> concept = new HashMap<>();
    private final Map<String, Set<String>> surfaces = new HashMap<>();
    private final int maxTerm;
    private final Map<String, Doc> byId = new HashMap<>();
    private final Map<String, Integer> df = new HashMap<>();
    /** 整条的词频与长度。 */
    private final List<Map<String, Double>> docTf = new ArrayList<>();
    private final double[] docLen;
    private final double avgDocLen;
    /** 段落子块（只为多段落的条款建立）：所属条款下标、正文、词频与长度。 */
    private final List<Integer> parent = new ArrayList<>();
    private final List<String> unitText = new ArrayList<>();
    private final List<Map<String, Double>> unitTf = new ArrayList<>();
    private final List<Double> unitLen = new ArrayList<>();
    private final double avgUnitLen;
    private final Map<Integer, List<Integer>> children = new HashMap<>();

    public TextIndex(List<Doc> docs, List<List<String>> dictionary, Mode mode) {
        this(docs, dictionary, mode, Options.DEFAULT);
    }

    /**
     * @param dictionary 领域词表：每组第一个为规范词，其余为同义词（DICT 及以上模式归一到规范词）
     */
    public TextIndex(List<Doc> docs, List<List<String>> dictionary, Mode mode, Options opt) {
        this.mode = mode;
        this.opt = opt;
        this.unigrams = mode.ordinal() >= Mode.BIGRAM_UNI.ordinal() && opt.unigramWeight() > 0;
        this.docs = List.copyOf(docs);
        int mx = 1;
        for (List<String> g : dictionary) {
            String head = norm(g.get(0));
            for (String w : g) {
                String n = norm(w);
                String to = mode.ordinal() >= Mode.DICT.ordinal() ? head : n;
                concept.putIfAbsent(n, to);
                surfaces.computeIfAbsent(to, k -> new LinkedHashSet<>()).add(n);
                mx = Math.max(mx, n.length());
            }
        }
        maxTerm = mx;
        docLen = new double[docs.size()];
        double sum = 0;
        double usum = 0;
        for (int i = 0; i < docs.size(); i++) {
            Doc d = docs.get(i);
            byId.put(d.id(), d);
            List<String> head = tokens(d.head());
            Map<String, Double> m = new HashMap<>();
            docLen[i] = count(m, tokens(d.text()), head);
            m.keySet().forEach(t -> df.merge(t, 1, Integer::sum));
            docTf.add(m);
            sum += docLen[i];
            List<String> parts = mode.ordinal() >= Mode.PARENT_CHILD.ordinal() ? paragraphs(d.text()) : List.of();
            if (parts.size() > 1) {
                for (String part : parts) {
                    Map<String, Double> um = new HashMap<>();
                    double l = count(um, tokens(part), head);
                    children.computeIfAbsent(i, k -> new ArrayList<>()).add(unitText.size());
                    parent.add(i);
                    unitText.add(part);
                    unitTf.add(um);
                    unitLen.add(l);
                    usum += l;
                }
            }
        }
        avgDocLen = docs.isEmpty() ? 1 : sum / docs.size();
        avgUnitLen = unitText.isEmpty() ? 1 : usum / unitText.size();
    }

    /** 正文记号计 1，标题路径记号计 2；返回加权长度。 */
    private static double count(Map<String, Double> m, List<String> body, List<String> head) {
        double l = 0;
        for (String t : body) {
            m.merge(t, 1.0, Double::sum);
            l++;
        }
        for (String t : head) {
            m.merge(t, 2.0, Double::sum);
            l += 2;
        }
        return l;
    }

    public Doc doc(String id) {
        return byId.get(id);
    }

    public Mode mode() {
        return mode;
    }

    public Options options() {
        return opt;
    }

    private double bm25(Map<String, Double> qw, Map<String, Double> tf, double len, double avg) {
        double s = 0;
        for (Map.Entry<String, Double> e : qw.entrySet()) {
            Double f = tf.get(e.getKey());
            if (f != null) {
                s += e.getValue() * idf(e.getKey()) * f * (K1 + 1) / (f + K1 * (1 - B + B * len / avg));
            }
        }
        return s;
    }

    /**
     * 检索。
     *
     * @param types  只返回这些类型（null 为全部）
     * @param source 只返回该出处（null 为全部）
     */
    public Result search(String query, int k, Set<String> types, String source) {
        String q = norm(query);
        String content = mode == Mode.FULL ? QUESTION.matcher(q).replaceAll(" ") : q;
        Map<String, Double> qw = new LinkedHashMap<>();
        for (String t : tokens(content)) {
            qw.merge(t, t.startsWith("§") ? 1.5 : t.startsWith(UNI) ? opt.unigramWeight() : 1.0, Math::max);
        }
        double totalIdf = 0;
        for (Map.Entry<String, Double> e : qw.entrySet()) {
            if (!e.getKey().startsWith(UNI)) {
                totalIdf += idf(e.getKey()) * e.getValue();
            }
        }
        List<Hit> hits = new ArrayList<>();
        Map<String, String> snippetText = new HashMap<>();
        for (int i = 0; i < docs.size(); i++) {
            Doc d = docs.get(i);
            if ((types != null && !types.contains(d.type())) || (source != null && !source.equals(d.source()))) {
                continue;
            }
            Map<String, Double> m = docTf.get(i);
            double s = bm25(qw, m, docLen[i], avgDocLen);
            if (s <= 0) {
                continue;
            }
            String snipText = d.text();
            List<Integer> ch = children.get(i);
            if (ch != null) {
                double bestChild = -1;
                for (int u : ch) {
                    double cs = bm25(qw, unitTf.get(u), unitLen.get(u), avgUnitLen);
                    if (cs > bestChild) {
                        bestChild = cs;
                        snipText = unitText.get(u);
                    }
                }
                s = opt.parentBlend() * s + (1 - opt.parentBlend()) * bestChild;
            }
            double cov = 0;
            for (Map.Entry<String, Double> e : qw.entrySet()) {
                if (!e.getKey().startsWith(UNI) && m.containsKey(e.getKey())) {
                    cov += idf(e.getKey()) * e.getValue();
                }
            }
            hits.add(new Hit(d, s, totalIdf == 0 ? 0 : cov / totalIdf, false, null, null));
            snippetText.put(d.id(), snipText);
        }
        hits.sort(Comparator.comparingDouble(Hit::score).reversed());
        List<Hit> exact = mode == Mode.FULL ? locate(q, types, source) : List.of();
        List<Hit> out = new ArrayList<>();
        double top = hits.isEmpty() ? 1 : hits.get(0).score();
        for (Hit h : exact) {
            out.add(new Hit(h.doc(), top + 1, 1, true, null, null));
        }
        for (Hit h : hits) {
            if (out.size() >= k) {
                break;
            }
            if (exact.stream().noneMatch(x -> x.doc().id().equals(h.doc().id()))) {
                out.add(h);
            }
        }
        List<Hit> withSnip = new ArrayList<>();
        Set<String> marks = markTerms(content);
        for (Hit h : out.subList(0, Math.min(k, out.size()))) {
            withSnip.add(snippet(h, marks, snippetText.getOrDefault(h.doc().id(), h.doc().text())));
        }
        boolean grounded = !withSnip.isEmpty() && (mode != Mode.FULL || withSnip.get(0).exact()
                || withSnip.get(0).coverage() >= opt.minCoverage());
        String note = withSnip.isEmpty() ? "没有命中任何内容" : grounded ? ""
                : String.format("依据不足：第一名只覆盖查询信息量的 %.0f%%，知识库中可能没有直接条款，以下结果仅供参考", withSnip.get(0).coverage() * 100);
        return new Result(query, withSnip, grounded, note);
    }

    /** 条号定位：查询里有“规程第193条”“防突细则第50条”“5.7.17”等写法时直接返回该条。 */
    private List<Hit> locate(String q, Set<String> types, String source) {
        if (types != null && !types.contains("条款")) {
            return List.of();
        }
        String src = source;
        if (src == null) {
            for (Map.Entry<String, String> e : ALIAS.entrySet()) {
                if (q.contains(e.getKey())) {
                    src = e.getValue();
                    break;
                }
            }
        }
        List<Hit> out = new ArrayList<>();
        Matcher a = Q_ARTICLE.matcher(q);
        while (a.find()) {
            String g = a.group(1);
            int n = Character.isDigit(g.charAt(0)) ? Integer.parseInt(g) : ClauseCorpus.cnNumber(g);
            for (String s : src == null ? List.of("GZ2025", "FT2019", "FMH2021") : List.of(src)) {
                Doc d = byId.get(s + "#" + n);
                if (d != null) {
                    out.add(new Hit(d, 0, 1, true, null, null));
                    break;
                }
            }
        }
        Matcher m = Q_NUMBER.matcher(q);
        while (m.find()) {
            for (String s : src == null ? List.of("AQ6201P", "AQ1029") : List.of(src)) {
                Doc d = byId.get(s + "#" + m.group(1));
                if (d != null) {
                    out.add(new Hit(d, 0, 1, true, null, null));
                    break;
                }
            }
        }
        return out;
    }

    /** 父子分段：按换行切成段落，过短的段落（如“（一）…”前的引导句）并入下一段。 */
    private static List<String> paragraphs(String text) {
        List<String> out = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        for (String p : text.split("\n")) {
            sb.append(sb.isEmpty() ? "" : "\n").append(p);
            if (sb.length() >= 30) {
                out.add(sb.toString());
                sb.setLength(0);
            }
        }
        if (!sb.isEmpty()) {
            if (out.isEmpty()) {
                out.add(sb.toString());
            } else {
                out.set(out.size() - 1, out.get(out.size() - 1) + "\n" + sb);
            }
        }
        return out;
    }

    private double idf(String t) {
        int n = df.getOrDefault(t, 0);
        return Math.log(1 + (docs.size() - n + 0.5) / (n + 0.5));
    }

    /** 切分记号：中文二元组（或单字）、ASCII 词与数字，以及领域词表中的整词（前缀 §）。 */
    List<String> tokens(String raw) {
        String s = norm(raw);
        List<String> out = new ArrayList<>();
        Matcher am = ASCII.matcher(s);
        while (am.find()) {
            out.add(am.group());
        }
        int i = 0;
        while (i < s.length()) {
            if (!cjk(s.charAt(i))) {
                i++;
                continue;
            }
            int j = i;
            while (j < s.length() && cjk(s.charAt(j))) {
                j++;
            }
            if (mode == Mode.UNIGRAM || j - i == 1) {
                for (int x = i; x < j; x++) {
                    out.add(String.valueOf(s.charAt(x)));
                }
            } else {
                for (int x = i; x + 1 < j; x++) {
                    out.add(s.substring(x, x + 2));
                }
                if (unigrams) {
                    for (int x = i; x < j; x++) {
                        out.add(UNI + s.charAt(x));
                    }
                }
            }
            i = j;
        }
        if (mode.ordinal() >= Mode.DICT.ordinal()) {
            for (int x = 0; x < s.length(); x++) {
                for (int l = Math.min(maxTerm, s.length() - x); l >= 2; l--) {
                    String c = concept.get(s.substring(x, x + l));
                    if (c != null) {
                        out.add("§" + c);
                        x += l - 1;
                        break;
                    }
                }
            }
        }
        return out;
    }

    /** 界面高亮全文用：查询中需要标出的字面词（已去掉问句词，含同义写法）。 */
    public Set<String> highlightTerms(String query) {
        String q = norm(query);
        return markTerms(mode == Mode.FULL ? QUESTION.matcher(q).replaceAll(" ") : q);
    }

    /** 摘要高亮用的字面词：查询里的中文片段（≥2 字）、ASCII 词和领域词的所有同义写法。 */
    private Set<String> markTerms(String q) {
        Set<String> out = new HashSet<>();
        for (String t : tokens(q)) {
            if (t.startsWith(UNI)) {
                continue;
            }
            if (t.startsWith("§")) {
                out.addAll(surfaces.getOrDefault(t.substring(1), Set.of(t.substring(1))));
            } else if (t.length() >= 2 || !cjk(t.charAt(0))) {
                out.add(t);
            }
        }
        return out;
    }

    private Hit snippet(Hit h, Set<String> terms, String text) {
        String low = norm(text);
        List<int[]> spans = new ArrayList<>();
        for (String t : terms) {
            int p = low.indexOf(t);
            while (p >= 0) {
                spans.add(new int[]{p, p + t.length()});
                p = low.indexOf(t, p + 1);
            }
        }
        spans.sort(Comparator.comparingInt(x -> x[0]));
        int bestStart = 0;
        int best = -1;
        for (int[] sp : spans) {
            int ws = Math.max(0, sp[0] - 12);
            int cnt = 0;
            for (int[] o : spans) {
                if (o[0] >= ws && o[1] <= ws + SNIPPET) {
                    cnt++;
                }
            }
            if (cnt > best) {
                best = cnt;
                bestStart = ws;
            }
        }
        int ws = bestStart;
        int we = Math.min(text.length(), ws + SNIPPET);
        String prefix = ws > 0 ? "…" : "";
        String snip = prefix + text.substring(ws, we).replace('\n', ' ') + (we < text.length() ? "…" : "");
        List<int[]> marks = new ArrayList<>();
        int lastEnd = -1;
        for (int[] sp : spans) {
            if (sp[0] >= ws && sp[1] <= we && sp[0] >= lastEnd) {
                marks.add(new int[]{sp[0] - ws + prefix.length(), sp[1] - ws + prefix.length()});
                lastEnd = sp[1];
            }
        }
        return new Hit(h.doc(), h.score(), h.coverage(), h.exact(), snip, marks);
    }

    private static boolean cjk(char c) {
        return Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN;
    }

    /** 全角 ASCII 转半角、转小写；逐字映射，长度不变（摘要高亮的下标依赖这一点）。 */
    public static String norm(String s) {
        if (s == null) {
            return "";
        }
        char[] c = s.toCharArray();
        for (int i = 0; i < c.length; i++) {
            if (c[i] >= '\uFF01' && c[i] <= '\uFF5E') {
                c[i] = (char) (c[i] - 0xFEE0);
            } else if (c[i] == '\u3000') {
                c[i] = ' ';
            }
            c[i] = Character.toLowerCase(c[i]);
        }
        return new String(c);
    }
}
