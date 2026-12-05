package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.eval.harness.ApiClient;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.Thresholds;
import com.fasterxml.jackson.databind.JsonNode;
import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.List;

/** 实时监测：所选测点最近 10 分钟曲线（含报警、断电门限线），以及区域内全部测点与断电器的当前状态。 */
final class RealtimePage implements Page {
    private final AppContext ctx;
    private final ComboBox<String> rtRegion = new ComboBox<>();
    private final ComboBox<String> rtPoint = new ComboBox<>();
    private final TrendChart trend = new TrendChart();
    private final Label trendTitle = Ui.label("", "card-title");
    private final Label trendSub = Ui.label("", "card-sub");
    private final TableView<JsonNode> pointTable = new TableView<>();

    RealtimePage(AppContext ctx) {
        this.ctx = ctx;
    }

    @Override
    public VBox view() {
        for (RegionConfig r : ctx.mine.regions()) {
            rtRegion.getItems().add(AppContext.regionLabel(r));
        }
        rtRegion.getSelectionModel().select(0);
        rtRegion.setOnAction(e -> {
            fillPoints();
            refresh();
        });
        fillPoints();
        rtPoint.setOnAction(e -> refresh());
        VBox chartCard = Ui.card(null, null, new VBox(2, trendTitle, trendSub), trend);
        trend.setPrefHeight(330);
        VBox.setVgrow(trend, Priority.ALWAYS);
        pointTable.getColumns().addAll(List.of(
                Tables.col("测点", 150, n -> Tables.text(n, "id") + " " + Tables.text(n, "name")),
                Tables.col("设置地点", 130, "location"),
                Tables.col("当前值", 110, n -> Double.isNaN(n.path("value").asDouble()) ? "—"
                        : String.format("%.2f %s", n.path("value").asDouble(), Tables.text(n, "unit"))),
                Tables.pillCol("状态", 110, n -> Tables.text(n, "statusText"), s -> s.contains("断电") || s.contains("故障")
                        ? Ui.Tone.RED : s.contains("报警") ? Ui.Tone.AMBER : s.contains("标校") ? Ui.Tone.BLUE : Ui.Tone.GREEN),
                Tables.col("报警/断电/复电", 130, n -> n.has("alarm") ? Tables.text(n, "alarm") + " / "
                        + (n.has("cut") ? Tables.text(n, "cut") : "—") + " / " + (n.has("restore") ? "<" + Tables.text(n, "restore") : "—") : "—"),
                Tables.col("138号测点编号", 300, "code"),
                Tables.col("依据", 280, "basis")));
        pointTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        pointTable.setPrefHeight(300);
        VBox tableCard = Ui.card(null, null, Ui.cardHead("测点与断电器", "门限按《煤矿安全规程》(2025)表19；测点编号按安监总厅规划〔2016〕138号"),
                pointTable);
        VBox body = new VBox(16, chartCard, tableCard);
        VBox.setVgrow(chartCard, Priority.ALWAYS);
        HBox tools = new HBox(10, Ui.label("区域", "field-label"), rtRegion, Ui.label("测点", "field-label"), rtPoint);
        tools.setAlignment(Pos.CENTER_LEFT);
        return AppShell.page(Ui.pageHeader("实时监测", "最近 10 分钟曲线；注入的测试数据带“标校”状态", tools), body);
    }

    /** 选择区域（总览地图点击时调用）。 */
    void selectRegion(int id) {
        rtRegion.getSelectionModel().select(AppContext.regionLabel(ctx.mine.region(id)));
    }

    /** 选择所选区域的第 index 个模拟量测点（截图用）。 */
    void selectPoint(int index) {
        rtPoint.getSelectionModel().select(index);
        refresh();
    }

    private void fillPoints() {
        RegionConfig r = ctx.selectedRegion(rtRegion);
        rtPoint.getItems().clear();
        for (PointConfig p : r.points()) {
            if (p.kind().analog()) {
                rtPoint.getItems().add(p.id() + " " + p.name());
            }
        }
        rtPoint.getSelectionModel().select(0);
    }

    @Override
    public void onData(LiveData d) {
        JsonNode regions = d.regions();
        if (regions == null) {
            return;
        }
        RegionConfig sel = ctx.selectedRegion(rtRegion);
        for (JsonNode r : regions) {
            if (r.get("region").asInt() == sel.id()) {
                List<JsonNode> rows = new ArrayList<>();
                r.get("points").forEach(rows::add);
                for (JsonNode k : r.get("relays")) {
                    rows.add(Json.MAPPER.createObjectNode().put("id", k.path("id").asText()).put("name", k.path("name").asText())
                            .put("location", k.path("area").asText()).put("value", Double.NaN).put("unit", "")
                            .put("statusText", (k.path("power").asBoolean() ? "供电" : "断电")
                                    + (k.path("feed").asBoolean() ? "·馈电有电" : "·馈电无电"))
                            .put("code", ""));
                }
                pointTable.setItems(FXCollections.observableArrayList(rows));
            }
        }
    }

    @Override
    public void refresh() {
        RegionConfig r = ctx.selectedRegion(rtRegion);
        int idx = rtPoint.getSelectionModel().getSelectedIndex();
        List<PointConfig> analog = r.points().stream().filter(p -> p.kind().analog()).toList();
        if (idx < 0 || idx >= analog.size()) {
            return;
        }
        PointConfig p = analog.get(idx);
        ctx.api.run(() -> {
            ApiClient act = ctx.api.active();
            return act == null ? null : act.call(Packet.of("SERIES").put("region", r.id()).put("point", p.id()).put("seconds", 600));
        }, s -> {
            if (s == null) {
                return;
            }
            List<double[]> pts = new ArrayList<>();
            for (JsonNode n : s.list("points")) {
                double v = n.get("v").isNull() ? Double.NaN : n.get("v").asDouble();
                pts.add(new double[]{n.get("t").asDouble(), v});
            }
            Thresholds t = p.thresholds();
            trendTitle.setText(r.name() + " · " + p.name());
            trendSub.setText(p.location() + "（" + p.kind().unit() + "）" + (t == null ? "" : "　门限依据：" + t.basis())
                    + "　数据：" + p.source());
            trend.set(List.of(new TrendChart.Series(p.name(), Palette.SERIES[0], pts)), t == null ? Double.NaN : t.alarm(),
                    t == null || t.cut() == null ? Double.NaN : t.cut(), p.kind().unit());
        });
    }
}
