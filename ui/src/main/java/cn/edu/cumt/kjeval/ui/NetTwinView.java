package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.eval.link.LinkFaultService;
import cn.edu.cumt.kjeval.kj.model.Topology;
import com.fasterxml.jackson.databind.JsonNode;
import javafx.animation.AnimationTimer;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 通信网络孪生：把指派网段内的实际通信拓扑画成 2D 拓扑图——
 * 地面核心区（中心站主机 A/B、链路故障服务所在测评节点）→ 各井下区域链路代理（172.22.N.2）→ 井下分站（172.22.N.10）。
 * 链路状态由中心站轮询统计与链路故障服务状态实时映射：绿色正常，琥珀色有延迟或停顿，红色断开或冻结；
 * 工作主机到各链路的连线上有流动的数据点，速度随轮询节奏变化；备用主机与工作主机之间画心跳虚线。
 */
public final class NetTwinView extends Region {
    private final Canvas canvas = new Canvas();
    private final Topology topo;
    private JsonNode statusA;
    private JsonNode statusB;
    private final Map<Integer, JsonNode> links = new HashMap<>();
    private final Map<Integer, JsonNode> stations = new HashMap<>();
    private final Map<Integer, String> names = new HashMap<>();
    private double phase;
    private long last;

    public NetTwinView(Topology topo) {
        this.topo = topo;
        getChildren().add(canvas);
        setMinSize(600, 420);
        new AnimationTimer() {
            @Override
            public void handle(long now) {
                if (last != 0) {
                    phase = (phase + (now - last) / 1e9 * 0.35) % 1.0;
                }
                last = now;
                if (Ui.showing(NetTwinView.this)) {
                    draw();
                }
            }
        }.start();
    }

    public void update(JsonNode a, JsonNode b, JsonNode linkStatus, Map<Integer, String> regionNames) {
        statusA = a;
        statusB = b;
        names.clear();
        names.putAll(regionNames);
        links.clear();
        if (linkStatus != null) {
            linkStatus.forEach(l -> links.put(l.get("region").asInt(), l));
        }
        stations.clear();
        JsonNode act = a != null && a.path("active").asBoolean() ? a : b != null && b.path("active").asBoolean() ? b : null;
        if (act != null) {
            act.get("stations").forEach(s -> stations.put(s.get("region").asInt(), s));
        }
    }

    @Override
    protected void layoutChildren() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
    }

    private JsonNode syncB;

    /** 备用主机历史库同步状态（HIST_INFO.sync），可为 null。 */
    public void setStandbySync(JsonNode sync) {
        this.syncB = sync;
    }

    private void draw() {
        double w = canvas.getWidth();
        double h = canvas.getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.setFill(Color.WHITE);
        g.fillRect(0, 0, w, h);
        double nw = 230;
        double nh = 58;
        double zx = 20;
        double zw = nw + 70;
        double ux = zx + zw + 40;
        // 分区底色
        zone(g, zx, 20, zw, h - 40, topo.lab() ? "地面核心区 172.22.17.0/24" : "地面核心区（dev 模式：全部绑定 127.0.0.1）");
        zone(g, ux, 20, w - ux - 20, h - 40, topo.lab() ? "井下区域 172.22.18～36.0/24" : "井下区域（dev 模式：127.0.0.1，按端口区分）");
        boolean aActive = statusA != null && statusA.path("active").asBoolean();
        boolean bActive = statusB != null && statusB.path("active").asBoolean();
        double nx = zx + 24;
        double ay = 20 + (h - 40) * 0.16;
        double by = 20 + (h - 40) * 0.50;
        double ty = 20 + (h - 40) * 0.80;
        node(g, nx, ay, nw, nh, "中心站主机 A", topo.centerHost('A') + ":" + topo.centerApiPort('A'),
                statusA == null ? "离线" : aActive ? "工作主机 · 轮询各分站" : "备用主机", statusA == null ? Palette.CRITICAL : aActive ? Palette.GOOD : Palette.INK_MUTED);
        node(g, nx, by, nw, nh, "中心站主机 B", topo.centerHost('B') + ":" + topo.centerApiPort('B'),
                statusB == null ? "离线" : bActive ? "工作主机 · 轮询各分站" : "备用主机 · 复制台账与历史库",
                statusB == null ? Palette.CRITICAL : bActive ? Palette.GOOD : Palette.INK_MUTED);
        node(g, nx, ty, nw, nh, "测评节点", (topo.lab() ? "172.22.17.31" : "127.0.0.1") + ":" + LinkFaultService.API_PORT,
                "链路故障服务 · 管理各区域代理", Palette.SERIES[0]);
        // 主备之间：心跳与复制
        boolean bothUp = statusA != null && statusB != null;
        g.setStroke(bothUp ? Palette.INK_2 : Palette.CRITICAL);
        g.setLineDashes(4, 4);
        g.setLineWidth(1.4);
        g.strokeLine(nx + 36, ay + nh, nx + 36, by);
        g.setLineDashes((double[]) null);
        g.setStroke(Palette.SERIES[0]);
        g.setLineWidth(1.6);
        g.strokeLine(nx + 120, ay + nh, nx + 120, by);
        double my = (ay + nh + by) / 2;
        arrowHead(g, nx + 120, bActive ? ay + nh : by, !bActive);
        text(g, "心跳 500ms", nx + 42, my, Palette.INK_2, 10.5, false, TextAlignment.LEFT);
        long replicaAt = (aActive ? statusB : statusA) == null ? 0 : (aActive ? statusB : statusA).path("replicaAt").asLong();
        String rep = replicaAt > 0 ? String.format("复制 %.1fs 前", (System.currentTimeMillis() - replicaAt) / 1000.0) : "复制 —";
        text(g, rep, nx + 126, my - 9, Palette.SERIES[0], 10.5, true, TextAlignment.LEFT);
        String hist = syncB == null ? "历史库同步 —" : (syncB.path("caughtUp").asBoolean() ? "历史库已追平" : "历史库追赶中")
                + (syncB.has("verifyOk") ? (syncB.path("verifyOk").asBoolean() ? " · 校验一致" : " · 校验不一致") : "");
        text(g, hist, nx + 126, my + 9, Palette.SERIES[0], 10.5, false, TextAlignment.LEFT);
        double cx = aActive ? nx : nx;
        double cy = aActive ? ay : by;
        List<Integer> regions = new ArrayList<>(names.keySet());
        regions.sort(Integer::compare);
        int n = regions.size();
        double top = 64;
        double gap = (h - top - 60) / Math.max(1, n);
        double px = ux + (w - ux - 20) * 0.22;
        double sx = w - 20 - nw - 24;
        for (int i = 0; i < n; i++) {
            int r = regions.get(i);
            double py = top + gap * i + (gap - nh) / 2;
            JsonNode l = links.get(r);
            JsonNode s = stations.get(r);
            boolean down = l != null && l.path("down").asBoolean();
            boolean frozen = l != null && l.path("frozen").asBoolean();
            boolean slow = l != null && (l.path("latencyMs").asLong() > 0 || l.path("stalled").asBoolean()
                    || l.path("pendingFaults").asInt() > 0);
            boolean online = s != null && s.path("online").asBoolean();
            Color c = down || frozen || !online ? Palette.CRITICAL : slow ? Palette.AMBER : Palette.GOOD;
            if (aActive || bActive) {
                link(g, cx + nw, cy + nh / 2, px, py + nh / 2, c, !(down || frozen), i);
            }
            link(g, px + nw, py + nh / 2, sx, py + nh / 2, c, !(down || frozen), i + 3);
            if (i == 0) {
                text(g, "KJ 帧 · 每 2s 轮询", px + nw + 12, py + nh / 2 - 12, Palette.INK_MUTED, 10.5, false, TextAlignment.LEFT);
            }
            String fault = down ? "断开" : frozen ? "冻结（半开）" : l != null && l.path("stalled").asBoolean() ? "停顿"
                    : l != null && l.path("latencyMs").asLong() > 0 ? "延迟 " + l.path("latencyMs").asLong() + "±"
                    + l.path("jitterMs").asLong() + "ms" : l != null && l.path("pendingFaults").asInt() > 0 ? "消息级故障待生效" : "正常转发";
            node(g, px, py, nw, nh, "链路代理 · 区域" + r, topo.linkHost(r) + ":" + topo.linkPort(r), fault, c);
            String stat = s == null ? "无数据" : String.format("成功率 %.1f%% · 已收序号 %d · %.1fs 前应答", 100.0 * s.path("polls").asLong()
                    / Math.max(1, s.path("polls").asLong() + s.path("failures").asLong()), s.path("lastSeq").asLong(),
                    (System.currentTimeMillis() - s.path("lastReplyAt").asLong()) / 1000.0);
            node(g, sx, py, nw + 24, nh, "分站 " + names.get(r), topo.stationHost(r) + ":" + topo.stationDataPort(r), online ? stat : "分站不通",
                    online ? Palette.GOOD : Palette.CRITICAL);
        }
        // 测评节点管理各代理
        g.setStroke(Palette.SERIES[0]);
        g.setLineDashes(2, 4);
        g.setLineWidth(1.2);
        double lastPy = top + gap * (n - 1) + (gap - nh) / 2 + nh;
        g.strokeLine(nx + nw, ty + nh / 2, px + nw / 2, ty + nh / 2);
        g.strokeLine(px + nw / 2, ty + nh / 2, px + nw / 2, lastPy);
        g.setLineDashes((double[]) null);
        text(g, "控制接口 7300：断开、冻结、延迟、限速、消息级故障", px + nw / 2 + 8, ty + nh / 2 + 14, Palette.SERIES[0], 10.5, false,
                TextAlignment.LEFT);
        text(g, topo.lab() ? "区域 21～36：网段预留，未部署分站" : "dev 模式用于开发调试；lab 模式下各节点绑定 172.22.17～36 的真实地址",
                ux + 16, h - 34, Palette.INK_MUTED, 11, false, TextAlignment.LEFT);
    }

    private static void arrowHead(GraphicsContext g, double x, double y, boolean down) {
        double d = down ? -1 : 1;
        g.strokeLine(x, y, x - 5, y - 8 * d);
        g.strokeLine(x, y, x + 5, y - 8 * d);
    }

    private void link(GraphicsContext g, double x1, double y1, double x2, double y2, Color c, boolean flowing, int seed) {
        g.setStroke(c);
        g.setLineWidth(2);
        if (!flowing) {
            g.setLineDashes(6, 5);
        }
        double mx = (x1 + x2) / 2;
        g.beginPath();
        g.moveTo(x1, y1);
        g.bezierCurveTo(mx, y1, mx, y2, x2, y2);
        g.stroke();
        g.setLineDashes((double[]) null);
        if (flowing) {
            g.setFill(c);
            for (int k = 0; k < 3; k++) {
                double t = (phase + k / 3.0 + seed * 0.13) % 1.0;
                double u = 1 - t;
                double x = u * u * u * x1 + 3 * u * u * t * mx + 3 * u * t * t * mx + t * t * t * x2;
                double y = u * u * u * y1 + 3 * u * u * t * y1 + 3 * u * t * t * y2 + t * t * t * y2;
                g.fillOval(x - 3.5, y - 3.5, 7, 7);
            }
        }
    }

    private static void zone(GraphicsContext g, double x, double y, double w, double h, String title) {
        g.setFill(Color.web("#F8FAFC"));
        g.setStroke(Color.web("#E2E8F0"));
        g.fillRoundRect(x, y, w, h, 16, 16);
        g.strokeRoundRect(x, y, w, h, 16, 16);
        text(g, title, x + 16, y + 20, Palette.INK_2, 12.5, true, TextAlignment.LEFT);
    }

    private static void node(GraphicsContext g, double x, double y, double w, double h, String title, String ip, String state, Color c) {
        g.setFill(Color.WHITE);
        g.setStroke(Palette.BORDER);
        g.fillRoundRect(x, y, w, h, 12, 12);
        g.strokeRoundRect(x, y, w, h, 12, 12);
        g.setFill(c);
        g.fillRoundRect(x, y, 5, h, 4, 4);
        text(g, title, x + 14, y + 14, Palette.INK, 12.5, true, TextAlignment.LEFT);
        text(g, ip, x + 14, y + 31, Palette.INK_2, 11, false, TextAlignment.LEFT);
        text(g, state, x + 14, y + 46, c.equals(Palette.INK_MUTED) ? Palette.INK_2 : c, 11, false, TextAlignment.LEFT);
    }

    private static void text(GraphicsContext g, String s, double x, double y, Color c, double size, boolean bold, TextAlignment a) {
        g.setFill(c);
        g.setFont(Font.font(null, bold ? FontWeight.BOLD : FontWeight.NORMAL, size));
        g.setTextAlign(a);
        g.setTextBaseline(VPos.CENTER);
        g.fillText(s, x, y);
    }
}
