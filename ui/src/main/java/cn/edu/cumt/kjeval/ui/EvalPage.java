package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.eval.harness.EvalReport;
import cn.edu.cumt.kjeval.eval.harness.Harness;
import cn.edu.cumt.kjeval.eval.harness.TestItems;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/** 测评任务：按类别列出全部测评项（依据与判定准则），执行所选项并实时显示每一步，结束后生成检测报告。 */
final class EvalPage implements Page {
    private final AppContext ctx;
    private final BiConsumer<EvalReport, Path> onFinished;
    private final Map<String, CheckBox> itemChecks = new LinkedHashMap<>();
    private final TextArea evalLog = new TextArea();
    private final Button evalStart = new Button("开始测评");

    EvalPage(AppContext ctx, BiConsumer<EvalReport, Path> onFinished) {
        this.ctx = ctx;
        this.onFinished = onFinished;
    }

    @Override
    public VBox view() {
        VBox list = new VBox(10);
        Map<String, List<TestItems.Item>> byCat = new LinkedHashMap<>();
        for (TestItems.Item i : TestItems.all(ctx.mine)) {
            byCat.computeIfAbsent(i.category(), k -> new ArrayList<>()).add(i);
        }
        byCat.forEach((cat, items) -> {
            list.getChildren().add(Ui.label(cat, "card-title"));
            for (TestItems.Item i : items) {
                CheckBox cb = new CheckBox(i.id() + "  " + i.name());
                cb.setSelected(true);
                itemChecks.put(i.id(), cb);
                Label basis = Ui.label("依据：" + i.basis(), "hint");
                basis.setWrapText(true);
                Label crit = Ui.label("判定：" + i.criterion(), "hint");
                crit.setWrapText(true);
                VBox box = new VBox(3, cb, basis, crit);
                box.setPadding(new Insets(0, 0, 4, 22));
                list.getChildren().add(box);
            }
        });
        ScrollPane sp = new ScrollPane(list);
        sp.setFitToWidth(true);
        VBox left = Ui.card(null, null, Ui.cardHead("测评项", "共 " + itemChecks.size() + " 项；“双机热备切换”会终止主机A，固定最后执行"), sp);
        VBox.setVgrow(sp, Priority.ALWAYS);
        left.setPrefWidth(620);
        evalLog.setEditable(false);
        evalLog.setWrapText(true);
        evalLog.setPromptText("尚未开始测评。勾选左侧测评项后点“开始测评”，这里逐行显示每一项的执行过程："
                + "建立基线（各测点注入安全浓度，确认断电器供电、馈电有电），按测评项断开链路或注入误码、延迟等通信故障，"
                + "注入超限值（相当于通标准气样），等待分站断电器事件并计时，最后按判定准则给出结论。全部结束后自动生成检测报告。");
        VBox right = Ui.card(null, null, Ui.cardHead("执行过程", "每一步都带时间戳，计时以测评端收到事件的时刻为准"), evalLog);
        VBox.setVgrow(evalLog, Priority.ALWAYS);
        HBox.setHgrow(right, Priority.ALWAYS);
        HBox body = new HBox(16, left, right);
        Button all = new Button("全选");
        all.setOnAction(e -> itemChecks.values().forEach(c -> c.setSelected(true)));
        Button none = new Button("全不选");
        none.setOnAction(e -> itemChecks.values().forEach(c -> c.setSelected(false)));
        evalStart.getStyleClass().add("btn-primary");
        evalStart.setOnAction(e -> runEval());
        return AppShell.page(Ui.pageHeader("测评任务", "对正在运行的被测系统执行所选测评项，结束后自动生成检测报告", all, none, evalStart), body);
    }
    /** 截图与演示用：只勾选给定测评项并开始执行。 */
    void runItems(List<String> ids) {
        itemChecks.forEach((k, v) -> v.setSelected(ids.contains(k)));
        runEval();
    }

    private void runEval() {
        List<String> ids = new ArrayList<>();
        itemChecks.forEach((k, v) -> {
            if (v.isSelected()) {
                ids.add(k);
            }
        });
        evalStart.setDisable(true);
        evalLog.clear();
        Thread.ofPlatform().daemon().name("eval-run").start(() -> {
            EvalReport r = new Harness(ctx.mine, line -> Platform.runLater(() -> evalLog.appendText(line + "\n"))).run(ids);
            try {
                Path out = Path.of("runtime/reports", "report-" + System.currentTimeMillis() + ".json");
                Files.createDirectories(out.getParent());
                Files.writeString(out, Json.pretty(r));
                Platform.runLater(() -> {
                    evalStart.setDisable(false);
                    onFinished.accept(r, out);
                });
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    ctx.toast.setText("报告保存失败：" + ex.getMessage());
                    evalStart.setDisable(false);
                });
            }
        });
    }
}
