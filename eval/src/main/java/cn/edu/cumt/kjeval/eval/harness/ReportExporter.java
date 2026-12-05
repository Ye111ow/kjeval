package cn.edu.cumt.kjeval.eval.harness;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** 检测报告导出：生成自包含的 HTML 文件（浅色版式，可直接打印或另存为 PDF 作为附件）。 */
public final class ReportExporter {
    private ReportExporter() {
    }

    public static Path html(EvalReport r, Path out) throws IOException {
        StringBuilder b = new StringBuilder();
        b.append("<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\"><title>").append(esc(r.title()))
                .append("</title><style>")
                .append("body{font-family:-apple-system,'PingFang SC','Microsoft YaHei',sans-serif;background:#F8FAFC;color:#0F172A;margin:0;padding:32px}")
                .append(".card{background:#fff;border:1px solid #E2E8F0;border-radius:16px;padding:24px;margin-bottom:20px}")
                .append("h1{font-size:22px;margin:0 0 6px}h2{font-size:16px;margin:0 0 12px}.muted{color:#64748B;font-size:13px}")
                .append("table{border-collapse:collapse;width:100%;font-size:13px}th{color:#64748B;text-align:left;font-weight:600;border-bottom:1px solid #E2E8F0;padding:8px}")
                .append("td{border-bottom:1px solid #F1F5F9;padding:8px;vertical-align:top}")
                .append(".pill{display:inline-block;border-radius:999px;padding:1px 10px;font-weight:600;font-size:12px;border:1px solid}")
                .append(".ok{color:#059669;background:#ECFDF5;border-color:#A7F3D0}.bad{color:#DC2626;background:#FEF2F2;border-color:#FECACA}")
                .append(".big{font-size:40px;font-weight:700}pre{background:#F8FAFC;border:1px solid #E2E8F0;border-radius:12px;padding:12px;font-size:12px;white-space:pre-wrap}")
                .append("</style></head><body>");
        b.append("<div class=\"card\"><h1>").append(esc(r.title())).append("</h1><div class=\"muted\">被测系统：")
                .append(esc(r.target())).append(" ｜ ").append(esc(r.profile())).append(" ｜ 模式 ").append(esc(r.mode()))
                .append(" ｜ 开始 ").append(esc(r.startedAt())).append(" ｜ 用时 ").append(r.durationMs() / 1000).append(" 秒</div>")
                .append("<p><span class=\"big\">").append(r.passed()).append("</span> / ").append(r.total())
                .append(" 项通过</p><table><tr><th>类别</th><th>通过率</th></tr>");
        for (Map.Entry<String, Double> e : r.byCategory().entrySet()) {
            b.append("<tr><td>").append(esc(e.getKey())).append("</td><td>").append(e.getValue()).append("%</td></tr>");
        }
        b.append("</table></div>");
        b.append("<div class=\"card\"><h2>测评结果一览</h2><table><tr><th>编号</th><th>测评项</th><th>结论</th><th>实测</th><th>判定准则</th><th>依据</th></tr>");
        for (ItemResult i : r.items()) {
            b.append("<tr><td>").append(i.id()).append("</td><td>").append(esc(i.name())).append("<br><span class=\"muted\">")
                    .append(esc(i.category())).append("</span></td><td><span class=\"pill ").append(i.passed() ? "ok\">✓ 通过" : "bad\">✕ 不通过")
                    .append("</span></td><td>").append(esc(i.measured())).append("</td><td>").append(esc(i.criterion()))
                    .append("</td><td class=\"muted\">").append(esc(i.basis())).append("</td></tr>");
        }
        b.append("</table></div>");
        b.append("<div class=\"card\"><h2>测试环境与数据来源</h2><ul>");
        r.endpoints().forEach(e -> b.append("<li>").append(esc(e)).append("</li>"));
        b.append("</ul><ul class=\"muted\">");
        r.provenance().forEach(e -> b.append("<li>").append(esc(e)).append("</li>"));
        b.append("</ul></div>");
        for (ItemResult i : r.items()) {
            b.append("<div class=\"card\"><h2>").append(i.id()).append(" ").append(esc(i.name())).append("　<span class=\"pill ")
                    .append(i.passed() ? "ok\">✓ 通过" : "bad\">✕ 不通过").append("</span></h2><div class=\"muted\">依据：")
                    .append(esc(i.basis())).append("<br>判定准则：").append(esc(i.criterion())).append("<br>实测：")
                    .append(esc(i.measured())).append("</div><pre>").append(esc(String.join("\n", i.steps()))).append("</pre></div>");
        }
        b.append("</body></html>");
        Files.createDirectories(out.toAbsolutePath().getParent());
        Files.writeString(out, b.toString(), StandardCharsets.UTF_8);
        return out;
    }

    static String esc(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
