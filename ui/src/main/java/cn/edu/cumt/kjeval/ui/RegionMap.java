package cn.edu.cumt.kjeval.ui;

import com.fasterxml.jackson.databind.JsonNode;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.HashMap;
import java.util.Map;
import java.util.function.IntConsumer;

/**
 * 井下区域地图：把指派网段 172.22.17～172.22.36 画成 4×4 的扁平方块矩阵（172.22.32～36 合为一块）。
 * 172.22.17 为地面核心区（中心站主机 A/B、测评节点），18～36 为井下区域；已部署分站的方块显示
 * 区域名称、分站通信状态、本区域最高甲烷浓度、断电器状态，颜色表示状态（绿：正常，琥珀：报警，红：断电或分站不通，灰：未部署）。
 */
public final class RegionMap extends VBox {
    private final GridPane grid = new GridPane();
    private IntConsumer onPick = r -> { };

    public RegionMap() {
        setSpacing(14);
        grid.setHgap(12);
        grid.setVgap(12);
        HBox legend = new HBox(8, Ui.pill("● 正常", Ui.Tone.GREEN), Ui.pill("● 报警", Ui.Tone.AMBER),
                Ui.pill("● 断电 / 分站不通", Ui.Tone.RED), Ui.pill("● 地面核心区", Ui.Tone.BLUE), Ui.pill("● 未部署（网段预留）", Ui.Tone.GRAY));
        getChildren().addAll(grid, legend);
    }

    public void setOnPick(IntConsumer onPick) {
        this.onPick = onPick;
    }

    /**
     * @param snapshot 工作主机 SNAPSHOT 返回的 regions 数组，可为 null
     * @param hostA    主机 A 的 STATUS（null 表示不可达）
     * @param hostB    主机 B 的 STATUS
     */
    public void update(JsonNode snapshot, JsonNode hostA, JsonNode hostB) {
        Map<Integer, JsonNode> regions = new HashMap<>();
        if (snapshot != null) {
            snapshot.forEach(r -> regions.put(r.get("region").asInt(), r));
        }
        grid.getChildren().clear();
        for (int i = 0; i < 16; i++) {
            int net = 17 + i;
            VBox tile = net == 17 ? coreTile(hostA, hostB) : i == 15 ? tailTile(regions) : regionTile(net, regions.get(net));
            GridPane.setHgrow(tile, Priority.ALWAYS);
            GridPane.setVgrow(tile, Priority.ALWAYS);
            tile.setMaxWidth(Double.MAX_VALUE);
            tile.setMaxHeight(Double.MAX_VALUE);
            grid.add(tile, i % 4, i / 4);
        }
    }

    /** 172.22.32～36：容量测评时由 StationRack 按需启动分站；若其中有已部署的区域，按实际分站数显示。 */
    private VBox tailTile(Map<Integer, JsonNode> regions) {
        long deployed = regions.keySet().stream().filter(n -> n >= 32).count();
        VBox t = new VBox(Ui.label("172.22.32～36.0/24", "tile-net"), Ui.label("井下区域（容量测评）", "tile-who"),
                Ui.label("StationRack", "tile-score"), Ui.pill(deployed > 0 ? "已部署 " + deployed + " 个" : "按需启动", Ui.Tone.BLUE),
                Ui.label("容量测评支持 1～19 台分站", "tile-foot"));
        t.getStyleClass().add("subnet-tile");
        return t;
    }

    private VBox coreTile(JsonNode a, JsonNode b) {
        FlowPane pills = new FlowPane(6, 6, hostPill("主机A", a), hostPill("主机B", b));
        VBox t = new VBox(Ui.label("172.22.17.0/24", "tile-net"), Ui.label("地面核心区", "tile-who"),
                Ui.label("中心站", "tile-score"), pills, Ui.label("A .10 · B .11 · 测评节点 .31", "tile-foot"));
        t.getStyleClass().addAll("subnet-tile", "tile-blue");
        return t;
    }

    private static Label hostPill(String name, JsonNode s) {
        if (s == null) {
            return Ui.pill(name + " 离线", Ui.Tone.RED);
        }
        return s.path("active").asBoolean() ? Ui.pill(name + " 工作", Ui.Tone.GREEN) : Ui.pill(name + " 备用", Ui.Tone.GRAY);
    }

    private VBox regionTile(int net, JsonNode r) {
        HBox top = new HBox(6, Ui.label("172.22." + net + ".0/24", "tile-net"), Ui.grow());
        top.setAlignment(Pos.CENTER_LEFT);
        if (r == null) {
            VBox t = new VBox(top, Ui.label("井下区域（预留）", "tile-who"), Ui.label("—", "tile-score"),
                    Ui.pill("未部署", Ui.Tone.GRAY), Ui.label("分站 .10 · 链路代理 .2", "tile-foot"));
            t.getStyleClass().add("subnet-tile");
            return t;
        }
        boolean online = r.path("online").asBoolean();
        double maxCh4 = Double.NaN;
        String maxName = "";
        boolean alarm = false;
        for (JsonNode p : r.get("points")) {
            int st = p.path("status").asInt();
            if ((st & 1) != 0) {
                alarm = true;
            }
            if ("%CH4".equals(p.path("unit").asText()) && !p.path("value").isNull() && !Double.isNaN(p.path("value").asDouble())) {
                double v = p.path("value").asDouble();
                if (Double.isNaN(maxCh4) || v > maxCh4) {
                    maxCh4 = v;
                    maxName = p.path("location").asText().isEmpty() ? p.path("name").asText().replaceFirst("^\\d+", "")
                            : p.path("location").asText();
                }
            }
        }
        boolean cut = false;
        FlowPane relays = new FlowPane(6, 6);
        for (JsonNode k : r.get("relays")) {
            boolean power = k.path("power").asBoolean();
            cut |= !power;
            relays.getChildren().add(Ui.pill(k.path("id").asText() + (power ? " 供电" : " 断电"), power ? Ui.Tone.GREEN : Ui.Tone.RED));
        }
        FlowPane badges = new FlowPane(6, 6);
        badges.getChildren().add(!online ? Ui.pill("分站不通", Ui.Tone.RED) : alarm ? Ui.pill("报警", Ui.Tone.AMBER)
                : Ui.pill("通信正常", Ui.Tone.GREEN));
        badges.getChildren().addAll(relays.getChildren());
        HBox value = new HBox(4, Ui.label(Double.isNaN(maxCh4) ? "—" : String.format("%.2f", maxCh4), "tile-score"),
                Ui.label("%CH4", "tile-foot"));
        value.setAlignment(Pos.BASELINE_LEFT);
        Label peak = Ui.label("分站" + r.path("station").asText() + " · 峰值测点：" + maxName, "tile-foot");
        peak.setWrapText(true);
        peak.setMinHeight(Region.USE_PREF_SIZE);
        VBox t = new VBox(top, Ui.label(r.path("name").asText(), "tile-who"), value, badges, peak);
        t.getStyleClass().addAll("subnet-tile", !online || cut ? "tile-red" : alarm ? "tile-amber" : "tile-green");
        t.setOnMouseClicked(e -> onPick.accept(net));
        t.setStyle("-fx-cursor: hand;");
        return t;
    }
}
