package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

import java.util.HashMap;
import java.util.Map;

/**
 * 智慧大屏中栏的“井下通风与安全监控一张图”（深色）：上部为地面核心区（主机 A/B、工业以太环网、链路故障服务），
 * 经主井下到井下环网，再分支到各井下区域；区域框显示分站地址、最高甲烷浓度及状态、断电器状态，进风与回风用箭头示意。
 * 分站不通时该支路画成红色虚线，断电或报警时区域框分别以红、琥珀色描边。
 */
public final class MineOverview extends Region {
    private static final Color BG = Color.web("#0F1B33");
    private static final Color INK = Color.web("#E2E8F0");
    private static final Color MUTED = Color.web("#7B8BA8");
    private static final Color LINE = Color.web("#3B82F6");
    private static final Color RING = Color.web("#2563EB");
    private static final Color OK = Color.web("#34D399");
    private static final Color WARN = Color.web("#FBBF24");
    private static final Color BAD = Color.web("#F87171");
    private static final Color FRESH = Color.web("#38BDF8");
    private static final Color RETURN = Color.web("#FB923C");

    private final Canvas canvas = new Canvas();
    private final MineConfig mine;
    private JsonNode regions;
    private boolean aActive;
    private boolean bActive;
    private boolean aUp;
    private boolean bUp;

    public MineOverview(MineConfig mine) {
        this.mine = mine;
        getChildren().add(canvas);
        setMinHeight(290);
        setPrefHeight(296);
    }

    /** @param snapshot SNAPSHOT 的 regions；aUp/bUp 主机是否可达，aActive/bActive 是否为工作主机 */
    public void update(JsonNode snapshot, boolean aUp, boolean aActive, boolean bUp, boolean bActive) {
        this.regions = snapshot;
        this.aUp = aUp;
        this.aActive = aActive;
        this.bUp = bUp;
        this.bActive = bActive;
        draw();
    }

    @Override
    protected void layoutChildren() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
        draw();
    }

    private void draw() {
        double w = canvas.getWidth();
        double h = canvas.getHeight();
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.setFill(BG);
        g.fillRect(0, 0, w, h);
        if (w < 100) {
            return;
        }
        // ---------------- 地面核心区
        text(g, "地面核心区  " + mine.topology().centerHost('A').replaceAll("\\.\\d+$", ".0/24") + "（工业以太环网）", 8, 12, MUTED, 12, false,
                TextAlignment.LEFT);
        double ringY = 46;
        g.setStroke(RING);
        g.setLineWidth(3);
        g.strokeLine(w * 0.08, ringY, w * 0.92, ringY);
        double[] hx = {w * 0.20, w * 0.50, w * 0.80};
        node(g, hx[0], ringY, 150, "中心站主机 A", aUp ? (aActive ? "工作" : "备用") : "离线", aUp ? (aActive ? OK : MUTED) : BAD);
        node(g, hx[1], ringY, 150, "链路故障服务", "测评节点 .31", LINE);
        node(g, hx[2], ringY, 150, "中心站主机 B", bUp ? (bActive ? "工作" : "热备") : "离线", bUp ? (bActive ? OK : MUTED) : BAD);

        // ---------------- 主井与井下环网
        double shaftX = w * 0.06;
        double busY = h * 0.42;
        g.setStroke(LINE);
        g.setLineWidth(2);
        g.setLineDashes();
        g.strokeLine(w * 0.08, ringY, shaftX, ringY);
        g.strokeLine(shaftX, ringY, shaftX, busY);
        text(g, "主井", shaftX - 6, (ringY + busY) / 2, MUTED, 11, false, TextAlignment.RIGHT);
        g.strokeLine(shaftX, busY, w * 0.96, busY);
        text(g, "井下工业以太环网（KJ 帧 / TCP，主从轮询 " + mine.pollMs() / 1000.0 + " s）", shaftX + 8, busY - 9, MUTED, 11, false,
                TextAlignment.LEFT);

        // ---------------- 各井下区域
        Map<Integer, JsonNode> byId = new HashMap<>();
        if (regions != null) {
            regions.forEach(r -> byId.put(r.get("region").asInt(), r));
        }
        int n = mine.regions().size();
        double gap = 14;
        double bw = (w * 0.96 - shaftX - 24 - gap * (n - 1)) / n;
        double by = busY + 30;
        double bh = h - by - 34;
        for (int i = 0; i < n; i++) {
            RegionConfig rc = mine.regions().get(i);
            JsonNode r = byId.get(rc.id());
            double bx = shaftX + 24 + i * (bw + gap);
            boolean online = r != null && r.path("online").asBoolean();
            double max = Double.NaN;
            boolean alarm = false;
            for (JsonNode p : r == null ? MissingNode.getInstance() : r.get("points")) {
                alarm |= (p.path("status").asInt() & 1) != 0;
                double v = p.path("value").asDouble(Double.NaN);
                if ("%CH4".equals(p.path("unit").asText()) && !Double.isNaN(v) && (Double.isNaN(max) || v > max)) {
                    max = v;
                }
            }
            StringBuilder relays = new StringBuilder();
            boolean cut = false;
            if (r != null) {
                for (JsonNode k : r.get("relays")) {
                    boolean power = k.path("power").asBoolean();
                    cut |= !power;
                    relays.append(relays.isEmpty() ? "" : "  ").append(k.path("id").asText()).append(power ? " 供电" : " 断电");
                }
            }
            Color state = !online ? BAD : cut ? BAD : alarm ? WARN : OK;
            // 分支
            double dx = bx + bw / 2;
            g.setStroke(online ? LINE : BAD);
            g.setLineWidth(2);
            if (online) {
                g.setLineDashes();
            } else {
                g.setLineDashes(6, 4);
            }
            g.strokeLine(dx, busY, dx, by);
            g.setLineDashes();
            g.setFill(Color.web("#13213D"));
            g.fillRoundRect(bx, by, bw, bh, 10, 10);
            g.setStroke(state);
            g.setLineWidth(1.5);
            g.strokeRoundRect(bx, by, bw, bh, 10, 10);
            text(g, rc.name(), bx + 10, by + 16, INK, 13, true, TextAlignment.LEFT);
            text(g, mine.topology().stationHost(rc.id()) + " · 分站" + rc.stationNo(), bx + 10, by + 34, MUTED, 11, false, TextAlignment.LEFT);
            text(g, Double.isNaN(max) ? "—" : String.format("%.2f", max), bx + 10, by + 60, state, 22, true, TextAlignment.LEFT);
            text(g, "%CH4  " + (!online ? "分站不通（就地闭锁）" : cut ? "断电" : alarm ? "超限报警" : "通信正常"), bx + 72, by + 62, state, 11.5,
                    false, TextAlignment.LEFT);
            text(g, relays.toString(), bx + 10, by + bh - 14, MUTED, 11, false, TextAlignment.LEFT);
        }
        // ---------------- 风流示意
        double fy = h - 14;
        arrow(g, shaftX + 24, fy, w * 0.46, FRESH);
        text(g, "进风", shaftX + 24, fy - 10, FRESH, 11, false, TextAlignment.LEFT);
        arrow(g, w * 0.54, fy, w * 0.96, RETURN);
        text(g, "回风", w * 0.96, fy - 10, RETURN, 11, false, TextAlignment.RIGHT);
    }

    private static void node(GraphicsContext g, double cx, double cy, double bw, String name, String state, Color c) {
        double bh = 34;
        g.setFill(Color.web("#13213D"));
        g.fillRoundRect(cx - bw / 2, cy - bh / 2, bw, bh, 8, 8);
        g.setStroke(c);
        g.setLineWidth(1.4);
        g.strokeRoundRect(cx - bw / 2, cy - bh / 2, bw, bh, 8, 8);
        g.setFill(c);
        g.fillOval(cx - bw / 2 + 9, cy - 4, 8, 8);
        text(g, name, cx - bw / 2 + 22, cy - 6, INK, 12, true, TextAlignment.LEFT);
        text(g, state, cx - bw / 2 + 22, cy + 9, c, 11, false, TextAlignment.LEFT);
    }

    private static void arrow(GraphicsContext g, double x1, double y, double x2, Color c) {
        g.setStroke(c);
        g.setLineWidth(2);
        g.setLineDashes(8, 5);
        g.strokeLine(x1, y, x2 - 8, y);
        g.setLineDashes();
        g.setFill(c);
        g.fillPolygon(new double[]{x2, x2 - 10, x2 - 10}, new double[]{y, y - 5, y + 5}, 3);
    }

    private static void text(GraphicsContext g, String s, double x, double y, Color c, double size, boolean bold, TextAlignment a) {
        g.setFill(c);
        g.setFont(Font.font(null, bold ? FontWeight.BOLD : FontWeight.NORMAL, size));
        g.setTextAlign(a);
        g.setTextBaseline(VPos.CENTER);
        g.fillText(s, x, y);
    }
}
