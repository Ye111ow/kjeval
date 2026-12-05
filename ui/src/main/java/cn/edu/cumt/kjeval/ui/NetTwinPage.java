package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.common.Packet;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import javafx.scene.control.TableView;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 网络孪生：按当前运行模式的实际绑定地址画出中心站、链路代理、分站拓扑，链路状态与注入的故障实时映射。 */
final class NetTwinPage implements Page {
    private final AppContext ctx;
    private final NetTwinView netTwin;
    private final TableView<JsonNode> linkTable = new TableView<>();

    NetTwinPage(AppContext ctx) {
        this.ctx = ctx;
        this.netTwin = new NetTwinView(ctx.mine.topology());
    }

    @Override
    public VBox view() {
        VBox topo = Ui.card(null, null, Ui.cardHead("通信网络孪生", "指派网段内的实际通信拓扑，链路状态与注入的故障实时映射"), netTwin);
        VBox.setVgrow(netTwin, Priority.ALWAYS);
        VBox.setVgrow(topo, Priority.ALWAYS);
        linkTable.getColumns().addAll(List.of(Tables.col("区域", 70, "region"),
                Tables.pillCol("链路", 110, n -> n.path("down").asBoolean() ? "断开" : n.path("frozen").asBoolean() ? "冻结" : "连通",
                        x -> x.equals("连通") ? Ui.Tone.GREEN : Ui.Tone.RED),
                Tables.col("延迟", 110, n -> n.path("latencyMs").asLong() == 0 ? "—" : n.path("latencyMs").asLong() + "±"
                        + n.path("jitterMs").asLong() + " ms"),
                Tables.col("限速", 100, n -> n.path("bandwidthBps").asLong() == 0 ? "—" : n.path("bandwidthBps").asLong() + " bit/s"),
                Tables.col("停顿", 80, n -> n.path("stalled").asBoolean() ? "停顿中" : "—"),
                Tables.col("待生效故障", 90, "pendingFaults"),
                Tables.col("活动连接", 80, "connections"),
                Tables.col("轮询成功率", 100, n -> n.has("polls") ? String.format("%.1f%%", 100.0 * n.path("polls").asLong()
                        / Math.max(1, n.path("polls").asLong() + n.path("failures").asLong())) : "—"),
                Tables.col("已收序号", 80, n -> n.has("lastSeq") ? String.valueOf(n.path("lastSeq").asLong()) : "—"),
                Tables.col("续传条数", 80, n -> n.has("resynced") ? String.valueOf(n.path("resynced").asLong()) : "—"),
                Tables.col("坏帧", 60, n -> n.has("badFrames") ? String.valueOf(n.path("badFrames").asLong()) : "—"),
                Tables.col("对时残差", 90, n -> n.has("clockResidualMs") ? n.path("clockResidualMs").asLong() + " ms" : "—")));
        linkTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        linkTable.setPrefHeight(170);
        VBox table = Ui.card(null, null, Ui.cardHead("链路与分站状态", "左侧为链路故障服务注入的故障，右侧为工作主机统计的轮询、续传、坏帧与对时"), linkTable);
        VBox body = new VBox(16, topo, table);
        return AppShell.page(Ui.pageHeader("网络孪生", "中心站主机 A/B、链路代理、井下分站之间的实时通信状态"), body);
    }

    @Override
    public void refresh() {
        ctx.api.run(() -> {
            Packet a = ctx.api.centerA().tryCall(Packet.of("STATUS"));
            Packet b = ctx.api.centerB().tryCall(Packet.of("STATUS"));
            boolean aActive = a != null && a.node("active").asBoolean();
            Packet standbyHist = (aActive ? ctx.api.centerB() : ctx.api.centerA()).tryCall(Packet.of("HIST_INFO"));
            return new Packet[]{a, b, ctx.api.link().tryCall(Packet.of("STATUS")), standbyHist};
        }, p -> {
            netTwin.setStandbySync(p[3] == null || !p[3].isOk() ? null : p[3].node("sync"));
            Map<Integer, String> names = new LinkedHashMap<>();
            ctx.mine.regions().forEach(r -> names.put(r.id(), r.name()));
            netTwin.update(p[0] == null ? null : p[0].header(), p[1] == null ? null : p[1].header(),
                    p[2] == null ? null : p[2].node("links"), names);
            if (p[2] != null) {
                // 链路故障服务状态与工作主机的分站统计按区域合并
                Packet act = p[0] != null && p[0].node("active").asBoolean() ? p[0] : p[1];
                Map<Integer, JsonNode> st = new LinkedHashMap<>();
                if (act != null && act.node("stations") != null) {
                    act.list("stations").forEach(x -> st.put(x.path("region").asInt(), x));
                }
                ArrayNode merged = Json.MAPPER.createArrayNode();
                for (JsonNode l : p[2].node("links")) {
                    ObjectNode o = l.deepCopy();
                    JsonNode x = st.get(l.path("region").asInt());
                    if (x != null) {
                        for (String k : List.of("polls", "failures", "lastSeq", "resynced", "badFrames", "clockResidualMs")) {
                            o.set(k, x.path(k));
                        }
                    }
                    merged.add(o);
                }
                Tables.setItems(linkTable, merged, "region");
            }
        });
    }
}
