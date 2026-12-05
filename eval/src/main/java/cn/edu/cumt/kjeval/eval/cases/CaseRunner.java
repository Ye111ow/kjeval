package cn.edu.cumt.kjeval.eval.cases;

import cn.edu.cumt.kjeval.eval.SystemCli;
import cn.edu.cumt.kjeval.eval.harness.ApiClient;
import cn.edu.cumt.kjeval.eval.harness.EvalReport;
import cn.edu.cumt.kjeval.eval.harness.Harness;
import cn.edu.cumt.kjeval.eval.harness.ItemResult;
import cn.edu.cumt.kjeval.eval.harness.ReportExporter;
import cn.edu.cumt.kjeval.eval.harness.TestContext;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 验收案例的定义与执行，桌面端“验收案例”页和命令行 {@link CaseCli} 共用。
 * 每个案例先在正常系统上执行测评项，再在打开对应缺陷的同一套系统上执行，同一测评项应“正常通过、缺陷被查出”，
 * 以此证明测评平台确实能发现通信可靠性问题。
 * 每个案例生成一页 HTML 验收记录，全部案例另有汇总首页（runtime/cases/时间/index.html）。
 */
public final class CaseRunner {
    /**
     * 一个验收案例。
     *
     * @param no         编号
     * @param title      标题（一句话说明验证什么）
     * @param purpose    背景与做法
     * @param items      执行的测评项
     * @param defects    缺陷系统打开的缺陷参数
     * @param defectName 缺陷的中文说明
     * @param expect     预期结果
     * @param minutes    大约用时（分钟）
     */
    public record Case(String no, String title, String purpose, List<String> items, String defects, String defectName,
                       String expect, int minutes) {
    }

    /**
     * 结果中的一行（一个测评项）。
     *
     * @param label      测评项
     * @param criterion  判定准则
     * @param basis      依据
     * @param normal     正常系统的实测
     * @param normalPass 正常系统是否通过
     * @param defect     缺陷系统的实测
     * @param defectPass 缺陷系统是否通过
     * @param ok         本行是否与预期一致
     */
    public record Row(String label, String criterion, String basis, String normal, boolean normalPass, String defect,
                      boolean defectPass, boolean ok) {
    }

    /** 案例执行结果；html 为本案例验收记录文件名（与汇总首页同目录）。 */
    public record Outcome(Case c, boolean asExpected, String summary, List<Row> rows, String html) {
    }

    public static final List<Case> CASES = List.of(
            new Case("1", "通信中断时，井下分站仍能自己断电",
                    "《煤矿安全规程》要求甲烷超限断电由井下分站就地完成，地面主机或通信线路出故障时也必须照常断电。"
                            + "E1 测正常通信下甲烷超限的断电时间；E2 先把分站与中心站的通信切断，再让甲烷超限，看分站是否仍断电。"
                            + "缺陷系统的分站不做就地控制，只等地面下发断电命令。",
                    List.of("E1", "E2"), "noLocalControl", "分站不做就地控制",
                    "正常系统 E1、E2 通过；缺陷系统 E1、E2 不通过", 1),
            new Case("2", "通信中断期间的数据不丢（断线续传）",
                    "分站与地面断开期间应继续采样并在本地缓存，通信恢复后把缺失的数据补传上来。测评时把链路断开 30 s 再恢复，"
                            + "比对中心站收到的数据序号是否连续。缺陷系统恢复后只传最新数据，断网期间的数据丢失。",
                    List.of("E10"), "noResume", "不支持断线续传",
                    "正常系统 E10 通过（缺失 0 条）；缺陷系统 E10 不通过", 2),
            new Case("3", "报文被拆开、粘连或出现误码时仍能正确接收",
                    "TCP 不保证一次收到一整帧：一帧可能分几次到达，几帧也可能连在一起，线路干扰还会造成误码。"
                            + "中心站要按帧头、长度和校验码重新拼帧，遇到坏帧丢弃后继续接收。"
                            + "缺陷系统把“读一次”当成“一帧”，并且遇到坏帧就断开连接。",
                    List.of("P1", "E15"), "naiveFraming,dropOnBadFrame", "中心站分帧错误、坏帧即断链",
                    "正常系统 P1、E15 通过；缺陷系统 P1、E15 不通过", 2),
            new Case("4", "工作主机故障后，备用主机在 60 s 内接管",
                    "地面中心站为双机热备。测评时直接结束工作主机 A 的进程，看备用主机 B 能否在规定的 60 s 内接管，"
                            + "且报警记录与历史数据不丢。缺陷系统检测主机故障过慢，并且历史库不做主备同步。",
                    List.of("E13"), "slowFailover,noHistSync", "主备切换过慢、历史库不做主备同步",
                    "正常系统 E13 通过；缺陷系统 E13 不通过", 3));

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final String mode;
    private final MineConfig mine;
    private final String hardware;
    private final Path dir;
    private final Consumer<String> log;

    /**
     * @param mode     运行模式 dev 或 lab（对应 config/mine-模式.json）
     * @param mine     矿井配置
     * @param hardware 硬件配置路径（如 config/hw-dev.json），被测系统每次启动都带上，与桌面端保持一致；可为 null
     * @param log      进度输出
     */
    public CaseRunner(String mode, MineConfig mine, String hardware, Consumer<String> log) {
        this.mode = mode;
        this.mine = mine;
        this.hardware = hardware;
        this.log = log;
        this.dir = Path.of("runtime", "cases", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
    }

    /** 本次验收记录所在目录。 */
    public Path dir() {
        return dir;
    }

    public static Case find(String no) {
        return CASES.stream().filter(c -> c.no().equals(no)).findFirst().orElse(null);
    }

    public static int totalMinutes() {
        return CASES.stream().mapToInt(Case::minutes).sum();
    }

    /** 执行一个案例：先测正常系统，再测缺陷系统。结束时被测系统保持运行（由调用方决定停止或恢复）。 */
    public Outcome run(Case c) throws Exception {
        Files.createDirectories(dir);
        EvalReport good = evaluate("none", c.items(), "第 1 轮：正常系统");
        EvalReport bad = evaluate(c.defects(), c.items(), "第 2 轮：缺陷系统（" + c.defectName() + "）");
        String goodHtml = "案例" + c.no() + "-正常系统报告.html";
        String badHtml = "案例" + c.no() + "-缺陷系统报告.html";
        ReportExporter.html(good, dir.resolve(goodHtml));
        ReportExporter.html(bad, dir.resolve(badHtml));
        List<Row> rows = new ArrayList<>();
        boolean ok = true;
        for (String id : c.items()) {
            ItemResult g = item(good, id);
            ItemResult b = item(bad, id);
            ItemResult any = g != null ? g : b;
            boolean match = g != null && b != null && g.passed() && !b.passed();
            ok &= match;
            rows.add(new Row(id + (any == null ? "" : " " + any.name()), any == null ? "" : any.criterion(),
                    any == null ? "" : any.basis(), g == null ? "未执行" : g.measured(), g != null && g.passed(),
                    b == null ? "未执行" : b.measured(), b != null && b.passed(), match));
        }
        String summary = ok ? "正常系统全部通过，缺陷系统全部被查出" : "存在与预期不符的项目";
        return finish(c, ok, summary, rows,
                List.of(new String[]{goodHtml, "正常系统的完整报告"}, new String[]{badHtml, "缺陷系统的完整报告"}));
    }

    /** 恢复为正常系统（不带缺陷），供桌面端在案例结束后继续演示。 */
    public void restore() throws Exception {
        startSystem("none", "恢复正常系统");
    }

    /** 停止被测系统。 */
    public void stop() throws IOException {
        log.accept("停止被测系统……");
        SystemCli.stopAll();
    }

    // ---------- 启动被测系统与执行测评 ----------

    private EvalReport evaluate(String defects, List<String> items, String label) throws Exception {
        startSystem(defects, label);
        log.accept("执行测评" + (items.isEmpty() ? "（全部 16 项）" : "：" + String.join("、", items)) + "……");
        return new Harness(mine, log).run(items);
    }

    private void startSystem(String defects, String label) throws Exception {
        log.accept(">> " + label + "：启动被测系统（3 个分站、链路故障服务、中心站主机 A/B）……");
        SystemCli.start(mode, defects, hardware);
        StringBuilder on = new StringBuilder(">> 等待分站上线：");
        try (TestContext ctx = new TestContext(mine, s -> { })) {
            ApiClient a = ctx.centerA();
            for (RegionConfig r : mine.regions()) {
                boolean up = ctx.awaitOnline(a, r.id(), true, 40_000) > 0;
                on.append("区域 ").append(r.id()).append(up ? " 在线 " : " 未上线 ");
            }
        }
        TestContext.sleep(3000);
        log.accept(on.toString().strip());
    }

    private static ItemResult item(EvalReport r, String id) {
        return r.items().stream().filter(i -> i.id().equals(id)).findFirst().orElse(null);
    }

    // ---------- HTML 验收记录 ----------

    private static final String CSS = "body{font-family:'Microsoft YaHei','PingFang SC',sans-serif;background:#F8FAFC;color:#0F172A;"
            + "margin:0;padding:28px;line-height:1.6}.card{background:#fff;border:1px solid #E2E8F0;border-radius:16px;padding:22px;"
            + "margin-bottom:18px}h1{font-size:22px;margin:0 0 6px}h2{font-size:17px;margin:0 0 10px}.muted{color:#64748B;font-size:13px}"
            + "table{border-collapse:collapse;width:100%;font-size:13px}th{color:#64748B;text-align:left;font-weight:600;"
            + "border-bottom:1px solid #E2E8F0;padding:8px}td{border-bottom:1px solid #F1F5F9;padding:8px;vertical-align:top;"
            + "white-space:pre-line}td:first-child{white-space:nowrap}"
            + ".pill{display:inline-block;border-radius:999px;padding:1px 10px;font-weight:600;font-size:12px;border:1px solid;white-space:nowrap}"
            + ".ok{color:#059669;background:#ECFDF5;border-color:#A7F3D0}.bad{color:#DC2626;background:#FEF2F2;border-color:#FECACA}"
            + "a{color:#2563EB}";

    private Outcome finish(Case c, boolean ok, String summary, List<Row> rows, List<String[]> links) throws IOException {
        StringBuilder t = new StringBuilder("<table><tr><th>测评项</th><th>判定准则</th><th>正常系统</th><th>缺陷系统（")
                .append(esc(c.defectName())).append("）</th><th>与预期</th></tr>");
        for (Row r : rows) {
            t.append("<tr><td>").append(esc(r.label())).append("</td><td>").append(esc(r.criterion())).append("</td><td>")
                    .append(pill(r.normalPass())).append(" ").append(esc(r.normal())).append("</td><td>")
                    .append(pill(r.defectPass())).append(" ").append(esc(r.defect())).append("</td><td>")
                    .append(r.ok() ? "<span class=\"pill ok\">一致</span>" : "<span class=\"pill bad\">不符</span>").append("</td></tr>");
        }
        t.append("</table>");
        StringBuilder b = new StringBuilder(page("案例 " + c.no() + " " + c.title()));
        b.append("<div class=\"card\"><h1>案例 ").append(c.no()).append("　").append(esc(c.title())).append("</h1>")
                .append("<p>").append(esc(c.purpose())).append("</p><p class=\"muted\">缺陷系统：故意打开缺陷“")
                .append(esc(c.defectName())).append("”（启动参数 ").append(esc(c.defects())).append("）</p>");
        b.append("<p>预期：").append(esc(c.expect())).append("</p><p>结论：<span class=\"pill ").append(ok ? "ok\">与预期一致" : "bad\">与预期不符")
                .append("</span>　").append(esc(summary)).append("</p><p class=\"muted\">运行时间 ")
                .append(LocalDateTime.now().format(STAMP)).append("，").append(esc(mode)).append(" 模式</p></div>")
                .append("<div class=\"card\"><h2>结果</h2>").append(t).append("</div>");
        b.append("<div class=\"card\"><h2>详细报告</h2><ul>");
        links.forEach(l -> b.append("<li><a href=\"").append(l[0]).append("\">").append(esc(l[1])).append("</a></li>"));
        b.append("</ul></div>");
        b.append("<p><a href=\"index.html\">返回验收记录首页</a></p></body></html>");
        String name = "案例" + c.no() + ".html";
        Files.writeString(dir.resolve(name), b.toString(), StandardCharsets.UTF_8);
        return new Outcome(c, ok, summary, List.copyOf(rows), name);
    }

    /** 写汇总首页 index.html。 */
    public Path writeIndex(List<Outcome> done) throws IOException {
        Files.createDirectories(dir);
        StringBuilder b = new StringBuilder(page("KJEval 验收记录"));
        long ok = done.stream().filter(Outcome::asExpected).count();
        b.append("<div class=\"card\"><h1>KJEval 验收记录</h1><p class=\"muted\">").append(LocalDateTime.now().format(STAMP))
                .append("，").append(esc(mode))
                .append(" 模式。缺陷系统是故意打开某个缺陷的同一套仿真系统，用来证明测评平台能查出问题。</p><p>共运行 ")
                .append(done.size()).append(" 个案例，与预期一致 ").append(ok).append(" 个。</p>")
                .append("<table><tr><th>案例</th><th>验证什么</th><th>预期</th><th>结果</th></tr>");
        for (Outcome o : done) {
            b.append("<tr><td><a href=\"").append(o.html()).append("\">案例 ").append(o.c().no()).append("</a></td><td>")
                    .append(esc(o.c().title())).append("</td><td>").append(esc(o.c().expect())).append("</td><td><span class=\"pill ")
                    .append(o.asExpected() ? "ok\">与预期一致" : "bad\">与预期不符").append("</span> ").append(esc(o.summary()))
                    .append("</td></tr>");
        }
        b.append("</table></div></body></html>");
        Path index = dir.resolve("index.html");
        Files.writeString(index, b.toString(), StandardCharsets.UTF_8);
        return index;
    }

    private static String page(String title) {
        return "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><title>" + esc(title) + "</title><style>" + CSS
                + "</style></head><body>";
    }

    private static String pill(boolean ok) {
        return ok ? "<span class=\"pill ok\">通过</span>" : "<span class=\"pill bad\">不通过</span>";
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
