package cn.edu.cumt.kjeval.eval.kb;

import cn.edu.cumt.kjeval.common.Args;
import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.kj.kb.KbEngine;
import cn.edu.cumt.kjeval.kj.kb.KnowledgeBase;
import cn.edu.cumt.kjeval.kj.model.DemoMine;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.protocol.Status;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 知识库回测：用完整的 Methane 公开数据集（1 秒一条、约 106 天）按演示矿井的测点映射回放，
 * 用与中心站相同的规则引擎计算全部告警，统计每条规则的触发频次与 ISA-18.2 报警管理 KPI：
 * 每天告警数、抖动（清除后 60s 内再次触发）、瞬现（持续不足 5s）、每 10 分钟告警数、报警洪水时段占比、前 10 名贡献、级别分布。
 * 数据集中没有的量（一氧化碳、局部通风机开停）按“无数据”或“运转”处理，相关规则不参与回测，结果中注明。
 * 用法：KbBacktest --data methane_data.zip [--out 结果.json] [--limit 行数]
 */
public final class KbBacktest {
    /** 一条规则的回测统计。 */
    public record RuleStat(String ruleId, String name, String status, long alerts, double perDay, long chattering,
                           long fleeting, double activeHours, Map<String, Long> byMaxLevel, long annotated, String note,
                           List<String> examples) {
    }

    /** 回测报告。 */
    public record Report(String data, String period, double days, long rows, List<RuleStat> rules, long totalAlerts,
                         double alertsPer10MinAvg, long alertsPer10MinMax, double floodPercent, double top10Percent,
                         Map<String, Long> levelShare, String peakWindow, Map<String, Long> peakRules, List<String> method) {
    }

    private record Live(String rule, String level, long start) {
    }

    private KbBacktest() {
    }

    public static void main(String[] args) throws Exception {
        Args a = Args.parse(args);
        Path data = Path.of(a.get("data", System.getProperty("user.home") + "/Data/datasets/mine-methane-poland/methane_data.zip"));
        long limit = a.num("limit", Long.MAX_VALUE);
        KnowledgeBase kb = KnowledgeBase.load();
        MineConfig mine = DemoMine.create("dev");
        KbEngine engine = new KbEngine(kb, mine);

        Map<String, long[]> counts = new LinkedHashMap<>();
        Map<String, Map<String, Long>> maxLevels = new HashMap<>();
        Map<String, Long> annotated = new HashMap<>();
        Map<String, Long> lastClear = new HashMap<>();
        Map<String, Live> live = new HashMap<>();
        Map<String, String> maxOf = new HashMap<>();
        Map<String, List<String>> examples = new HashMap<>();
        Map<String, String> firstEvidence = new HashMap<>();
        TreeMap<Long, Long> per10 = new TreeMap<>();
        Map<Long, Map<String, Long>> per10Rules = new HashMap<>();
        kb.rules().forEach(r -> counts.put(r.id(), new long[4]));
        engine.addListener(t -> {
            String key = t.ruleId() + "|" + t.binding();
            long[] c = counts.get(t.ruleId());
            if (t.to().equals(KbEngine.ANNOTATED)) {
                annotated.merge(t.ruleId(), 1L, Long::sum);
            }
            boolean real = !t.to().equals(KbEngine.NORMAL) && !t.to().equals(KbEngine.ANNOTATED);
            if (real && !live.containsKey(key)) {
                live.put(key, new Live(t.ruleId(), t.to(), t.t()));
                firstEvidence.put(key, t.binding() + "：" + t.evidence());
                maxOf.put(key, t.to());
                c[0]++;
                Long lc = lastClear.get(key);
                if (lc != null && t.t() - lc <= 60_000) {
                    c[1]++;
                }
                per10.merge(t.t() / 600_000, 1L, Long::sum);
                per10Rules.computeIfAbsent(t.t() / 600_000, k -> new TreeMap<>()).merge(t.ruleId(), 1L, Long::sum);
            } else if (real) {
                if (kb.rank(t.to()) > kb.rank(maxOf.get(key))) {
                    maxOf.put(key, t.to());
                }
            } else if (live.containsKey(key)) {
                Live l = live.remove(key);
                long dur = t.t() - l.start();
                if (dur < 5000) {
                    c[2]++;
                }
                c[3] += dur;
                lastClear.put(key, t.t());
                List<String> ex = examples.computeIfAbsent(t.ruleId(), k -> new ArrayList<>());
                if (ex.size() < 12) {
                    ex.add(LocalDateTime.ofEpochSecond(l.start() / 1000, 0, ZoneOffset.UTC) + " 持续 " + dur / 1000 + "s 最高 "
                            + maxOf.get(key) + "；" + firstEvidence.get(key));
                }
                maxLevels.computeIfAbsent(t.ruleId(), k -> new TreeMap<>()).merge(maxOf.remove(key), 1L, Long::sum);
            }
        });

        Map<Integer, int[]> cols = new HashMap<>();
        Map<Integer, double[]> cut = new HashMap<>();
        long rows = 0;
        long first = 0;
        long last = 0;
        try (InputStream raw = Files.newInputStream(data);
             ZipInputStream zip = data.toString().endsWith(".zip") ? new ZipInputStream(raw) : null) {
            InputStream in = raw;
            if (zip != null) {
                ZipEntry e;
                do {
                    e = zip.getNextEntry();
                } while (e != null && !e.getName().endsWith(".csv"));
                in = zip;
            }
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8), 1 << 20);
            String[] head = r.readLine().replace("\"", "").split(",");
            Map<String, Integer> idx = new HashMap<>();
            for (int i = 0; i < head.length; i++) {
                idx.put(head[i], i);
            }
            for (RegionConfig rc : mine.regions()) {
                int[] c = new int[rc.points().size()];
                double[] th = new double[c.length];
                for (int i = 0; i < c.length; i++) {
                    String src = rc.points().get(i).source();
                    c[i] = -1;
                    th[i] = Double.NaN;
                    if (src.startsWith("dataset:")) {
                        String expr = src.substring(8);
                        String col = expr.contains(">") ? expr.substring(0, expr.indexOf('>')) : expr;
                        c[i] = idx.getOrDefault(col, -1);
                        if (expr.contains(">")) {
                            th[i] = Double.parseDouble(expr.substring(expr.indexOf('>') + 1));
                        }
                    }
                }
                cols.put(rc.id(), c);
                cut.put(rc.id(), th);
            }
            String line;
            double[] vals = new double[head.length];
            while ((line = r.readLine()) != null && rows < limit) {
                split(line, vals);
                long t = LocalDateTime.of((int) vals[0], (int) vals[1], (int) vals[2], (int) vals[3], (int) vals[4],
                        (int) vals[5]).toInstant(ZoneOffset.UTC).toEpochMilli();
                if (rows == 0) {
                    first = t;
                }
                last = t;
                for (RegionConfig rc : mine.regions()) {
                    int[] c = cols.get(rc.id());
                    double[] th = cut.get(rc.id());
                    float[] v = new float[c.length];
                    byte[] st = new byte[c.length];
                    for (int i = 0; i < c.length; i++) {
                        PointConfig p = rc.points().get(i);
                        double x;
                        if (c[i] < 0) {
                            x = p.kind().name().equals("FAN") ? 1 : Double.NaN;
                        } else {
                            x = vals[c[i]];
                            if (!Double.isNaN(th[i])) {
                                x = x > th[i] ? 1 : 0;
                            }
                        }
                        int s = 0;
                        if (Double.isNaN(x)) {
                            s |= Status.SENSOR_FAULT;
                        } else if (x < p.kind().low() || x > p.kind().high()) {
                            s |= Status.OVER_RANGE | Status.SENSOR_FAULT;
                        }
                        v[i] = (float) x;
                        st[i] = (byte) s;
                    }
                    engine.onSample(rc.id(), t, v, st);
                }
                rows++;
                if (rows % 1_000_000 == 0) {
                    System.out.println("已回放 " + rows / 10000 + " 万行");
                }
            }
        }
        double days = (last - first) / 86_400_000.0;
        List<RuleStat> stats = new ArrayList<>();
        long total = 0;
        List<Long> perRule = new ArrayList<>();
        for (KnowledgeBase.CompiledRule cr : kb.rules()) {
            long[] c = counts.get(cr.id());
            total += c[0];
            perRule.add(c[0]);
            String note = engine.bindingsByRule().containsKey(cr.id()) ? ""
                    : "演示矿井中没有可绑定的测点（或数据集中没有该量），未参与回测";
            stats.add(new RuleStat(cr.id(), cr.rule().name(), cr.rule().status(), c[0], days == 0 ? 0 : c[0] / days, c[1], c[2],
                    c[3] / 3_600_000.0, maxLevels.getOrDefault(cr.id(), Map.of()), annotated.getOrDefault(cr.id(), 0L), note,
                    examples.getOrDefault(cr.id(), List.of())));
        }
        long buckets = Math.max(1, (long) Math.ceil(days * 144));
        long max10 = per10.values().stream().mapToLong(Long::longValue).max().orElse(0);
        long flood = per10.values().stream().filter(x -> x > 10).count();
        long peakKey = per10.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(0L);
        String peakWindow = LocalDateTime.ofEpochSecond(peakKey * 600, 0, ZoneOffset.UTC) + " 起 10 分钟";
        perRule.sort((x, y) -> Long.compare(y, x));
        long top = perRule.stream().limit(10).mapToLong(Long::longValue).sum();
        Map<String, Long> share = new TreeMap<>();
        stats.forEach(s -> s.byMaxLevel().forEach((k, v) -> share.merge(k, v, Long::sum)));
        String period = LocalDateTime.ofEpochSecond(first / 1000, 0, ZoneOffset.UTC) + " ～ "
                + LocalDateTime.ofEpochSecond(last / 1000, 0, ZoneOffset.UTC);
        Report rep = new Report(data.getFileName().toString(), period, days, rows, stats, total, (double) total / buckets, max10,
                100.0 * flood / buckets, total == 0 ? 0 : 100.0 * top / total, share, peakWindow,
                per10Rules.getOrDefault(peakKey, Map.of()), List.of(
                "测点映射同演示矿井：区域18 T0=MM263、T1=MM262、T2=MM256、FS1=AN422、KT1=AMP1_IR>50 等；区域19 T3=MM264、T4=MM261；区域20 T5=MM261",
                "门限按《煤矿安全规程》(2025)表19（不是数据来源矿井自己的 W/A 门限），因此“超限”次数反映的是按中国规程判定的结果",
                "数据集中没有一氧化碳和局扇开停：CO 视为无数据、局扇视为运转，相关规则不参与回测",
                "抖动：同一规则同一测点清除后 60s 内再次触发；瞬现：持续不足 5s；报警洪水：10 分钟内告警超过 10 条（ISA-18.2，据 Siemens 2021 白皮书转引）"));
        Path out = Path.of(a.get("out", "runtime/kb/backtest.json"));
        Files.createDirectories(out.toAbsolutePath().getParent());
        Files.writeString(out, Json.pretty(rep));
        System.out.println("告警最多的 10 分钟：" + peakWindow + " " + rep.peakRules());
        System.out.printf("回测完成：%d 行，%.1f 天，告警 %d 条（每 10 分钟平均 %.2f、最多 %d，洪水时段 %.2f%%）%n", rows, days, total,
                rep.alertsPer10MinAvg(), max10, rep.floodPercent());
        for (RuleStat s : stats) {
            System.out.printf("  %-11s %-12s 告警 %6d（%.2f/天）抖动 %5d 瞬现 %5d 累计 %.1fh 标注 %d %s %s%n", s.ruleId(), s.status(),
                    s.alerts(), s.perDay(), s.chattering(), s.fleeting(), s.activeHours(), s.annotated(), s.byMaxLevel(), s.note());
        }
        System.out.println("结果：" + out.toAbsolutePath());
    }

    /** 快速拆分一行 CSV（全为数值，无引号）。 */
    private static void split(String line, double[] out) {
        int k = 0;
        int start = 0;
        for (int i = 0; i <= line.length() && k < out.length; i++) {
            if (i == line.length() || line.charAt(i) == ',') {
                String s = line.substring(start, i);
                out[k++] = s.isEmpty() ? Double.NaN : Double.parseDouble(s);
                start = i + 1;
            }
        }
    }
}
