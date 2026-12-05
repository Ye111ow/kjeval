package cn.edu.cumt.kjeval.kj.center;

import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.RelayConfig;

import java.sql.SQLException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * 日（班）报表，列项按 AQ 6201—2019 第5.6.14条：
 * <ul>
 *   <li>analog：模拟量日（班）报表（5.6.14.1）；</li>
 *   <li>alarm：模拟量报警日（班）报表（5.6.14.2）；</li>
 *   <li>cut：模拟量断电日（班）报表（5.6.14.3）；</li>
 *   <li>feed：模拟量馈电异常日（班）报表（5.6.14.4）；</li>
 *   <li>fault：监控设备故障日（班）报表（5.6.14.8）；</li>
 *   <li>stats：模拟量统计值历史记录查询报表（5.6.14.9）。</li>
 * </ul>
 * 数据全部来自历史库；可导出 CSV 与可打印的 HTML。
 */
public final class Reports {
    /** 一张报表：表头、依据、统计时段、列名、行、说明。 */
    public record Report(String kind, String title, String basis, String period, String printedAt, List<String> columns,
                         List<List<String>> rows, List<String> notes) {
    }

    public static final Map<String, String> KINDS = new LinkedHashMap<>();

    static {
        KINDS.put("analog", "模拟量日（班）报表");
        KINDS.put("alarm", "模拟量报警日（班）报表");
        KINDS.put("cut", "模拟量断电日（班）报表");
        KINDS.put("feed", "模拟量馈电异常日（班）报表");
        KINDS.put("fault", "监控设备故障日（班）报表");
        KINDS.put("stats", "模拟量统计值历史记录查询报表");
    }

    private static final DateTimeFormatter T = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    private Reports() {
    }

    public static Report build(String kind, Historian h, MineConfig mine, long from, long to, String point) throws SQLException {
        Report r = build0(kind, h, mine, from, to, point);
        if (h.sealed() != null && List.of("alarm", "cut", "feed").contains(kind)) {
            // 报表上打印加密存档的链头：纸质报表成为系统之外的一份链头记录（AQ 6201—2019 第5.5.4.2条、第5.6.6条）
            SealedArchive.Head hd = h.sealed().head();
            List<String> notes = new ArrayList<>(r.notes());
            notes.add("关键记录加密存档：截至打印共 " + hd.seq() + " 条，链头 SHA-256 前 16 位 " + hd.shortHash() + "（公钥指纹 "
                    + h.sealed().fingerprint() + "）");
            r = new Report(r.kind(), r.title(), r.basis(), r.period(), r.printedAt(), r.columns(), r.rows(), notes);
        }
        return r;
    }

    private static Report build0(String kind, Historian h, MineConfig mine, long from, long to, String point) throws SQLException {
        return switch (kind) {
            case "analog" -> analog(h, mine, from, to);
            case "alarm" -> perRecord(h, mine, "alarm", List.of("001"), from, to, "5.6.14.2");
            case "cut" -> perRecord(h, mine, "cut", List.of("002"), from, to, "5.6.14.3");
            case "feed" -> perRecord(h, mine, "feed", List.of("003"), from, to, "5.6.14.4");
            case "fault" -> perRecord(h, mine, "fault", List.of("004", "006", "008"), from, to, "5.6.14.8");
            case "stats" -> stats(h, mine, from, to, point);
            default -> throw new IllegalArgumentException("未知报表类型：" + kind + "（可选 " + KINDS.keySet() + "）");
        };
    }

    private static String period(long from, long to) {
        return T.format(Instant.ofEpochMilli(from)) + " ～ " + T.format(Instant.ofEpochMilli(to));
    }

    private static String num(double v) {
        return Double.isNaN(v) || Double.isInfinite(v) ? "—" : String.format("%.2f", v);
    }

    private static String dur(long ms) {
        long s = Math.max(0, ms / 1000);
        return s >= 3600 ? String.format("%d时%02d分%02d秒", s / 3600, s / 60 % 60, s % 60)
                : s >= 60 ? String.format("%d分%02d秒", s / 60, s % 60) : s + "秒";
    }

    /** 记录在统计时段内的持续时间（截到时段边界）。 */
    private static long clipped(Historian.Rec r, long from, long to) {
        long s = Math.max(r.start(), from);
        long e = Math.min(r.end() == 0 ? to : r.end(), to);
        return Math.max(0, e - s);
    }

    private static boolean analog(PointConfig p) {
        return p.kind().valueType().equals("MN");
    }

    /** 模拟量日（班）报表（5.6.14.1）。 */
    static Report analog(Historian h, MineConfig mine, long from, long to) throws SQLException {
        List<Historian.Rec> all = h.records(List.of("001", "002", "003"), from, to);
        List<List<String>> rows = new ArrayList<>();
        for (RegionConfig rg : mine.regions()) {
            for (PointConfig p : rg.points()) {
                if (!analog(p)) {
                    continue;
                }
                double sum = 0;
                int n = 0;
                double max = Double.NaN;
                long maxT = 0;
                for (Historian.Stat s : h.stats(rg.id(), p.id(), from, to)) {
                    sum += s.avg() * s.n();
                    n += s.n();
                    if (Double.isNaN(max) || s.max() > max) {
                        max = s.max();
                        maxT = s.maxT();
                    }
                }
                Predicate<Historian.Rec> mine1 = r -> r.region() == rg.id() && r.target().equals(p.id()) && r.code().equals("001");
                Predicate<Historian.Rec> cut = r -> r.region() == rg.id() && r.code().equals("002") && p.cutRelays().contains(r.target());
                Predicate<Historian.Rec> feed = r -> r.region() == rg.id() && r.code().equals("003") && p.cutRelays().contains(r.target());
                var th = p.thresholds();
                rows.add(List.of(p.location() == null ? "" : p.location(), p.id() + " " + p.name(), p.kind().unit(),
                        th == null ? "—" : num(th.alarm()), th == null || th.cut() == null ? "—" : num(th.cut()),
                        th == null || th.restore() == null ? "—" : num(th.restore()), n == 0 ? "—" : num(sum / n),
                        Double.isNaN(max) ? "—" : num(max) + " " + HM.format(Instant.ofEpochMilli(maxT)),
                        String.valueOf(all.stream().filter(mine1).count()),
                        dur(all.stream().filter(mine1).mapToLong(r -> clipped(r, from, to)).sum()),
                        String.valueOf(all.stream().filter(cut).count()),
                        dur(all.stream().filter(cut).mapToLong(r -> clipped(r, from, to)).sum()),
                        String.valueOf(all.stream().filter(feed).count()),
                        dur(all.stream().filter(feed).mapToLong(r -> clipped(r, from, to)).sum())));
            }
        }
        return new Report("analog", KINDS.get("analog"), "AQ 6201—2019 第5.6.14.1条", period(from, to), T.format(Instant.now()),
                List.of("设置地点", "测点", "单位", "报警门限", "断电门限", "复电门限", "平均值", "最大值及时刻", "报警次数", "累计报警时间",
                        "断电次数", "累计断电时间", "馈电异常次数", "馈电异常累计时间"), rows,
                List.of("平均值、最大值由 5 分钟统计值（第5.7.14条）汇总；断电与馈电异常按测点关联的断电器统计"));
    }

    /** 按记录逐条列出的日报（报警、断电、馈电异常、设备故障）。 */
    private static Report perRecord(Historian h, MineConfig mine, String kind, List<String> codes, long from, long to, String clause)
            throws SQLException {
        List<Historian.Rec> recs = h.records(codes, from, to);
        List<List<String>> rows = new ArrayList<>();
        for (Historian.Rec r : recs) {
            RegionConfig rg = mine.regions().stream().filter(x -> x.id() == r.region()).findFirst().orElse(null);
            String place = "";
            String area = "";
            if (rg != null) {
                PointConfig p = rg.points().stream().filter(x -> x.id().equals(r.target())).findFirst().orElse(null);
                RelayConfig k = rg.relays().stream().filter(x -> x.id().equals(r.target())).findFirst().orElse(null);
                place = p != null && p.location() != null ? p.location() : rg.name();
                area = k == null ? "" : k.area();
            }
            String measure = r.measure() == null || r.measure().isEmpty() ? "未录入"
                    : r.measure() + "（" + r.handler() + " " + HM.format(Instant.ofEpochMilli(r.handledAt())) + "）";
            rows.add(List.of(place, r.target() + " " + r.name(), r.code() + " " + r.kind(),
                    HM.format(Instant.ofEpochMilli(r.start())), r.end() == 0 ? "未结束" : HM.format(Instant.ofEpochMilli(r.end())),
                    dur(clipped(r, from, to)), Double.isNaN(r.max()) ? "—" : num(r.max()) + " " + HM.format(Instant.ofEpochMilli(r.maxT())),
                    num(r.avg()), area, measure));
        }
        long total = recs.stream().mapToLong(r -> clipped(r, from, to)).sum();
        return new Report(kind, KINDS.get(kind), "AQ 6201—2019 第" + clause + "条", period(from, to), T.format(Instant.now()),
                List.of("设置地点", "对象", "类型", "开始时刻", "结束时刻", "持续时间", "期间最大值及时刻", "期间平均值", "断电区域", "措施及采取措施时刻"),
                rows, List.of("本时段累计 " + recs.size() + " 次，累计 " + dur(total)));
    }

    /** 统计值历史记录查询报表（5.6.14.9）。 */
    private static Report stats(Historian h, MineConfig mine, long from, long to, String point) throws SQLException {
        String[] rp = point == null ? new String[0] : point.split("/");
        if (rp.length != 2) {
            throw new IllegalArgumentException("统计值报表需要指定测点，格式 区域/测点，如 18/T0");
        }
        int region = Integer.parseInt(rp[0]);
        PointConfig p = mine.region(region).points().stream().filter(x -> x.id().equals(rp[1])).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("没有测点 " + point));
        List<List<String>> rows = new ArrayList<>();
        double max = Double.NaN;
        long maxT = 0;
        double sum = 0;
        int n = 0;
        for (Historian.Stat s : h.stats(region, p.id(), from, to)) {
            rows.add(List.of(HM.format(Instant.ofEpochMilli(s.t0())) + "～" + HM.format(Instant.ofEpochMilli(s.t1())), num(s.avg()),
                    num(s.max()) + " " + HM.format(Instant.ofEpochMilli(s.maxT())), num(s.min()), String.valueOf(s.n())));
            sum += s.avg() * s.n();
            n += s.n();
            if (Double.isNaN(max) || s.max() > max) {
                max = s.max();
                maxT = s.maxT();
            }
        }
        var th = p.thresholds();
        return new Report("stats", KINDS.get("stats") + "：" + p.id() + " " + p.name(), "AQ 6201—2019 第5.6.14.9条", period(from, to),
                T.format(Instant.now()), List.of("统计时段（5min）", "平均值", "最大值及时刻", "最小值", "样本数"), rows,
                List.of("设置地点：" + p.location() + "；单位：" + p.kind().unit() + "；门限：报警 " + (th == null ? "—" : num(th.alarm()))
                        + "，断电 " + (th == null || th.cut() == null ? "—" : num(th.cut())) + "，复电 "
                        + (th == null || th.restore() == null ? "—" : num(th.restore())),
                        "查询期间平均值 " + (n == 0 ? "—" : num(sum / n)) + "，最大值 "
                                + (Double.isNaN(max) ? "—" : num(max) + "（" + T.format(Instant.ofEpochMilli(maxT)) + "）")));
    }

    /** 导出 CSV（UTF-8 带 BOM，Excel 可直接打开）。 */
    public static String csv(Report r) {
        StringBuilder sb = new StringBuilder("﻿");
        sb.append(esc(r.title())).append('\n').append("统计时段,").append(esc(r.period())).append('\n')
                .append("打印时间,").append(esc(r.printedAt())).append('\n').append("依据,").append(esc(r.basis())).append('\n');
        sb.append(String.join(",", r.columns().stream().map(Reports::esc).toList())).append('\n');
        for (List<String> row : r.rows()) {
            sb.append(String.join(",", row.stream().map(Reports::esc).toList())).append('\n');
        }
        r.notes().forEach(n -> sb.append(esc(n)).append('\n'));
        return sb.toString();
    }

    private static String esc(String s) {
        return s.contains(",") || s.contains("\"") || s.contains("\n") ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
    }

    /** 导出可打印的 HTML（含表头、打印日期和时间，即第5.6.14条的①②项）。 */
    public static String html(Report r, String mineName) {
        StringBuilder sb = new StringBuilder("<!doctype html><html><head><meta charset=\"utf-8\"><title>").append(h(r.title()))
                .append("</title><style>body{font-family:'PingFang SC','Microsoft YaHei',sans-serif;margin:24px;color:#0f172a}"
                        + "h1{font-size:20px;text-align:center}p.meta{font-size:12px;color:#475569}table{border-collapse:collapse;width:100%;"
                        + "font-size:12px}th,td{border:1px solid #cbd5e1;padding:4px 6px;text-align:left}th{background:#eff6ff}"
                        + "@media print{body{margin:8mm}}</style></head><body>");
        sb.append("<h1>").append(h(mineName)).append(" ").append(h(r.title())).append("</h1>");
        sb.append("<p class=\"meta\">统计时段：").append(h(r.period())).append("　打印时间：").append(h(r.printedAt()))
                .append("　依据：").append(h(r.basis())).append("</p><table><tr>");
        r.columns().forEach(c -> sb.append("<th>").append(h(c)).append("</th>"));
        sb.append("</tr>");
        for (List<String> row : r.rows()) {
            sb.append("<tr>");
            row.forEach(c -> sb.append("<td>").append(h(c)).append("</td>"));
            sb.append("</tr>");
        }
        sb.append("</table>");
        r.notes().forEach(n -> sb.append("<p class=\"meta\">").append(h(n)).append("</p>"));
        return sb.append("<p class=\"meta\">值班员：＿＿＿＿　审核：＿＿＿＿</p></body></html>").toString();
    }

    private static String h(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
