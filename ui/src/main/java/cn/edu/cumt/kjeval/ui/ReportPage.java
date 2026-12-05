package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.eval.harness.EvalReport;
import cn.edu.cumt.kjeval.eval.harness.ItemResult;
import cn.edu.cumt.kjeval.eval.harness.ReportExporter;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;

/** 检测报告：通过数、各类别通过率、逐项结论与实测值、每一项的依据和测试记录；可打开历史报告、导出 HTML。 */
final class ReportPage implements Page {
    private final AppContext ctx;
    private final Label repBig = Ui.label("—", "score-big");
    private final Label repTitle = Ui.label("尚未载入检测报告", "report-title");
    private final FlowPane repPills = new FlowPane(8, 8);
    private final ProfileChart repChart = new ProfileChart();
    private final TableView<ItemResult> repTable = new TableView<>();
    private final TextArea repDetail = new TextArea();
    private EvalReport report;
    private Path reportPath;
    /** 对比报告（例如合规配置与缺陷配置），为空时只显示当前报告。 */
    private EvalReport compare;

    ReportPage(AppContext ctx) {
        this.ctx = ctx;
    }

    Path reportPath() {
        return reportPath;
    }

    @Override
    public VBox view() {
        HBox score = new HBox(4, repBig, Ui.label("项通过", "score-unit"));
        score.setAlignment(Pos.BASELINE_LEFT);
        HBox summary = new HBox(28, score, new VBox(8, repTitle, repPills));
        summary.setAlignment(Pos.CENTER_LEFT);
        summary.getStyleClass().add("card");
        VBox chartCard = Ui.card(null, null, Ui.label("各类别通过率", "card-title"), repChart);
        repChart.prefWidthProperty().bind(chartCard.widthProperty().subtract(42));
        chartCard.setPrefWidth(340);
        chartCard.setMinWidth(320);
        repTable.getColumns().add(itemPill());
        repTable.getColumns().add(rcol("编号", 56, ItemResult::id));
        repTable.getColumns().add(rcol("测评项", 220, ItemResult::name));
        repTable.getColumns().add(rcol("实测", 300, ItemResult::measured));
        repTable.getColumns().add(rcol("对比报告", 260, i -> {
            if (compare == null) {
                return "";
            }
            return compare.items().stream().filter(x -> x.id().equals(i.id())).findFirst()
                    .map(x -> (x.passed() ? "✓ " : "✕ ") + x.measured()).orElse("—");
        }));
        for (int i = 0; i < 3; i++) {
            repTable.getColumns().get(i).setMinWidth(repTable.getColumns().get(i).getPrefWidth());
        }
        repTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        repTable.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> showItem(b));
        VBox tableCard = Ui.card(null, null, Ui.cardHead("测评结果", "点击一项查看依据、判定准则与测试记录"), repTable);
        VBox.setVgrow(repTable, Priority.ALWAYS);
        HBox.setHgrow(tableCard, Priority.ALWAYS);
        HBox mid = new HBox(16, chartCard, tableCard);
        mid.setPrefHeight(400);
        repDetail.setEditable(false);
        repDetail.setWrapText(true);
        VBox detail = Ui.card(null, null, Ui.label("测试记录", "card-title"), repDetail);
        VBox.setVgrow(repDetail, Priority.ALWAYS);
        VBox.setVgrow(detail, Priority.ALWAYS);
        VBox body = new VBox(16, summary, mid, detail);
        Button open = new Button("打开报告…");
        open.setOnAction(e -> {
            FileChooser fc = new FileChooser();
            fc.setInitialDirectory(new File("runtime/reports").exists() ? new File("runtime/reports") : new File("."));
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("检测报告", "*.json"));
            File f = fc.showOpenDialog(ctx.stage);
            if (f != null) {
                loadReport(f.toPath());
            }
        });
        Button cmp = new Button("对比报告…");
        cmp.setOnAction(e -> {
            FileChooser fc = new FileChooser();
            fc.setInitialDirectory(new File("runtime/reports").exists() ? new File("runtime/reports") : new File("."));
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("检测报告", "*.json"));
            File f = fc.showOpenDialog(ctx.stage);
            if (f != null) {
                compareWith(f.toPath());
            }
        });
        Button export = new Button("导出 HTML");
        export.getStyleClass().add("btn-primary");
        export.setOnAction(e -> {
            if (report == null) {
                return;
            }
            try {
                String name = reportPath == null ? "report" : reportPath.getFileName().toString().replace(".json", "");
                Path out = ReportExporter.html(report, Path.of("runtime/reports", name + ".html"));
                ctx.toast.setText("已导出 " + out.toAbsolutePath());
            } catch (Exception ex) {
                ctx.toast.setText("导出失败：" + ex.getMessage());
            }
        });
        return AppShell.page(Ui.pageHeader("检测报告", "按条款逐项给出实测值与结论；可载入第二份报告对比（如合规与缺陷配置）",
                open, cmp, export), body);
    }
    private static TableColumn<ItemResult, String> rcol(String t, double w, Function<ItemResult, String> f) {
        TableColumn<ItemResult, String> c = new TableColumn<>(t);
        c.setPrefWidth(w);
        c.setCellValueFactory(d -> new SimpleStringProperty(f.apply(d.getValue())));
        return c;
    }
    private static TableColumn<ItemResult, String> itemPill() {
        TableColumn<ItemResult, String> c = rcol("结论", 96, r -> r.passed() ? "✓ 通过" : "✕ 不通过");
        c.setCellFactory(x -> new TableCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(null);
                setGraphic(empty || item == null ? null : Ui.pill(item, item.contains("✓") ? Ui.Tone.GREEN : Ui.Tone.RED));
            }
        });
        return c;
    }
    void loadReport(Path p) {
        try {
            showReport(Json.read(p, EvalReport.class), p);
        } catch (Exception e) {
            ctx.toast.setText("报告读取失败：" + e.getMessage());
        }
    }
    void showReport(EvalReport r, Path p) {
        report = r;
        reportPath = p;
        repBig.setText(r.passed() + " / " + r.total());
        repTitle.setText(r.title() + " · " + r.target());
        repPills.getChildren().setAll(
                Ui.pill(r.profile(), r.profile().startsWith("合规") ? Ui.Tone.GREEN : Ui.Tone.AMBER),
                Ui.pill("模式 " + r.mode(), Ui.Tone.BLUE), Ui.pill("开始 " + r.startedAt(), Ui.Tone.GRAY),
                Ui.pill("用时 " + r.durationMs() / 1000 + " 秒", Ui.Tone.GRAY),
                r.passed() == r.total() ? Ui.pill("✓ 全部通过", Ui.Tone.GREEN) : Ui.pill("✕ " + (r.total() - r.passed()) + " 项不通过", Ui.Tone.RED));
        updateChart();
        repTable.setItems(FXCollections.observableArrayList(r.items()));
        r.items().stream().filter(i -> !i.passed()).findFirst().ifPresentOrElse(i -> repTable.getSelectionModel().select(i),
                () -> repTable.getSelectionModel().select(0));
    }
    private void showItem(ItemResult i) {
        if (i == null) {
            return;
        }
        repDetail.setText(i.id() + "  " + i.name() + "（" + i.category() + "）  " + (i.passed() ? "通过" : "不通过") + "\n\n依据："
                + i.basis() + "\n判定准则：" + i.criterion() + "\n实测：" + i.measured() + "\n\n测试记录：\n" + String.join("\n", i.steps()));
    }

    /** 载入对比报告：各类别通过率并排显示，表格增加“对比报告”一列。 */
    void compareWith(Path p) {
        try {
            compare = Json.read(p, EvalReport.class);
            updateChart();
            repTable.refresh();
            ctx.toast.setText("对比报告：" + compare.profile() + "（" + compare.passed() + "/" + compare.total() + "）");
        } catch (Exception e) {
            ctx.toast.setText("对比报告读取失败：" + e.getMessage());
        }
    }

    private void updateChart() {
        if (report == null) {
            return;
        }
        if (compare == null) {
            repChart.setSeries(null, List.of(new ProfileChart.Series("通过率", report.byCategory())));
        } else {
            repChart.setSeries(null, List.of(new ProfileChart.Series(shortName(report), report.byCategory()),
                    new ProfileChart.Series(shortName(compare), compare.byCategory())));
        }
    }

    private static String shortName(EvalReport r) {
        return (r.profile().startsWith("合规") ? "合规配置" : "缺陷配置") + " " + r.passed() + "/" + r.total();
    }
}
