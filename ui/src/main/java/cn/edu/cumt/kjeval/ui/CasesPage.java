package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.eval.cases.CaseRunner;
import cn.edu.cumt.kjeval.eval.cases.CaseRunner.Case;
import cn.edu.cumt.kjeval.eval.cases.CaseRunner.Outcome;
import cn.edu.cumt.kjeval.eval.cases.CaseRunner.Row;
import cn.edu.cumt.kjeval.eval.samples.SampleCli;
import javafx.application.HostServices;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.VPos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.RowConstraints;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 验收案例页：4 个一键运行的案例，都针对通信可靠性。每个案例先测正常系统，再测故意打开某个缺陷的同一套系统，
 * 同一测评项应“正常通过、缺陷被查出”。
 * 运行期间被测系统会重启，全部结束后自动恢复为正常系统；结果显示在页面上，并保存为 HTML 验收记录。
 * 案例定义与执行逻辑在 eval 模块的 {@link CaseRunner}，命令行版 CaseCli 与本页共用。
 */
final class CasesPage implements Page {
    private final AppContext ctx;
    private final HostServices host;
    private final String mode;
    private final String hardware;
    private final String user;
    private final String password;
    private final Map<String, Label> pills = new LinkedHashMap<>();
    private final Map<String, VBox> cards = new LinkedHashMap<>();
    private final List<Button> runButtons = new ArrayList<>();
    private final Map<String, Outcome> results = new LinkedHashMap<>();
    private final TextArea log = new TextArea();
    private final VBox detail = new VBox(10);
    private final Label summary = Ui.label("", "card-sub");
    private final Button runAll = new Button("全部运行（约 " + CaseRunner.totalMinutes() + " 分钟）");
    private final Button stop = new Button("停止");
    private final Button record = new Button("打开验收记录");
    private String selected = "1";
    private volatile boolean busy;
    private volatile boolean cancel;
    private Path lastIndex;

    /**
     * @param mode     运行模式 dev 或 lab
     * @param hardware 硬件配置路径（桌面端以 --hardware 启动时），案例结束后按此恢复被测系统；可为 null
     * @param user     恢复后补制样例数据时登录的账号与口令（录入处置记录、遥控需要）
     */
    CasesPage(AppContext ctx, HostServices host, String mode, String hardware, String user, String password) {
        this.ctx = ctx;
        this.host = host;
        this.mode = mode;
        this.hardware = hardware;
        this.user = user;
        this.password = password;
    }

    @Override
    public VBox view() {
        runAll.getStyleClass().add("btn-primary");
        runAll.setOnAction(e -> run(CaseRunner.CASES));
        stop.getStyleClass().add("btn-danger");
        stop.setDisable(true);
        stop.setOnAction(e -> {
            cancel = true;
            stop.setDisable(true);
            ctx.toast.setText("当前案例结束后停止，随后恢复正常系统");
        });
        record.setOnAction(e -> openRecord());

        VBox list = new VBox(10);
        for (Case c : CaseRunner.CASES) {
            list.getChildren().add(caseCard(c));
        }
        ScrollPane sp = new ScrollPane(list);
        sp.setFitToWidth(true);
        sp.setMinWidth(430);
        sp.setPrefWidth(460);
        sp.setMaxWidth(500);

        ScrollPane detailScroll = new ScrollPane(detail);
        detailScroll.setFitToWidth(true);
        VBox detailCard = Ui.card(null, null, detailScroll);
        VBox.setVgrow(detailScroll, Priority.ALWAYS);
        VBox.setVgrow(detailCard, Priority.ALWAYS);

        log.setEditable(false);
        log.setWrapText(true);
        log.setPromptText("运行案例后，这里逐行显示执行过程：启动被测系统、等待分站上线、注入故障、计时与判定。");
        log.setPrefRowCount(9);
        VBox logCard = Ui.card(null, null, Ui.cardHead("执行过程", "每一步带时间戳"), log);
        VBox.setVgrow(log, Priority.ALWAYS);
        logCard.setPrefHeight(260);
        logCard.setMinHeight(200);

        VBox right = new VBox(14, detailCard, logCard);
        HBox.setHgrow(right, Priority.ALWAYS);
        HBox body = new HBox(16, sp, right);
        VBox.setVgrow(body, Priority.ALWAYS);

        Label notice = Ui.label("运行期间被测系统会多次重启，其他页面短暂显示离线属正常现象；全部结束后自动恢复为正常系统。"
                + "结果同时保存为网页（runtime/cases 目录），可点右上角“打开验收记录”查看。", "hint");
        notice.setWrapText(true);
        VBox content = new VBox(10, summary, notice, body);
        VBox.setVgrow(content, Priority.ALWAYS);
        updateSummary();
        select("1");
        return AppShell.page(Ui.pageHeader("验收案例",
                "每个案例先测正常系统，再测故意打开某个缺陷的系统：同一测评项应正常通过、缺陷被查出",
                stop, record, runAll), content);
    }

    private VBox caseCard(Case c) {
        Label no = Ui.label(c.no(), "stat-value");
        no.setMinWidth(30);
        Label title = Ui.label(c.title(), "card-title");
        title.setWrapText(true);
        String what = "测评项 " + String.join("、", c.items()) + " · 缺陷：" + c.defectName();
        Label meta = Ui.label("约 " + c.minutes() + " 分钟 · " + what, "hint");
        meta.setWrapText(true);
        Label pill = Ui.pill("未运行", Ui.Tone.GRAY);
        pills.put(c.no(), pill);
        Button go = new Button("运行");
        go.getStyleClass().addAll("btn-small", "btn-primary");
        go.setOnAction(e -> {
            select(c.no());
            run(List.of(c));
        });
        runButtons.add(go);
        VBox text = new VBox(4, title, meta);
        HBox.setHgrow(text, Priority.ALWAYS);
        VBox side = new VBox(8, pill, go);
        side.setAlignment(Pos.TOP_RIGHT);
        side.setMinWidth(92);
        HBox row = new HBox(12, no, text, side);
        row.setAlignment(Pos.TOP_LEFT);
        VBox card = Ui.card(null, null, row);
        card.setOnMouseClicked(e -> select(c.no()));
        card.setStyle("-fx-cursor: hand;");
        cards.put(c.no(), card);
        return card;
    }

    // ------------------------------------------------------------------ 详情

    private void select(String no) {
        selected = no;
        cards.forEach((k, v) -> v.setStyle(k.equals(no) ? "-fx-cursor: hand; -fx-border-color: #2563EB; -fx-border-width: 1.5;"
                : "-fx-cursor: hand;"));
        Case c = CaseRunner.find(no);
        Outcome o = results.get(no);
        detail.getChildren().clear();
        Label title = Ui.label("案例 " + c.no() + "　" + c.title(), "report-title");
        title.setWrapText(true);
        Label purpose = Ui.label(c.purpose(), "card-sub");
        purpose.setWrapText(true);
        detail.getChildren().addAll(title, purpose);
        detail.getChildren().add(line("缺陷系统", "故意打开缺陷“" + c.defectName() + "”（启动参数 " + c.defects() + "）"));
        detail.getChildren().add(line("预期", c.expect()));
        if (o == null) {
            Label hint = Ui.label(busy ? "运行中，结果出来后显示在这里。" : "尚未运行。点左侧“运行”开始，约 " + c.minutes() + " 分钟。", "hint");
            detail.getChildren().add(hint);
            return;
        }
        Label verdict = Ui.pill(o.asExpected() ? "与预期一致" : "与预期不符", o.asExpected() ? Ui.Tone.GREEN : Ui.Tone.RED);
        HBox v = new HBox(10, Ui.label("结论", "field-label"), verdict, Ui.label(o.summary(), "label"));
        v.setAlignment(Pos.CENTER_LEFT);
        detail.getChildren().addAll(v, table(o));
    }

    private static HBox line(String k, String v) {
        Label key = Ui.label(k, "field-label");
        key.setMinWidth(56);
        Label val = Ui.label(v, "label");
        val.setWrapText(true);
        HBox h = new HBox(8, key, val);
        h.setAlignment(Pos.TOP_LEFT);
        return h;
    }

    private GridPane table(Outcome o) {
        GridPane g = new GridPane();
        g.setHgap(14);
        g.setVgap(8);
        g.setPadding(new Insets(6, 0, 0, 0));
        for (double p : new double[]{19, 25, 23, 23, 10}) {
            ColumnConstraints cc = new ColumnConstraints();
            cc.setPercentWidth(p);
            cc.setFillWidth(true);
            g.getColumnConstraints().add(cc);
        }
        String[] head = {"测评项", "判定准则", "正常系统", "缺陷系统", "预期"};
        for (int i = 0; i < head.length; i++) {
            g.add(Ui.label(head[i], "field-label"), i, 0);
        }
        RowConstraints top = new RowConstraints();
        top.setValignment(VPos.TOP);
        g.getRowConstraints().add(top);
        int r = 1;
        for (Row row : o.rows()) {
            RowConstraints rc = new RowConstraints();
            rc.setValignment(VPos.TOP);
            g.getRowConstraints().add(rc);
            g.add(wrap(row.label(), "label"), 0, r);
            g.add(wrap(row.criterion(), "hint"), 1, r);
            g.add(result(row.normalPass(), row.normal()), 2, r);
            g.add(result(row.defectPass(), row.defect()), 3, r);
            Label same = Ui.pill(row.ok() ? "一致" : "不符", row.ok() ? Ui.Tone.GREEN : Ui.Tone.RED);
            same.setMinWidth(Region.USE_PREF_SIZE);
            g.add(same, 4, r);
            r++;
        }
        return g;
    }

    private static Label wrap(String s, String style) {
        Label l = Ui.label(s, style);
        l.setWrapText(true);
        l.setMaxWidth(Double.MAX_VALUE);
        return l;
    }

    private static Node result(boolean pass, String text) {
        VBox b = new VBox(4, Ui.pill(pass ? "通过" : "不通过", pass ? Ui.Tone.GREEN : Ui.Tone.RED), wrap(text, "tile-who"));
        b.setAlignment(Pos.TOP_LEFT);
        return b;
    }

    // ------------------------------------------------------------------ 运行

    private void run(List<Case> cases) {
        if (busy) {
            ctx.toast.setText("验收案例正在运行，请稍候");
            return;
        }
        busy = true;
        cancel = false;
        setRunning(true);
        log.clear();
        for (Case c : cases) {
            Ui.setPill(pills.get(c.no()), "排队中", Ui.Tone.GRAY);
        }
        Thread.ofPlatform().daemon().name("acceptance-cases").start(() -> {
            CaseRunner runner = new CaseRunner(mode, ctx.mine, hardware, line -> Platform.runLater(() -> append(line)));
            List<Outcome> done = new ArrayList<>();
            boolean restarted = false;
            try {
                for (Case c : cases) {
                    if (cancel) {
                        Platform.runLater(() -> append("已停止，其余案例未运行。"));
                        break;
                    }
                    restarted = true;
                    Platform.runLater(() -> {
                        Ui.setPill(pills.get(c.no()), "运行中…", Ui.Tone.BLUE);
                        append("========== 案例 " + c.no() + "  " + c.title() + " ==========");
                        select(c.no());
                    });
                    try {
                        Outcome o = runner.run(c);
                        done.add(o);
                        Platform.runLater(() -> {
                            results.put(c.no(), o);
                            Ui.setPill(pills.get(c.no()), o.asExpected() ? "与预期一致" : "与预期不符",
                                    o.asExpected() ? Ui.Tone.GREEN : Ui.Tone.RED);
                            append("结论：" + (o.asExpected() ? "与预期一致，" : "与预期不符，") + o.summary());
                            if (selected.equals(c.no())) {
                                select(c.no());
                            }
                            updateSummary();
                        });
                    } catch (Exception ex) {
                        Platform.runLater(() -> {
                            Ui.setPill(pills.get(c.no()), "运行出错", Ui.Tone.RED);
                            append("案例 " + c.no() + " 运行出错：" + ex.getMessage());
                        });
                    }
                }
            } finally {
                if (restarted) {
                    try {
                        runner.restore();
                        // 重启后报警台账清空，重新制造几条样例事件，报警处置等页面继续有内容
                        SampleCli.run(ctx.mine, user, password, false, line -> Platform.runLater(() -> append(line)));
                    } catch (Exception ex) {
                        Platform.runLater(() -> append("恢复正常系统失败：" + ex.getMessage() + "。请重新运行 start.cmd"));
                    }
                }
                Path index = null;
                try {
                    index = done.isEmpty() ? null : runner.writeIndex(done);
                } catch (Exception ex) {
                    Platform.runLater(() -> append("验收记录保存失败：" + ex.getMessage()));
                }
                Path fi = index;
                long ok = done.stream().filter(Outcome::asExpected).count();
                Platform.runLater(() -> {
                    busy = false;
                    setRunning(false);
                    for (Case c : cases) {
                        if (!results.containsKey(c.no()) && pills.get(c.no()).getText().equals("排队中")) {
                            Ui.setPill(pills.get(c.no()), "未运行", Ui.Tone.GRAY);
                        }
                    }
                    if (fi != null) {
                        lastIndex = fi;
                        append("验收记录：" + fi.toAbsolutePath());
                    }
                    ctx.toast.setText("验收案例结束：运行 " + done.size() + " 个，与预期一致 " + ok + " 个"
                            + (fi == null ? "" : "；验收记录已保存"));
                    select(selected);
                });
            }
        });
    }

    private void setRunning(boolean on) {
        runButtons.forEach(b -> b.setDisable(on));
        runAll.setDisable(on);
        stop.setDisable(!on);
    }

    private void append(String line) {
        log.appendText(line + "\n");
    }

    private void updateSummary() {
        long ok = results.values().stream().filter(Outcome::asExpected).count();
        summary.setText("共 " + CaseRunner.CASES.size() + " 个案例：已运行 " + results.size() + "，与预期一致 " + ok + "，与预期不符 "
                + (results.size() - ok) + "。被测系统：" + ctx.mine.mineName() + "（" + mode + " 模式）");
    }

    private void openRecord() {
        if (lastIndex == null) {
            ctx.toast.setText("尚未运行案例，运行后会生成验收记录");
            return;
        }
        if (host != null) {
            host.showDocument(lastIndex.toAbsolutePath().toUri().toString());
        }
        ctx.toast.setText("验收记录：" + lastIndex.toAbsolutePath());
    }

    // 截图与测试用
    void runCase(String no) {
        select(no);
        run(List.of(CaseRunner.find(no)));
    }

    boolean busy() {
        return busy;
    }
}
