package cn.edu.cumt.kjeval.kj.kb;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 条款级文本知识库：把规程、细则、标准和通知的原文副本按条款切分，每一块带出处、条号、标题路径和核实级别。
 * <p>按法规文本的层级切分（编/章/节/条逐级识别、块内带完整标题路径、只输出叶子块）；
 * 款、项（“（一）”“a)”）不单独成块，而是作为条内锚点，引用时可以定位到具体的项（父子分段：按条召回、按项高亮）。
 */
public final class ClauseCorpus {
    /** 一个条款块。 */
    public record Clause(String id, String source, String key, String label, String title, List<String> path,
                         String text) {
        /** 显示用的引用格式，如“《煤矿安全规程》（2025年版）第193条”。 */
        public String cite(String sourceTitle) {
            return sourceTitle + " " + label + (title.isEmpty() ? "" : " " + title);
        }

        /** 条内某一项（如“（七）”或“e)”）的文字；找不到时返回空串。 */
        public String item(String sub) {
            if (sub == null || sub.isEmpty()) {
                return "";
            }
            for (String line : text.split("\n")) {
                String t = line.strip();
                if (t.startsWith(sub) || t.startsWith(sub.replace('）', ')').replace('（', '('))) {
                    return t;
                }
            }
            return "";
        }
    }

    /** 引用解析结果：条款编号与条内项（可空）。 */
    public record Cite(String clauseId, String sub) {
    }

    private static final String CN = "零〇一二两三四五六七八九十百千";
    private static final Pattern HEAD = Pattern.compile("^第([" + CN + "]+)(编|章|节)\\s*(.{0,30})$");
    private static final Pattern ARTICLE = Pattern.compile("^第([" + CN + "]+)条\\s*(.*)$");
    private static final Pattern NUMBERED = Pattern.compile("^(\\d{1,2}(?:\\.\\d{1,2}){1,4})\\s*(.*)$");
    private static final Pattern TOP = Pattern.compile("^(\\d{1,2}|附录[A-Z])\\s+([^\\d\\s][^。]{0,24})$");
    private static final Pattern ITEM = Pattern.compile("^([一二三四五六七八九十]+)、\\s*(.*)$");
    private static final Pattern ENUM = Pattern.compile("^(（[一二三四五六七八九十]+）|[a-z][)）]|\\d+[.、](?!\\d))");
    private static final Pattern APPENDIX = Pattern.compile("^附\\s?录(\\s|[A-Z]|$)");
    private static final Pattern NOISE = Pattern.compile("^(=====PAGE \\d+=====|\\d{1,3})$");
    private static final Pattern REF_ARTICLE = Pattern.compile("第(\\d+|[" + CN + "]+)条((?:（[一二三四五六七八九十]+）)?)");
    private static final Pattern REF_NUMBER = Pattern.compile("(\\d{1,2}(?:\\.\\d{1,2}){1,4})\\s*([a-z])?");
    private static final Pattern REF_TABLE = Pattern.compile("表(\\d+)");
    private static final Pattern REF_ITEM = Pattern.compile("第([一二三四五六七八九十]+)部分");

    private final Map<String, Clause> clauses = new LinkedHashMap<>();
    private final Map<String, String> schemes = new LinkedHashMap<>();
    private final Map<String, String> digests = new LinkedHashMap<>();

    private ClauseCorpus() {
    }

    /** 按 kb/corpus.yaml 加载并切分；出处必须在出处库中。 */
    static ClauseCorpus load(List<KbModel.CorpusDoc> docs, Map<String, KbModel.Source> sources) {
        ClauseCorpus c = new ClauseCorpus();
        for (KbModel.CorpusDoc d : docs) {
            if (!sources.containsKey(d.source())) {
                throw new IllegalArgumentException("语料 " + d.file() + " 的出处 " + d.source() + " 不在出处库中");
            }
            String raw = resource("kb/corpus/" + d.file());
            c.digests.put(d.file(), sha256(raw));
            if (!d.scheme().equals("block")) {
                c.schemes.putIfAbsent(d.source(), d.scheme());
            }
            List<String> lines = body(raw, d);
            List<Clause> out = switch (d.scheme()) {
                case "article" -> articles(d.source(), lines);
                case "numbered" -> numbered(d.source(), lines);
                case "item" -> items(d.source(), lines);
                case "block" -> blocks(d.source(), lines);
                default -> throw new IllegalArgumentException("语料 " + d.file() + "：未知的切分方式 " + d.scheme());
            };
            if (out.isEmpty()) {
                throw new IllegalArgumentException("语料 " + d.file() + " 没有切出任何条款，检查 start/end 标记");
            }
            out.forEach(x -> c.clauses.put(x.id(), x));
        }
        return c;
    }

    public List<Clause> all() {
        return List.copyOf(clauses.values());
    }

    public Clause get(String id) {
        return clauses.get(id);
    }

    /** 各语料文件的摘要（SHA-256），用于发现原文副本被改动。 */
    public Map<String, String> digests() {
        return Map.copyOf(digests);
    }

    public boolean covers(String source) {
        return schemes.containsKey(source);
    }

    public long count(String source) {
        return clauses.values().stream().filter(c -> c.source().equals(source)).count();
    }

    /**
     * 把规则或预案里的条款写法解析成条款块编号，例如 GZ2025 的“第183条（七）、第184条”、AQ6201P 的“5.5.2.2 e）”、
     * N2021A 的“第五部分”。条号不存在时向上取父条款（5.5.2.4 → 5.5.2），仍找不到则返回空表。
     */
    public List<Cite> resolve(String source, String clause) {
        List<Cite> out = new ArrayList<>();
        String scheme = schemes.get(source);
        if (scheme == null || clause == null) {
            return out;
        }
        switch (scheme) {
            case "article" -> {
                Matcher m = REF_ARTICLE.matcher(clause);
                while (m.find()) {
                    int n = m.group(1).chars().allMatch(Character::isDigit) ? Integer.parseInt(m.group(1)) : cnNumber(m.group(1));
                    add(out, source + "#" + n, m.group(2));
                }
                Matcher t = REF_TABLE.matcher(clause);
                while (t.find()) {
                    for (Clause x : clauses.values()) {
                        if (x.source().equals(source) && x.key().endsWith("-表" + t.group(1))) {
                            add(out, x.id(), "");
                        }
                    }
                }
            }
            case "numbered" -> {
                Matcher m = REF_NUMBER.matcher(clause);
                while (m.find()) {
                    String key = m.group(1);
                    while (!clauses.containsKey(source + "#" + key) && key.contains(".")) {
                        key = key.substring(0, key.lastIndexOf('.'));
                    }
                    add(out, source + "#" + key, m.group(2) == null || !key.equals(m.group(1)) ? "" : m.group(2) + ")");
                }
            }
            default -> {
                Matcher m = REF_ITEM.matcher(clause);
                while (m.find()) {
                    add(out, source + "#" + cnNumber(m.group(1)), "");
                }
            }
        }
        return out;
    }

    private void add(List<Cite> out, String id, String sub) {
        if (clauses.containsKey(id) && out.stream().noneMatch(c -> c.clauseId().equals(id))) {
            out.add(new Cite(id, sub == null ? "" : sub));
        }
    }

    // ---------------------------------------------------------------- 切分

    private static List<String> body(String raw, KbModel.CorpusDoc d) {
        String t = raw.replace("﻿", "").replace('　', ' ').replace(' ', ' ');
        if (d.start() != null) {
            int from = -1;
            int need = d.startOccurrence() == null ? 1 : d.startOccurrence();
            for (int i = 0; i < need; i++) {
                from = t.indexOf(d.start(), from + 1);
                if (from < 0) {
                    throw new IllegalArgumentException("语料 " + d.file() + " 中找不到起始标记“" + d.start() + "”");
                }
            }
            t = t.substring(from);
            if (d.scheme().equals("item") || d.start().startsWith("字体")) {
                int nl = t.indexOf('\n');
                t = nl < 0 ? "" : t.substring(nl + 1);
            }
        }
        if (d.end() != null) {
            int to = t.indexOf(d.end());
            if (to >= 0) {
                t = t.substring(0, to);
            }
        }
        List<String> lines = new ArrayList<>();
        for (String line : t.split("\r?\n")) {
            String s = line.strip().replaceAll("\\s{2,}", " ");
            if (!s.isEmpty() && !NOISE.matcher(s).matches()) {
                lines.add(s);
            }
        }
        return lines;
    }

    /** 拼接同一条款内的行：上一行以句末标点结束或下一行是项目编号时换行，否则直接相连（PDF 转录的断行）。 */
    private static void append(StringBuilder sb, String line) {
        if (sb.isEmpty()) {
            sb.append(line);
            return;
        }
        char last = sb.charAt(sb.length() - 1);
        boolean br = "。：；！？:;".indexOf(last) >= 0 || ENUM.matcher(line).find();
        sb.append(br ? "\n" : "").append(line);
    }

    private static List<Clause> articles(String src, List<String> lines) {
        List<Clause> out = new ArrayList<>();
        String[] path = new String[3];
        int prev = 0;
        String key = null;
        List<String> curPath = List.of();
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            Matcher h = HEAD.matcher(line);
            if (h.matches() && !line.contains("。")) {
                int lv = switch (h.group(2)) {
                    case "编" -> 0;
                    case "章" -> 1;
                    default -> 2;
                };
                path[lv] = line.replaceAll("\\s+", " ");
                for (int i = lv + 1; i < 3; i++) {
                    path[i] = null;
                }
                continue;
            }
            if (line.replace(" ", "").equals("附则")) {
                path[0] = "附则";
                path[1] = null;
                path[2] = null;
                continue;
            }
            if (APPENDIX.matcher(line).find() && key != null && !key.startsWith("附录")) {
                flush(out, src, key, "第" + key + "条", "", curPath, sb);
                appendix(out, src, lines.subList(lines.indexOf(line), lines.size()));
                return out;
            }
            Matcher a = ARTICLE.matcher(line);
            if (a.matches()) {
                int n = cnNumber(a.group(1));
                if (n == prev + 1) {
                    flush(out, src, key, "第" + key + "条", "", curPath, sb);
                    prev = n;
                    key = String.valueOf(n);
                    List<String> p = new ArrayList<>();
                    for (String x : path) {
                        if (x != null) {
                            p.add(x);
                        }
                    }
                    curPath = List.copyOf(p);
                    sb.setLength(0);
                    sb.append(a.group(2).strip());
                    continue;
                }
            }
            if (key != null) {
                append(sb, line);
            }
        }
        flush(out, src, key, "第" + key + "条", "", curPath, sb);
        return out;
    }

    /** 附录：名词解释逐条成块（每行“术语 释义”），其余附录整体一块。 */
    private static void appendix(List<Clause> out, String src, List<String> lines) {
        String title = lines.get(0).replaceAll("\\s+", " ");
        if (title.contains("名词解释")) {
            int n = 0;
            for (String line : lines.subList(1, lines.size())) {
                int sp = line.indexOf(' ');
                if (sp > 0 && sp <= 16) {
                    n++;
                    out.add(new Clause(src + "#附录-" + n, src, "附录-" + n, "附录", line.substring(0, sp), List.of(title),
                            line.substring(sp + 1).strip()));
                }
            }
            return;
        }
        StringBuilder sb = new StringBuilder();
        lines.subList(1, lines.size()).forEach(l -> append(sb, l));
        if (!sb.isEmpty()) {
            out.add(new Clause(src + "#附录", src, "附录", "附录", title, List.of(), sb.toString().strip()));
        }
    }

    /** 人工转录块（如表19原图）：以“## 编号 | 标签 | 标题”开头，其后为正文。 */
    private static List<Clause> blocks(String src, List<String> lines) {
        List<Clause> out = new ArrayList<>();
        String[] head = null;
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            if (line.startsWith("## ")) {
                if (head != null) {
                    out.add(new Clause(src + "#" + head[0], src, head[0], head[1], head[2], List.of(), sb.toString().strip()));
                }
                head = Arrays.stream(line.substring(3).split("\\|")).map(String::strip).toArray(String[]::new);
                sb.setLength(0);
            } else if (head != null) {
                sb.append(sb.isEmpty() ? "" : "\n").append(line);
            }
        }
        if (head != null) {
            out.add(new Clause(src + "#" + head[0], src, head[0], head[1], head[2], List.of(), sb.toString().strip()));
        }
        return out;
    }

    private static List<Clause> numbered(String src, List<String> lines) {
        Map<String, Clause> out = new LinkedHashMap<>();
        String top = null;
        String key = null;
        String title = "";
        List<String> curPath = List.of();
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            Matcher t = TOP.matcher(line);
            if (t.matches() && (t.group(1).startsWith("附录") || Integer.parseInt(t.group(1)) <= 12)) {
                String name = t.group(1) + " " + t.group(2).strip();
                if (!name.equals(top)) {
                    putNumbered(out, src, key, title, curPath, sb);
                    key = null;
                    top = name;
                }
                continue;
            }
            Matcher m = NUMBERED.matcher(line);
            if (m.matches() && !m.group(2).matches("^[%‰a-zA-Z℃].*") && !m.group(2).isEmpty()) {
                putNumbered(out, src, key, title, curPath, sb);
                key = m.group(1);
                String rest = m.group(2).strip();
                boolean isTitle = rest.length() <= 24 && !rest.matches(".*[。，；：].*");
                title = isTitle ? rest : "";
                curPath = top == null ? List.of() : List.of(top);
                sb.setLength(0);
                if (!isTitle) {
                    sb.append(rest);
                }
                continue;
            }
            if (key != null) {
                append(sb, line);
            }
        }
        putNumbered(out, src, key, title, curPath, sb);
        return new ArrayList<>(out.values());
    }

    /** 同一条号出现多次（目录、页眉重复）时保留正文更长的那一块。 */
    private static void putNumbered(Map<String, Clause> out, String src, String key, String title, List<String> path,
                                    StringBuilder sb) {
        if (key == null) {
            return;
        }
        String text = sb.toString().strip();
        if (text.isEmpty() && title.isEmpty()) {
            return;
        }
        Clause c = new Clause(src + "#" + key, src, key, key, title, path, text);
        Clause old = out.get(c.id());
        if (old == null || old.text().length() < text.length()) {
            out.put(c.id(), c);
        }
    }

    private static List<Clause> items(String src, List<String> lines) {
        List<Clause> out = new ArrayList<>();
        String key = "0";
        String title = "";
        int prev = 0;
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            Matcher m = ITEM.matcher(line);
            if (m.matches() && cnNumber(m.group(1)) == prev + 1) {
                flushItem(out, src, key, title, sb);
                prev = cnNumber(m.group(1));
                key = String.valueOf(prev);
                String rest = m.group(2).strip();
                int dot = rest.indexOf('。');
                if (dot < 0 && rest.length() <= 30) {
                    title = rest;
                    sb.setLength(0);
                } else if (dot > 0 && dot <= 40) {
                    title = rest.substring(0, dot);
                    sb.setLength(0);
                    sb.append(rest);
                } else {
                    title = "";
                    sb.setLength(0);
                    sb.append(rest);
                }
                continue;
            }
            append(sb, line);
        }
        flushItem(out, src, key, title, sb);
        return out;
    }

    private static void flushItem(List<Clause> out, String src, String key, String title, StringBuilder sb) {
        String text = sb.toString().strip();
        if (text.isEmpty()) {
            return;
        }
        String label = key.equals("0") ? "导语" : "第" + toCn(Integer.parseInt(key)) + "部分";
        out.add(new Clause(src + "#" + key, src, key, label, title, List.of(), text));
    }

    private static void flush(List<Clause> out, String src, String key, String label, String title, List<String> path,
                              StringBuilder sb) {
        if (key != null && !sb.isEmpty()) {
            out.add(new Clause(src + "#" + key, src, key, label, title, path, sb.toString().strip()));
        }
    }

    // ---------------------------------------------------------------- 工具

    /** 中文数字转整数（支持到千位，如“七百零一”“一百八十三”“十二”）。 */
    static int cnNumber(String s) {
        int total = 0;
        int digit = 0;
        for (char ch : s.toCharArray()) {
            int d = ch == '〇' ? 0 : ch == '两' ? 2 : "零一二三四五六七八九".indexOf(ch);
            if (d >= 0) {
                digit = d;
                continue;
            }
            int unit = switch (ch) {
                case '十' -> 10;
                case '百' -> 100;
                case '千' -> 1000;
                default -> throw new IllegalArgumentException("不是中文数字：" + s);
            };
            total += (digit == 0 ? 1 : digit) * unit;
            digit = 0;
        }
        return total + digit;
    }

    static String toCn(int n) {
        String d = "零一二三四五六七八九";
        if (n < 10) {
            return String.valueOf(d.charAt(n));
        }
        if (n < 20) {
            return "十" + (n % 10 == 0 ? "" : d.charAt(n % 10));
        }
        return d.charAt(n / 10) + "十" + (n % 10 == 0 ? "" : String.valueOf(d.charAt(n % 10)));
    }

    private static String resource(String path) {
        try (InputStream in = ClauseCorpus.class.getClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalArgumentException("类路径中没有 " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(path + "：" + e.getMessage(), e);
        }
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
