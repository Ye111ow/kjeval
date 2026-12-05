package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.eval.harness.ApiClient;
import cn.edu.cumt.kjeval.eval.twin.DemoVentilation;
import cn.edu.cumt.kjeval.eval.twin.GasProjection;
import cn.edu.cumt.kjeval.eval.twin.ShadowLogic;
import com.fasterxml.jackson.databind.JsonNode;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作面孪生。按“物理实体—虚拟孪生体—虚实交互”组织（参考尤秀松、葛世荣等《智采工作面三机数字孪生驱动控制架构》）：
 * 左侧为 12301 综采工作面平面图（三机、测点按 AQ 1029—2019 图1 a) 布置、风流、断电范围）与沿风流甲烷分布；
 * 右侧为虚实映射状态、影子分站核验，以及 Hardy Cross 风网解算与瓦斯稳态推演（含风阻—浓度响应曲线）。
 * 风网参数、面长与支架数为假设或推算值，界面上明确标注。
 */
final class FaceTwinPage implements Page {
    private final AppContext ctx;
    private final FaceTwinView faceTwin = new FaceTwinView();
    private final ShadowLogic shadow;
    private final VBox shadowList = new VBox(8);
    private final Label shadowHead = Ui.label("", "card-sub");
    private final Slider faceR = new Slider(1.0, 3.0, 1.0);
    private final CheckBox fanOff = new CheckBox("12302 局部通风机停风（掘进风路风阻增大）");
    private final VBox ventBox = new VBox(6);
    private final FaceGasProfile profile = new FaceGasProfile();
    private final VentResponseChart curve = new VentResponseChart();
    private final VBox mapBox = new VBox(8);
    private final FlowPane shadowPills = new FlowPane(6, 6);
    private List<double[]> trendT0 = List.of();
    private boolean online;
    private long ageMs = -1;
    private int pointCount;
    private int shadowTotal;
    private long shadowBad;
    private boolean k1Power = true;

    FaceTwinPage(AppContext ctx) {
        this.ctx = ctx;
        this.shadow = new ShadowLogic(ctx.mine);
    }

    @Override
    public VBox view() {
        VBox faceCard = Ui.card(null, null, Ui.cardHead("12301 综采工作面孪生（平面图）",
                "三机（液压支架、刮板输送机、采煤机）、测点、风流与断电范围随区域18 分站数据实时变化"), faceTwin);
        VBox.setVgrow(faceTwin, Priority.ALWAYS);
        VBox profCard = Ui.card(null, null, Ui.cardHead("沿风流甲烷分布", "按风流先后排列；条形为当前值，琥珀、红色竖线为表19 报警、断电浓度"), profile);
        VBox left = new VBox(16, faceCard, profCard);
        VBox.setVgrow(faceCard, Priority.ALWAYS);
        HBox.setHgrow(left, Priority.ALWAYS);
        VBox mapCard = Ui.card(null, null, Ui.cardHead("虚实映射", "物理实体 → 孪生体 → 虚实交互；绿色胶囊为影子分站核验"), mapBox);
        ScrollPane sp = new ScrollPane(shadowList);
        sp.setFitToWidth(true);
        sp.setPrefHeight(104);
        VBox shadowCard = Ui.card(null, null, Ui.cardHead("影子分站核验", "孪生体独立推算断电器应有状态，与实际比对"), shadowHead, sp);
        faceR.setShowTickLabels(true);
        faceR.setMajorTickUnit(0.5);
        faceR.setBlockIncrement(0.1);
        faceR.valueProperty().addListener((o, a, b) -> updateVent());
        fanOff.setOnAction(e -> updateVent());
        VBox ventCard = Ui.card(null, null, Ui.cardHead("通风解算与瓦斯推演", "Hardy Cross 解算；浓度按 C≈q/Q 估算；风网参数为假设值"),
                Ui.label("工作面风阻倍数（模拟局部冒顶、支架阻挡等）", "field-label"), faceR, fanOff,
                Ui.label("回风巷甲烷随风阻倍数的变化（推演）", "field-label"), curve, ventBox);
        VBox right = new VBox(16, mapCard, ventCard);
        right.setPrefWidth(420);
        right.setMinWidth(400);
        HBox body = new HBox(16, left, right);
        return AppShell.page(Ui.pageHeader("工作面孪生", "物理实体（区域18 分站数据）→ 孪生体（平面图、风网、规则模型）→ 核验与推演"), body);
    }

    /** 设置推演情景（截图与演示用）。 */
    void scenario(double faceResistance, boolean headingFanOff) {
        faceR.setValue(faceResistance);
        fanOff.setSelected(headingFanOff);
        updateVent();
    }

    @Override
    public void onData(LiveData d) {
        JsonNode regions = d.regions();
        if (regions == null) {
            return;
        }
        for (JsonNode r : regions) {
            if (r.get("region").asInt() != 18) {
                continue;
            }
            Map<String, JsonNode> pts = new HashMap<>();
            r.get("points").forEach(p -> pts.put(p.get("id").asText(), p));
            for (String id : List.of("T0", "T1", "T2", "CO1", "FS1", "WD1")) {
                JsonNode p = pts.get(id);
                if (p != null) {
                    FaceTwinView.Point fp = new FaceTwinView.Point(id, p.path("name").asText().replace("12301", ""),
                            p.path("value").asDouble(), p.path("unit").asText(), p.path("status").asInt(),
                            p.has("alarm") ? p.get("alarm").asDouble() : Double.NaN, p.has("cut") ? p.get("cut").asDouble() : Double.NaN);
                    faceTwin.setPoint(fp);
                    profile.setPoint(fp);
                }
            }
            JsonNode k1 = r.get("relays").get(0);
            k1Power = k1.path("power").asBoolean();
            faceTwin.setRelay(k1Power, k1.path("feed").asBoolean());
            online = r.path("online").asBoolean();
            ageMs = r.path("age").asLong(-1);
            pointCount = pts.size();
            faceTwin.setWindSpeed(pts.containsKey("FS1") ? pts.get("FS1").path("value").asDouble() : Double.NaN);
            faceTwin.setShearer(pts.containsKey("CJ1") ? pts.get("CJ1").path("value").asDouble() : 0,
                    pts.containsKey("CJ2") && pts.get("CJ2").path("value").asDouble() >= 0.5,
                    pts.containsKey("KT1") && pts.get("KT1").path("value").asDouble() >= 0.5);
        }
        updateVent();
        updateShadow(regions);
        updateMapping();
    }

    /** 虚实映射：物理实体、孪生体、虚实交互三层的实时状态。 */
    private void updateMapping() {
        mapBox.getChildren().setAll(
                layer("物理实体", "区域18 分站 01 · " + (online ? "在线" : "不通") + " · 测点 " + pointCount + " 个 · 断电器 K1 "
                        + (k1Power ? "供电" : "断电"), online ? Ui.pill("在线", Ui.Tone.GREEN) : Ui.pill("不通", Ui.Tone.RED)),
                layer("孪生体", "几何：面长 200m（假设）、支架 " + FaceTwinView.SUPPORTS + " 架（推算）；风网：5 分支 Hardy Cross；"
                        + "规则：表19、故障闭锁、风电闭锁", Ui.pill("3 个模型", Ui.Tone.BLUE)),
                layer("虚实交互", "采样到显示 " + (ageMs < 0 ? "—" : String.format("%.1f s", ageMs / 1000.0)) + " · 每 2s 刷新 · 影子核验 "
                        + (shadowTotal - shadowBad) + "/" + shadowTotal + " 一致",
                        ageMs >= 0 && ageMs <= 6000 ? Ui.pill("同步", Ui.Tone.GREEN) : Ui.pill("滞后", Ui.Tone.AMBER)),
                shadowPills);
    }

    private static VBox layer(String name, String detail, Node pill) {
        HBox head = new HBox(8, Ui.label(name, "card-title"), Ui.grow(), pill);
        head.setAlignment(Pos.CENTER_LEFT);
        Label d = Ui.label(detail, "hint");
        d.setWrapText(true);
        d.setMinHeight(Region.USE_PREF_SIZE);
        return new VBox(2, head, d);
    }

    @Override
    public void refresh() {
        ctx.api.run(() -> {
            ApiClient act = ctx.api.active();
            if (act == null) {
                return null;
            }
            Map<String, Packet> m = new HashMap<>();
            for (String id : List.of("T0", "T1", "T2")) {
                m.put(id, act.call(Packet.of("SERIES").put("region", 18).put("point", id).put("seconds", 300)));
            }
            return m;
        }, m -> {
            if (m == null) {
                return;
            }
            m.forEach((id, s) -> {
                if (s == null || !s.isOk()) {
                    return;
                }
                List<double[]> pts = new ArrayList<>();
                for (JsonNode n : s.list("points")) {
                    pts.add(new double[]{n.get("t").asDouble(), n.get("v").isNull() ? Double.NaN : n.get("v").asDouble()});
                }
                profile.setTrend(id, pts);
                if (id.equals("T0")) {
                    trendT0 = pts;
                }
            });
        });
    }

    private void updateVent() {
        double v = ctx.pointValue(18, "FS1");
        var base = DemoVentilation.solve(DemoVentilation.Scenario.base(), v);
        var sc = DemoVentilation.solve(new DemoVentilation.Scenario(faceR.getValue(), fanOff.isSelected()), v);
        faceTwin.setFlows(sc.flowsM3PerMin().get("b2"), sc.flowsM3PerMin().get("b3"), sc.flowsM3PerMin().get("b4"));
        double qBase = base.flowsM3PerMin().get("b4");
        double qNew = sc.flowsM3PerMin().get("b4");
        double c = ctx.pointValue(18, "T2");
        double emission = GasProjection.emission(c, qBase);
        double cNew = GasProjection.concentration(emission, qNew);
        double cut = ctx.mine.region(18).point("T2").thresholds().cut();
        // 响应曲线：风阻倍数 1～3，每 0.1 解算一次
        int n = 21;
        double[] xs = new double[n];
        double[] ys = new double[n];
        for (int i = 0; i < n; i++) {
            xs[i] = 1 + i * 0.1;
            var r = DemoVentilation.solve(new DemoVentilation.Scenario(xs[i], fanOff.isSelected()), v);
            ys[i] = GasProjection.concentration(emission, r.flowsM3PerMin().get("b4"));
        }
        curve.set(xs, ys, faceR.getValue(), cut);
        ventBox.getChildren().clear();
        ventBox.getChildren().add(kv("回风巷风量 当前 → 推演", String.format("%.0f → %.0f m³/min", qBase, qNew)));
        ventBox.getChildren().add(kv("反算瓦斯涌出量 q", Double.isNaN(emission) ? "—" : String.format("%.2f m³/min（由 T2=%.2f%%）", emission, c)));
        HBox res = new HBox(8, Ui.label("推演回风浓度", "field-label"), Ui.grow(),
                Ui.label(Double.isNaN(cNew) ? "—" : String.format("%.2f %%CH4", cNew), "card-title"),
                Double.isNaN(cNew) ? Ui.pill("—", Ui.Tone.GRAY) : cNew >= cut ? Ui.pill("将触发断电（≥" + cut + "%）", Ui.Tone.RED)
                        : cNew >= cut * 0.9 ? Ui.pill("接近门限", Ui.Tone.AMBER) : Ui.pill("门限以下", Ui.Tone.GREEN));
        res.setAlignment(Pos.CENTER_LEFT);
        ventBox.getChildren().add(res);
        double secs = GasProjection.secondsToThreshold(trendT0, ctx.mine.region(18).point("T0").thresholds().alarm());
        String trend = Double.isNaN(secs) ? "回风隅角 T0 近 5 分钟趋势平稳或下降" : secs == 0 ? "回风隅角 T0 已达到报警浓度"
                : String.format("按近 5 分钟趋势，回风隅角 T0 约 %.1f 分钟后达到报警浓度 1.0%%", secs / 60);
        Label t = Ui.label(trend, "card-sub");
        t.setWrapText(true);
        double y3 = ys[n - 1];
        int cross = -1;
        for (int i = 0; i < n; i++) {
            if (ys[i] >= cut) {
                cross = i;
                break;
            }
        }
        Label sum = Ui.label(Double.isNaN(y3) ? "" : cross >= 0 ? String.format("风阻增大到约 %.1f 倍时，回风巷甲烷推演达到断电浓度 %.1f%%", xs[cross], cut)
                : String.format("风阻增大到 3 倍时推演为 %.2f%%，仍低于断电浓度 %.1f%%", y3, cut), "card-sub");
        sum.setWrapText(true);
        ventBox.getChildren().addAll(sum, t);
    }

    private static HBox kv(String k, String v) {
        HBox h = new HBox(8, Ui.label(k, "field-label"), Ui.grow(), Ui.label(v, "tile-who"));
        h.setAlignment(Pos.CENTER_LEFT);
        return h;
    }

    private void updateShadow(JsonNode regions) {
        var findings = shadow.update(regions, System.currentTimeMillis());
        shadowList.getChildren().clear();
        long bad = findings.stream().filter(f -> !f.consistent()).count();
        shadowTotal = findings.size();
        shadowBad = bad;
        shadowPills.getChildren().clear();
        for (var f : findings) {
            shadowPills.getChildren().add(Ui.pill(f.region() + "/" + f.relay() + " 应" + (f.expectedPower() ? "供" : "断") + "实"
                    + (f.actualPower() ? "供" : "断") + (f.consistent() ? " ✓" : " ✕"), f.consistent() ? Ui.Tone.GREEN : Ui.Tone.RED));
        }
        shadowHead.setText("核验 " + findings.size() + " 个断电器 · 容差 " + shadow.toleranceMs() / 1000.0 + "s · "
                + (bad == 0 ? "全部一致" : bad + " 个异常"));
        for (var f : findings) {
            HBox head = new HBox(8, Ui.label("区域" + f.region() + " " + f.relay(), "card-title"), Ui.grow(),
                    Ui.pill("应" + (f.expectedPower() ? "供电" : "断电"), Ui.Tone.BLUE),
                    Ui.pill("实" + (f.actualPower() ? "供电" : "断电"), f.actualPower() ? Ui.Tone.GREEN : Ui.Tone.RED),
                    f.consistent() ? Ui.pill("✓ 一致", Ui.Tone.GREEN) : Ui.pill("✕ 异常", Ui.Tone.RED));
            head.setAlignment(Pos.CENTER_LEFT);
            VBox row = new VBox(4, head);
            if (f.alert() != null || !f.reasons().isEmpty()) {
                Label l = Ui.label(f.alert() != null ? "孪生告警：" + f.alert() : "断电依据：" + String.join("；", f.reasons()),
                        f.alert() != null ? "status-critical" : "hint");
                l.setWrapText(true);
                row.getChildren().add(l);
            }
            row.getStyleClass().add("ticker-row");
            shadowList.getChildren().add(row);
        }
    }
}
