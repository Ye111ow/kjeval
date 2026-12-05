package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.eval.capacity.CapacityExperiment;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 容量测评页：展示巡检周期容量实验的结果（以太网并行与 RS485 串行对比、每站测点数的影响），
 * 折线图横轴为分站数、纵轴为实测最大巡检周期，红色虚线为 20s 上限（煤安监函〔2016〕5 号升级改造方案）。
 * 实验由命令行 bin/kj-capacity.sh 运行（会自行启动和停止被测系统），本页只读取结果文件。
 */
final class CapacityPage implements Page {
    private final Path file;
    private final XyChart chart = new XyChart();
    private final TableView<CapacityExperiment.Run> table = new TableView<>();
    private final Label sub = Ui.label("", "card-sub");
    private final VBox method = new VBox(6);
    private final Label kRuns = new Label("-");
    private final Label kWorst = new Label("-");
    private final Label kEth = new Label("-");
    private final Label kBus = new Label("-");

    CapacityPage(Path file) {
        this.file = file;
    }

    @Override
    public VBox view() {
        HBox stats = new HBox(16, Ui.stat("fth-layers", Ui.Tone.BLUE, kRuns, "实验组数"),
                Ui.stat("fth-zap", Ui.Tone.GREEN, kEth, "以太网 19站×16点 最大巡检周期"),
                Ui.stat("fth-git-commit", Ui.Tone.AMBER, kBus, "RS485 19站×32点 最大巡检周期"),
                Ui.stat("fth-alert-triangle", Ui.Tone.RED, kWorst, "超过 20s 的组数"));
        chart.setPrefHeight(360);
        VBox chartCard = Ui.card(null, null, Ui.cardHead("最大巡检周期 — 分站数",
                "取阶跃实测与最坏情况上界（最大轮询间隔＋1s 采样间隔）的较大者，AQ 6201—2019 第3.25条"),
                chart, sub);
        VBox.setVgrow(chart, Priority.ALWAYS);
        HBox.setHgrow(chartCard, Priority.ALWAYS);
        VBox methodCard = Ui.card(null, null, Ui.label("实验方法与依据", "card-title"), method);
        methodCard.setPrefWidth(430);
        methodCard.setMinWidth(400);
        HBox top = new HBox(16, chartCard, methodCard);
        table.getColumns().addAll(List.of(
                col("传输方式", 150, r -> "serial".equals(r.bus()) ? "RS485 串行 " + r.bps() + "bit/s" : "以太网并行"),
                col("分站数", 70, r -> String.valueOf(r.stations())),
                col("每站测点", 76, r -> String.valueOf(r.points())),
                col("单站事务字节", 100, r -> r.transactionBytes() + " B"),
                col("理论周期", 90, r -> String.format("%.1f s", r.theoreticalCycleMs() / 1000)),
                col("实际巡检周期（均/最大）", 170, r -> Double.isNaN(r.meanCycleMs()) ? "—"
                        : String.format("%.1f / %.1f s", r.meanCycleMs() / 1000, r.maxCycleMs() / 1000.0)),
                col("阶跃实测（3次最大）", 130, r -> r.maxDisplayMs() < 0 ? "—" : String.format("%.1f s", r.maxDisplayMs() / 1000.0)),
                col("最坏情况上界", 110, r -> CapacityExperiment.worstBound(r) < 0 ? "—"
                        : String.format("%.1f s", CapacityExperiment.worstBound(r) / 1000.0)),
                pill("判定（≤20s）", 110, r -> ok(r) ? "✓ 合格" : "✕ 超限")));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.setPrefHeight(300);
        VBox tableCard = Ui.card(null, null, Ui.cardHead("实验数据", "全部数值为本平台实际测得"), table);
        VBox.setVgrow(table, Priority.ALWAYS);
        VBox content = new VBox(16, stats, top, tableCard);
        VBox.setVgrow(tableCard, Priority.ALWAYS);
        load();
        return AppShell.page(Ui.pageHeader("容量测评",
                "分站数、每站测点数与传输方式对巡检周期的影响；上限依据煤安监函〔2016〕5号升级改造方案：巡检周期 ≤20s"), content);
    }

    @Override
    public void refresh() {
        load();
    }

    void load() {
        try {
            if (!Files.exists(file)) {
                sub.setText("尚无实验结果：运行 bin/kj-capacity.sh 生成 " + file);
                return;
            }
            CapacityExperiment.Report r = Json.read(file, CapacityExperiment.Report.class);
            Map<String, List<double[]>> series = new LinkedHashMap<>();
            for (CapacityExperiment.Run run : r.runs()) {
                if (run.maxDisplayMs() < 0) {
                    continue;
                }
                String name = ("serial".equals(run.bus()) ? "RS485 " + run.bps() + "bit/s" : "以太网并行") + " · " + run.points() + " 点/站";
                series.computeIfAbsent(name, k -> new ArrayList<>())
                        .add(new double[]{run.stations(), CapacityExperiment.judged(run) / 1000.0});
            }
            List<XyChart.Series> s = new ArrayList<>();
            series.forEach((k, v) -> s.add(new XyChart.Series(k, v)));
            chart.setData(s, "分站数", "s", r.limitMs() / 1000.0, "上限 20 s");
            table.setItems(FXCollections.observableArrayList(r.runs()));
            sub.setText("实验时间 " + r.started() + "，模式 " + r.mode() + "，配置巡检周期 " + r.pollMs() + "ms，结果文件 " + file.getFileName());
            method.getChildren().clear();
            for (String m : r.method()) {
                Label l = Ui.label("• " + m, "card-sub");
                l.setWrapText(true);
                method.getChildren().add(l);
            }
            kRuns.setText(String.valueOf(r.runs().size()));
            kWorst.setText(String.valueOf(r.runs().stream().filter(x -> !ok(x)).count()));
            kEth.setText(find(r, "parallel", 19, 16));
            kBus.setText(find(r, "serial", 19, 32));
        } catch (Exception e) {
            sub.setText("结果读取失败：" + e.getMessage());
        }
    }

    private static String find(CapacityExperiment.Report r, String bus, int n, int p) {
        return r.runs().stream().filter(x -> x.bus().equals(bus) && x.stations() == n && x.points() == p && x.maxDisplayMs() >= 0)
                .findFirst().map(x -> String.format("%.1f s", CapacityExperiment.judged(x) / 1000.0)).orElse("—");
    }

    /** 判定：阶跃实测与最坏情况上界中较大者 ≤20s。 */
    private static boolean ok(CapacityExperiment.Run r) {
        return r.maxDisplayMs() >= 0 && CapacityExperiment.judged(r) <= CapacityExperiment.POLL_LIMIT_MS;
    }

    private static TableColumn<CapacityExperiment.Run, String> col(String t, double w, Function<CapacityExperiment.Run, String> f) {
        TableColumn<CapacityExperiment.Run, String> c = new TableColumn<>(t);
        c.setPrefWidth(w);
        c.setCellValueFactory(d -> new SimpleStringProperty(f.apply(d.getValue())));
        return c;
    }

    private static TableColumn<CapacityExperiment.Run, String> pill(String t, double w, Function<CapacityExperiment.Run, String> f) {
        TableColumn<CapacityExperiment.Run, String> c = col(t, w, f);
        c.setCellFactory(x -> new TableCell<>() {
            @Override
            protected void updateItem(String v, boolean empty) {
                super.updateItem(v, empty);
                setText(null);
                setGraphic(empty || v == null ? null : Ui.pill(v, v.startsWith("✓") ? Ui.Tone.GREEN : Ui.Tone.RED));
            }
        });
        return c;
    }
}
