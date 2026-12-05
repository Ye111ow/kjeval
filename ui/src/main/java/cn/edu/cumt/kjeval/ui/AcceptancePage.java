package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.eval.harness.ApiClient;
import cn.edu.cumt.kjeval.eval.harness.EvalProfile;
import cn.edu.cumt.kjeval.eval.harness.EvalReport;
import cn.edu.cumt.kjeval.eval.harness.Harness;
import cn.edu.cumt.kjeval.eval.harness.ItemResult;
import cn.edu.cumt.kjeval.eval.harness.StationProbe;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.WindLock;
import com.fasterxml.jackson.databind.JsonNode;
import javafx.application.HostServices;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 演示与验收页：按步骤演示平台的主要功能。每一步说明验证什么、依据什么、在哪个页面观察，
 * “演示”按钮经分站测试接口与链路故障服务注入故障并计时，结果自动判定；“恢复”撤销本步的注入。
 * 全部步骤的结果可导出为 HTML 验收记录。
 */
final class AcceptancePage implements Page {
    /** 一步演示的动作：返回证据文字，未达到判定准则时抛出 {@link NotPassed}。 */
    interface Action {
        String run() throws Exception;
    }

    static final class NotPassed extends Exception {
        private static final long serialVersionUID = 1L;

        NotPassed(String evidence) {
            super(evidence);
        }
    }

    private record Step(String no, String title, String proves, String look, String page, Action demo, Action restore) {
    }

    private record Result(String state, String evidence, String time) {
    }

    private static final DateTimeFormatter HMS = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final AppContext ctx;
    private final HostServices host;
    private final EvalProfile pf;
    private final double cut;
    private final List<Step> steps = new ArrayList<>();
    private final Map<String, Result> results = new LinkedHashMap<>();
    private final Map<String, Label> stateLabels = new LinkedHashMap<>();
    private final Map<String, Label> evidenceLabels = new LinkedHashMap<>();
    private final Label summary = Ui.label("", "card-sub");
    private Consumer<String> navigator = n -> { };
    private BiConsumer<EvalReport, Path> reportSink = (r, p) -> { };
    private LiveData last;
    private boolean busy;

    AcceptancePage(AppContext ctx, HostServices host) {
        this.ctx = ctx;
        this.host = host;
        this.pf = EvalProfile.derive(ctx.mine);
        this.cut = ctx.mine.region(pf.face()).point(pf.corner()).thresholds().cut();
        defineSteps();
    }

    void setNavigator(Consumer<String> n) {
        navigator = n;
    }

    void setReportSink(BiConsumer<EvalReport, Path> s) {
        reportSink = s;
    }

    // ------------------------------------------------------------------ 步骤定义

    private void defineSteps() {
        int face = pf.face();
        String corner = pf.corner();
        String k1 = pf.relay();
        int heading = pf.heading();
        WindLock wl = heading > 0 ? ctx.mine.region(heading).windLock() : null;
        steps.add(new Step("1", "系统运行与双机热备", "3 个井下分站在线，中心站主机 A 工作、主机 B 热备（AQ 6201—2019 第5.5.9条）",
                "“监控总览”页的区域方块为绿色，页头显示工作主机与心跳", "监控总览", this::checkRunning, null));
        steps.add(new Step("2", "甲烷超限就地断电", "回风隅角甲烷达到断电浓度 " + cut + "% 时，分站就地断电，执行时间 ≤2000 ms（规程第528条、表19）",
                "“巷道三维孪生”页 " + corner + " 闪烁、下游出现瓦斯云，" + k1 + " 断电范围内的设备变暗加红框", "巷道三维孪生",
                () -> methaneCut(face, corner, k1, false), () -> clearStation(face)));
        steps.add(new Step("3", "链路中断时仍能就地断电（断网闭锁）", "分站与中心站通信中断期间，甲烷超限仍由分站就地断电（规程第528条）",
                "“监控总览”页区域 " + face + " 显示通信中断；断电器仍按时断电", "监控总览",
                () -> methaneCut(face, corner, k1, true), () -> {
                    linkCall(Packet.of("DOWN").put("region", face).put("on", "false"));
                    return clearStation(face);
                }));
        if (wl != null) {
            steps.add(new Step("4", "风电闭锁", "局部通风机停止运转时切断供风区域电源（AQ 6201—2019 第5.5.2.2条）",
                    "“设备三维孪生”页掘进工作面：局扇停止、掘进机停机，" + wl.cutRelays().get(0) + " 断电", "设备三维孪生",
                    () -> fanStop(heading, wl.cutRelays().get(0)), () -> {
                        stationCall(heading, Packet.of("FAN").put("on", "true"));
                        return "已启动局部通风机";
                    }));
        }
        steps.add(new Step(wl != null ? "5" : "4", "传感器故障闭锁", "甲烷传感器断线时，其控制的断电器断电（规程第528条；AQ 6201—2019 第5.5.2.2条）",
                "“巷道三维孪生”页 " + corner + " 变灰打叉，" + k1 + " 断电", "巷道三维孪生",
                () -> sensorFault(face, corner, k1), () -> {
                    stationCall(face, Packet.of("FAULT").put("point", corner).put("on", "false"));
                    return clearStation(face);
                }));
        steps.add(new Step(String.valueOf(steps.size() + 1), "通信故障注入与帧级观察", "链路故障服务按帧边界注入时延、抖动、断开、拆包等故障",
                "“链路与故障注入”页：区域 " + (heading > 0 ? heading : face) + " 链路时延 300±200 ms，帧级收发时序变稀",
                "链路与故障注入", () -> latency(heading > 0 ? heading : face), () -> {
                    linkCall(Packet.of("CLEAR").put("region", heading > 0 ? heading : face));
                    return "已清除链路故障";
                }));
        steps.add(new Step(String.valueOf(steps.size() + 1), "自动测评（快速 5 项）", "测评引擎依次执行 E1、E2、E5、E10、E15，按条款判定并生成检测报告（完整 16 项见“测评任务”页）",
                "约 1 分钟后跳到“检测报告”页，查看每项的实测值、依据和测试记录", "检测报告", this::quickEval, null));
        steps.add(new Step(String.valueOf(steps.size() + 1), "报警处置、知识库与联网上传", "前面演示产生的报警记录进入报警台账，可按知识库预案录入处置并随联网上传文件补报（规程第533条、138 号文）",
                "“报警处置”页列出待处置记录，选中后右侧显示处置预案与条文原文", "报警处置", this::alarms, null));
        steps.add(new Step(String.valueOf(steps.size() + 1), "双机热备切换（最后执行）", "工作主机故障后，热备主机在 60 s 内接管，处置记录与切换前历史不丢失（规程第527条）",
                "执行 E13：主机 A 被终止，“监控总览”页工作主机变为 B。演示后如需恢复主机 A，请重新运行 start.cmd", "监控总览",
                this::failover, null));
    }

    // ------------------------------------------------------------------ 动作

    private String checkRunning() throws NotPassed {
        LiveData d = last;
        if (d == null || d.regions() == null) {
            throw new NotPassed("尚未收到中心站数据，请确认被测系统已启动");
        }
        int on = 0;
        int n = 0;
        for (JsonNode r : d.regions()) {
            n++;
            on += r.path("online").asBoolean() ? 1 : 0;
        }
        boolean aUp = d.statusA() != null;
        boolean bUp = d.statusB() != null;
        String ev = on + "/" + n + " 分站在线；工作主机：" + d.role() + "；主机 A " + (aUp ? "在线" : "离线") + "、主机 B " + (bUp ? "在线" : "离线");
        if (on < n || !aUp || !bUp) {
            throw new NotPassed(ev);
        }
        return ev;
    }

    private StationProbe probe(int region) throws Exception {
        StationProbe p = new StationProbe(region, ctx.mine.topology().stationHost(region), ctx.mine.topology().stationTestPort(region));
        p.start();
        return p;
    }

    private void stationCall(int region, Packet req) throws Exception {
        try (ApiClient c = new ApiClient(ctx.mine.topology().stationHost(region), ctx.mine.topology().stationTestPort(region))) {
            c.call(req).orThrow();
        }
    }

    private void linkCall(Packet req) throws Exception {
        ctx.api.link().call(req).orThrow();
    }

    private String clearStation(int region) throws Exception {
        stationCall(region, Packet.of("CLEAR"));
        return "已清除注入值，甲烷回到正常浓度后断电器自动复电";
    }

    private String methaneCut(int face, String corner, String k1, boolean linkDown) throws Exception {
        try (StationProbe p = probe(face)) {
            if (linkDown) {
                linkCall(Packet.of("DOWN").put("region", face).put("on", "true"));
                Thread.sleep(3 * ctx.mine.pollMs() + 500);
            }
            long t0 = p.inject(corner, cut + 0.1);
            long t1 = p.awaitRelay(k1, false, t0, 10_000);
            if (t1 < 0) {
                throw new NotPassed("注入 " + corner + " = " + (cut + 0.1) + "% 后 10 s 内 " + k1 + " 未断电");
            }
            long dt = t1 - t0;
            String ev = "注入 " + corner + " = " + (cut + 0.1) + "%，" + k1 + " 断电，用时 " + dt + " ms" + (linkDown ? "（链路中断中）" : "");
            if (dt > 2000) {
                throw new NotPassed(ev + "，超过 2000 ms");
            }
            return ev;
        }
    }

    private String fanStop(int heading, String relay) throws Exception {
        try (StationProbe p = probe(heading)) {
            long t0 = System.currentTimeMillis();
            stationCall(heading, Packet.of("FAN").put("on", "false"));
            long t1 = p.awaitRelay(relay, false, t0, 10_000);
            if (t1 < 0) {
                throw new NotPassed("局扇停止后 10 s 内 " + relay + " 未断电");
            }
            return "局部通风机停止，" + relay + " 断电，用时 " + (t1 - t0) + " ms";
        }
    }

    private String sensorFault(int face, String corner, String k1) throws Exception {
        try (StationProbe p = probe(face)) {
            long t0 = System.currentTimeMillis();
            stationCall(face, Packet.of("FAULT").put("point", corner).put("on", "true"));
            long t1 = p.awaitRelay(k1, false, t0, 10_000);
            if (t1 < 0) {
                throw new NotPassed(corner + " 断线后 10 s 内 " + k1 + " 未断电");
            }
            return corner + " 传感器断线，" + k1 + " 断电（故障闭锁），用时 " + (t1 - t0) + " ms";
        }
    }

    private String latency(int region) throws Exception {
        linkCall(Packet.of("LATENCY").put("region", region).put("ms", "300").put("jitter", "200"));
        Packet st = ctx.api.link().call(Packet.of("STATUS")).orThrow();
        for (JsonNode l : st.list("links")) {
            if (l.path("region").asInt() == region) {
                return "区域 " + region + " 链路时延 " + l.path("latencyMs").asInt() + " ms、抖动 " + l.path("jitterMs").asInt() + " ms（链路故障服务状态）";
            }
        }
        throw new NotPassed("链路故障服务未返回区域 " + region + " 的状态");
    }

    private String quickEval() throws Exception {
        EvalReport r = new Harness(ctx.mine, line -> { }).run(List.of("E1", "E2", "E5", "E10", "E15"));
        Path out = Path.of("runtime/reports", "acceptance-" + System.currentTimeMillis() + ".json");
        Files.createDirectories(out.getParent());
        Files.writeString(out, Json.pretty(r));
        Platform.runLater(() -> reportSink.accept(r, out));
        StringBuilder sb = new StringBuilder("通过 " + r.passed() + " / " + r.total() + "：");
        for (ItemResult it : r.items()) {
            sb.append(it.id()).append(' ').append(it.passed() ? "✓" : "✗").append(' ').append(it.measured()).append("；");
        }
        if (r.passed() < r.total()) {
            throw new NotPassed(sb.toString());
        }
        return sb.toString();
    }

    private String alarms() throws Exception {
        ApiClient act = ctx.api.active();
        if (act == null) {
            throw new NotPassed("没有工作主机");
        }
        int n = 0;
        int todo = 0;
        for (JsonNode a : act.call(Packet.of("ALARMS").put("since", 0)).orThrow().node("items")) {
            n++;
            todo += a.path("handledAt").asLong() > 0 ? 0 : 1;
        }
        return "报警台账 " + n + " 条，其中待处置 " + todo + " 条";
    }

    private String failover() throws Exception {
        EvalReport r = new Harness(ctx.mine, line -> { }).run(List.of("E13"));
        ItemResult it = r.items().get(0);
        if (!it.passed()) {
            throw new NotPassed("E13 不通过：" + it.measured());
        }
        return "E13 通过：" + it.measured();
    }

    // ------------------------------------------------------------------ 界面

    @Override
    public VBox view() {
        VBox list = new VBox(12);
        for (Step s : steps) {
            list.getChildren().add(card(s));
        }
        ScrollPane sp = new ScrollPane(list);
        sp.setFitToWidth(true);
        VBox.setVgrow(sp, Priority.ALWAYS);
        Button restoreAll = new Button("全部恢复");
        restoreAll.setOnAction(e -> restoreAll());
        Button export = new Button("导出验收记录");
        export.getStyleClass().add("btn-primary");
        export.setOnAction(e -> export());
        updateSummary();
        VBox head = new VBox(4, summary);
        head.setPadding(new Insets(0, 0, 4, 0));
        VBox body = new VBox(12, head, sp);
        VBox.setVgrow(body, Priority.ALWAYS);
        return AppShell.page(Ui.pageHeader("演示与验收", "按顺序点击每一步的“演示”，到对应页面观察变化；结果自动判定，可导出验收记录", restoreAll, export), body);
    }

    private VBox card(Step s) {
        Label no = Ui.label(s.no(), "stat-value");
        no.setMinWidth(36);
        Label title = Ui.label(s.title(), "card-title");
        Label proves = Ui.label("验证：" + s.proves(), "card-sub");
        proves.setWrapText(true);
        Label look = Ui.label("观察：" + s.look(), "hint");
        look.setWrapText(true);
        Label state = Ui.pill("未演示", Ui.Tone.GRAY);
        Label evidence = Ui.label("", "tile-who");
        evidence.setWrapText(true);
        stateLabels.put(s.no(), state);
        evidenceLabels.put(s.no(), evidence);
        Button demo = new Button(s.demo() == null ? "查看" : "演示");
        demo.getStyleClass().addAll("btn-small", "btn-primary");
        demo.setOnAction(e -> run(s, s.demo(), true));
        Button go = new Button("前往“" + s.page() + "”");
        go.getStyleClass().add("btn-small");
        go.setOnAction(e -> navigator.accept(s.page()));
        HBox buttons = new HBox(8, demo, go);
        if (s.restore() != null) {
            Button restore = new Button("恢复");
            restore.getStyleClass().add("btn-small");
            restore.setOnAction(e -> run(s, s.restore(), false));
            buttons.getChildren().add(restore);
        }
        buttons.setAlignment(Pos.CENTER_LEFT);
        HBox titleRow = new HBox(10, title, state);
        titleRow.setAlignment(Pos.CENTER_LEFT);
        VBox text = new VBox(6, titleRow, proves, look, buttons, evidence);
        HBox.setHgrow(text, Priority.ALWAYS);
        HBox row = new HBox(14, no, text);
        VBox card = Ui.card(null, null, row);
        card.setMinWidth(0);
        return card;
    }

    private void run(Step s, Action a, boolean isDemo) {
        if (a == null) {
            navigator.accept(s.page());
            return;
        }
        if (busy) {
            ctx.toast.setText("上一步还在执行，请稍候");
            return;
        }
        busy = true;
        Label st = stateLabels.get(s.no());
        Ui.setPill(st, isDemo ? "执行中…" : "恢复中…", Ui.Tone.BLUE);
        if (isDemo && !s.page().equals("检测报告")) {
            navigator.accept(s.page());
        }
        Thread.ofPlatform().daemon().name("acceptance-" + s.no()).start(() -> {
            String state;
            String ev;
            try {
                ev = a.run();
                state = isDemo ? "通过" : "已恢复";
            } catch (NotPassed np) {
                ev = np.getMessage();
                state = "未通过";
            } catch (Exception ex) {
                ev = "执行失败：" + ex.getMessage();
                state = "未通过";
            }
            String time = LocalDateTime.now().format(HMS);
            String fs = state;
            String fe = ev;
            Platform.runLater(() -> {
                busy = false;
                if (isDemo || !results.containsKey(s.no())) {
                    results.put(s.no(), new Result(fs, fe, time));
                }
                Ui.setPill(st, fs, fs.equals("通过") ? Ui.Tone.GREEN : fs.equals("已恢复") ? Ui.Tone.GRAY : Ui.Tone.RED);
                evidenceLabels.get(s.no()).setText(time + "　" + fe);
                updateSummary();
            });
        });
    }

    private void restoreAll() {
        Thread.ofPlatform().daemon().name("acceptance-restore").start(() -> {
            for (RegionConfig r : ctx.mine.regions()) {
                try {
                    stationCall(r.id(), Packet.of("CLEAR"));
                    linkCall(Packet.of("CLEAR").put("region", r.id()));
                } catch (Exception ignored) {
                    // 主机或分站不可达时跳过
                }
            }
            try {
                stationCall(pf.face(), Packet.of("FAULT").put("point", pf.corner()).put("on", "false"));
                if (pf.heading() > 0) {
                    stationCall(pf.heading(), Packet.of("FAN").put("on", "true"));
                }
            } catch (Exception ignored) {
                // 同上
            }
            Platform.runLater(() -> ctx.toast.setText("已恢复全部演示注入"));
        });
    }

    private void updateSummary() {
        long pass = results.values().stream().filter(r -> r.state().equals("通过")).count();
        long fail = results.values().stream().filter(r -> r.state().equals("未通过")).count();
        summary.setText("共 " + steps.size() + " 步：已通过 " + pass + "，未通过 " + fail + "，未演示 " + (steps.size() - pass - fail)
                + "。被测系统：" + ctx.mine.mineName() + "（" + ctx.mine.mode() + " 模式，" + ctx.mine.regions().size() + " 个分站）");
    }

    /** 导出 HTML 验收记录并用默认浏览器打开。 */
    private void export() {
        StringBuilder h = new StringBuilder();
        String now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        h.append("<!DOCTYPE html><html lang='zh-CN'><head><meta charset='utf-8'><title>KJEval 验收记录</title><style>")
                .append("body{font-family:'Microsoft YaHei','PingFang SC',sans-serif;margin:32px;color:#0f172a}")
                .append("table{border-collapse:collapse;width:100%}td,th{border:1px solid #cbd5e1;padding:8px;vertical-align:top;font-size:14px}")
                .append("th{background:#f1f5f9}.ok{color:#059669;font-weight:bold}.bad{color:#dc2626;font-weight:bold}.na{color:#64748b}")
                .append("</style></head><body><h2>KJEval 矿井安全监控网络仿真与通信可靠性测评平台 —— 演示与验收记录</h2>")
                .append("<p>生成时间：").append(now).append("　被测系统：").append(esc(ctx.mine.mineName())).append("（").append(ctx.mine.mode())
                .append(" 模式，").append(ctx.mine.regions().size()).append(" 个分站）</p><table><tr><th>步骤</th><th>验收内容</th><th>验证依据</th><th>结果</th><th>证据</th><th>时间</th></tr>");
        for (Step s : steps) {
            Result r = results.get(s.no());
            String cls = r == null ? "na" : r.state().equals("通过") ? "ok" : r.state().equals("未通过") ? "bad" : "na";
            h.append("<tr><td>").append(s.no()).append("</td><td>").append(esc(s.title())).append("</td><td>").append(esc(s.proves()))
                    .append("</td><td class='").append(cls).append("'>").append(r == null ? "未演示" : esc(r.state())).append("</td><td>")
                    .append(r == null ? "" : esc(r.evidence())).append("</td><td>").append(r == null ? "" : r.time()).append("</td></tr>");
        }
        h.append("</table></body></html>");
        try {
            Path out = Path.of("runtime/reports", "验收记录-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".html");
            Files.createDirectories(out.getParent());
            Files.writeString(out, h.toString());
            if (host != null) {
                host.showDocument(out.toAbsolutePath().toUri().toString());
            }
            ctx.toast.setText("验收记录已保存：" + out.toAbsolutePath());
        } catch (Exception ex) {
            ctx.toast.setText("验收记录保存失败：" + ex.getMessage());
        }
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    @Override
    public void onData(LiveData d) {
        last = d;
    }

    // 截图与测试用
    void demoStep(String no) {
        for (Step s : steps) {
            if (s.no().equals(no)) {
                run(s, s.demo(), true);
            }
        }
    }

    void restoreEverything() {
        restoreAll();
    }
}
