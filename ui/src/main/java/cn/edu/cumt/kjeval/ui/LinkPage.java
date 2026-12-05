package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.proxy.ProxyEvent;
import com.fasterxml.jackson.databind.JsonNode;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 链路与故障注入：对所选区域的分站链路手动注入故障，下方实时显示代理记录的帧收发时序。 */
final class LinkPage implements Page {
    private final AppContext ctx;
    private final ComboBox<String> lkRegion = new ComboBox<>();
    private final FlowPane linkState = new FlowPane(8, 8);
    private final TimelineView linkTimeline = new TimelineView();

    LinkPage(AppContext ctx) {
        this.ctx = ctx;
    }

    @Override
    public VBox view() {
        for (RegionConfig r : ctx.mine.regions()) {
            lkRegion.getItems().add(AppContext.regionLabel(r));
        }
        lkRegion.getSelectionModel().select(0);
        lkRegion.setOnAction(e -> refresh());
        FlowPane buttons = new FlowPane(10, 10,
                linkButton("断开链路", "DOWN", Map.of("on", "true"), true),
                linkButton("恢复链路", "DOWN", Map.of("on", "false"), false),
                linkButton("冻结（半开）", "FREEZE", Map.of("on", "true"), true),
                linkButton("解除冻结", "FREEZE", Map.of("on", "false"), false),
                linkButton("停顿 3 秒", "STALL", Map.of("ms", "3000"), true),
                linkButton("延迟 300±200ms", "LATENCY", Map.of("ms", "300", "jitter", "200"), true),
                linkButton("取消延迟", "LATENCY", Map.of("ms", "0", "jitter", "0"), false),
                linkButton("限速 2400bit/s", "BANDWIDTH", Map.of("bps", "2400"), true),
                linkButton("取消限速", "BANDWIDTH", Map.of("bps", "0"), false),
                linkButton("应答帧拆包 ×6", "MSG_FAULT", Map.of("type", "SPLIT", "direction", "DOWN", "offset", "7",
                        "delayMs", "300", "messages", "6"), true),
                linkButton("逐字节 ×2", "MSG_FAULT", Map.of("type", "BYTEWISE", "direction", "DOWN", "delayMs", "5",
                        "messages", "2"), true),
                linkButton("清除全部故障", "CLEAR", Map.of(), false));
        VBox ctl = Ui.card(null, null, Ui.cardHead("故障注入", "作用于所选区域“分站—中心站”链路上的故障注入代理"), linkState, buttons);
        VBox tl = Ui.card(null, null, Ui.cardHead("链路消息时序", "代理记录的最近 30 秒帧收发与注入的故障"), linkTimeline);
        VBox.setVgrow(linkTimeline, Priority.ALWAYS);
        VBox.setVgrow(tl, Priority.ALWAYS);
        VBox body = new VBox(16, ctl, tl);
        HBox tools = new HBox(10, Ui.label("区域", "field-label"), lkRegion);
        tools.setAlignment(Pos.CENTER_LEFT);
        return AppShell.page(Ui.pageHeader("链路与故障注入", "手动注入链路故障，观察监控系统的反应（测评任务会自动完成同样的操作并计时）", tools), body);
    }

    private Button linkButton(String text, String op, Map<String, String> a, boolean fault) {
        Button b = new Button(text);
        if (fault) {
            b.getStyleClass().add("btn-danger");
        }
        b.setOnAction(e -> {
            int region = ctx.selectedRegion(lkRegion).id();
            ctx.api.run(() -> {
                Packet p = Packet.of(op).put("region", region);
                a.forEach(p::put);
                return ctx.api.link().call(p).orThrow();
            }, p -> {
                ctx.toast.setText("已执行：" + text + "（区域" + region + "）");
                refresh();
            });
        });
        return b;
    }

    @Override
    public void refresh() {
        int region = ctx.selectedRegion(lkRegion).id();
        ctx.api.run(() -> {
            Packet st = ctx.api.link().tryCall(Packet.of("STATUS"));
            Packet ev = ctx.api.link().tryCall(Packet.of("EVENTS").put("region", region)
                    .put("since", System.currentTimeMillis() - 30_000));
            return new Packet[]{st, ev};
        }, p -> {
            linkState.getChildren().clear();
            if (p[0] == null) {
                linkState.getChildren().add(Ui.pill("链路故障服务未连接", Ui.Tone.RED));
                return;
            }
            for (JsonNode l : p[0].node("links")) {
                if (l.get("region").asInt() == region) {
                    linkState.getChildren().addAll(
                            l.get("down").asBoolean() ? Ui.pill("链路断开", Ui.Tone.RED) : Ui.pill("链路连通", Ui.Tone.GREEN),
                            l.get("frozen").asBoolean() ? Ui.pill("冻结（半开）", Ui.Tone.RED) : Ui.pill("正常转发", Ui.Tone.GREEN),
                            l.path("bandwidthBps").asLong() > 0 ? Ui.pill("限速 " + l.path("bandwidthBps").asLong() + "bit/s",
                                    Ui.Tone.AMBER) : Ui.pill("不限速", Ui.Tone.GRAY),
                            Ui.pill("活动连接 " + l.get("connections").asInt(), Ui.Tone.BLUE));
                }
            }
            if (p[1] != null) {
                List<ProxyEvent> evs = new ArrayList<>();
                for (JsonNode e : p[1].node("events")) {
                    evs.add(Json.convert(e, ProxyEvent.class));
                }
                linkTimeline.show(evs.size() > 120 ? evs.subList(evs.size() - 120, evs.size()) : evs, true, p[1].num("start", 0));
            }
        });
    }
}
