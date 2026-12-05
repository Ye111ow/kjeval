package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.kj.kb.KbGraph;
import cn.edu.cumt.kjeval.kj.kb.KbLibrary;
import javafx.geometry.Pos;
import javafx.geometry.VPos;
import javafx.scene.Cursor;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.scene.text.TextAlignment;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识关系图（以一个节点为中心的一跳邻域）：点击邻居节点即以它为中心展开，可以沿“规则 → 条款 → 预案 → 测评项”一路追溯。
 * 节点按类型着色（颜色已做色盲区分校验），并始终带文字标签与图例，不单靠颜色区分。
 */
final class KbGraphView {
    private static final List<String> ORDER = List.of("条款", "规则", "预案", "测评项", "地点", "角色", "测点类型", "级别", "出处");
    private static final Map<String, Color> COLOR = new LinkedHashMap<>();
    private static final int MAX = 26;

    static {
        COLOR.put("条款", Color.web("#2563EB"));
        COLOR.put("规则", Color.web("#EB6834"));
        COLOR.put("预案", Color.web("#1BAF7A"));
        COLOR.put("测评项", Color.web("#9333EA"));
        COLOR.put("本体", Color.web("#B7791F"));
        COLOR.put("出处/级别", Color.web("#64748B"));
    }

    private record Placed(KbGraph.Node node, String rel, double x, double y, double w, double h) {
    }

    private final KbLibrary lib;
    private final Canvas canvas = new Canvas();
    private final Pane holder = new Pane(canvas);
    private final TextField go = new TextField();
    private final Label info = Ui.label("", "card-sub");
    private final Deque<String> history = new ArrayDeque<>();
    private final Tooltip tip = new Tooltip();
    private final List<Placed> placed = new ArrayList<>();
    private String center = "R:KB-CH4-001";

    KbGraphView(KbLibrary lib) {
        this.lib = lib;
    }

    VBox view() {
        go.setPromptText("节点编号：KB-CH4-001、GZ2025#197、PB-CH4、E7 …");
        go.setOnAction(e -> jump(go.getText()));
        HBox.setHgrow(go, Priority.ALWAYS);
        Button back = new Button("返回");
        back.setOnAction(e -> {
            if (!history.isEmpty()) {
                center = history.pop();
                draw();
            }
        });
        HBox legend = new HBox(14);
        legend.setAlignment(Pos.CENTER_LEFT);
        COLOR.forEach((k, c) -> {
            Circle dot = new Circle(5, c);
            HBox item = new HBox(5, dot, Ui.label(k, "card-sub"));
            item.setAlignment(Pos.CENTER_LEFT);
            legend.getChildren().add(item);
        });
        HBox bar = new HBox(10, go, back);
        bar.setAlignment(Pos.CENTER_LEFT);
        canvas.widthProperty().bind(holder.widthProperty());
        canvas.heightProperty().bind(holder.heightProperty());
        canvas.widthProperty().addListener((o, a, b) -> draw());
        canvas.heightProperty().addListener((o, a, b) -> draw());
        holder.setMinHeight(0);
        holder.setPrefHeight(520);
        canvas.setOnMouseClicked(e -> {
            Placed p = at(e.getX(), e.getY());
            if (p != null) {
                history.push(center);
                center = p.node().id();
                draw();
            }
        });
        canvas.setOnMouseMoved(e -> {
            Placed p = at(e.getX(), e.getY());
            canvas.setCursor(p == null ? Cursor.DEFAULT : Cursor.HAND);
            if (p == null) {
                Tooltip.uninstall(canvas, tip);
            } else {
                tip.setText(p.node().type() + "：" + p.node().label() + (p.node().detail().isEmpty() ? "" : "\n" + p.node().detail())
                        + "\n关系：" + p.rel() + "（点击展开）");
                Tooltip.install(canvas, tip);
            }
        });
        Map<String, Integer> nc = lib.graph().nodeCounts();
        Map<String, Integer> ec = lib.graph().edgeCounts();
        Label stats = Ui.label("节点 " + nc.values().stream().mapToInt(Integer::intValue).sum() + " 个 " + nc
                + "；边 " + ec.values().stream().mapToInt(Integer::intValue).sum() + " 条 " + ec, "card-sub");
        stats.setWrapText(true);
        VBox card = Ui.card(null, null, Ui.cardHead("知识关系图", "以一个节点为中心显示直接关联；点击节点沿关系继续展开，悬停看详情", bar),
                legend, info, holder, stats);
        VBox.setVgrow(holder, Priority.ALWAYS);
        card.setMinHeight(0);
        VBox box = new VBox(card);
        VBox.setVgrow(card, Priority.ALWAYS);
        return box;
    }

    /** 以某节点为中心（如 "R:KB-CH4-001"、"C:GZ2025#197"）。 */
    void focus(String nodeId) {
        if (lib.graph().get(nodeId) != null) {
            if (!nodeId.equals(center)) {
                history.push(center);
            }
            center = nodeId;
            draw();
        }
    }

    private void jump(String text) {
        String t = text == null ? "" : text.strip();
        for (String prefix : List.of("R:", "C:", "P:", "T:", "S:", "L:", "O:", "K:", "V:", "")) {
            if (lib.graph().get(prefix + t) != null) {
                focus(prefix + t);
                return;
            }
        }
        info.setText("没有节点“" + t + "”");
    }

    private Placed at(double x, double y) {
        for (Placed p : placed) {
            if (Math.abs(x - p.x()) <= p.w() / 2 && Math.abs(y - p.y()) <= p.h() / 2) {
                return p;
            }
        }
        return null;
    }

    private static Color colorOf(String type) {
        return switch (type) {
            case "条款", "规则", "预案", "测评项" -> COLOR.get(type);
            case "地点", "角色", "测点类型" -> COLOR.get("本体");
            default -> COLOR.get("出处/级别");
        };
    }

    private void draw() {
        double w = canvas.getWidth();
        double h = canvas.getHeight();
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.setFill(Palette.SURFACE);
        g.fillRect(0, 0, w, h);
        placed.clear();
        KbGraph.Node c = lib.graph().get(center);
        if (c == null || w < 50 || h < 50) {
            return;
        }
        List<KbGraph.Edge> edges = new ArrayList<>(lib.graph().around(center));
        edges.sort(Comparator.comparingInt((KbGraph.Edge e) -> {
            KbGraph.Node n = lib.graph().get(e.from().equals(center) ? e.to() : e.from());
            int i = ORDER.indexOf(n.type());
            return i < 0 ? 99 : i;
        }).thenComparing(e -> e.from().equals(center) ? e.to() : e.from()));
        int hidden = Math.max(0, edges.size() - MAX);
        List<KbGraph.Edge> shown = edges.subList(0, Math.min(MAX, edges.size()));
        info.setText(c.type() + "：" + c.label() + "，直接关联 " + edges.size() + " 个" + (hidden > 0 ? "（显示前 " + MAX + " 个）" : ""));
        double cx = w / 2;
        double cy = h / 2;
        double rx = w / 2 - 110;
        double ry = h / 2 - 40;
        int n = shown.size();
        Font f = Font.font(12);
        for (int i = 0; i < n; i++) {
            KbGraph.Edge e = shown.get(i);
            boolean out = e.from().equals(center);
            KbGraph.Node nb = lib.graph().get(out ? e.to() : e.from());
            double ang = -Math.PI / 2 + 2 * Math.PI * i / Math.max(1, n);
            double x = cx + rx * Math.cos(ang);
            double y = cy + ry * Math.sin(ang);
            String text = shorten(nb.label(), 16);
            double tw = textWidth(text, f) + 20;
            placed.add(new Placed(nb, out ? e.rel() + " →" : "← " + e.rel(), x, y, tw, 26));
            g.setStroke(Color.web("#CBD5E1"));
            g.setLineWidth(1.5);
            g.strokeLine(cx, cy, x, y);
            double lx = cx + (x - cx) * 0.55;
            double ly = cy + (y - cy) * 0.55;
            String rel = out ? e.rel() : "被" + e.rel();
            Font lf = Font.font(11);
            double lw = textWidth(rel, lf) + 8;
            g.setFill(Palette.SURFACE);
            g.fillRect(lx - lw / 2, ly - 8, lw, 16);
            g.setFill(Palette.INK_MUTED);
            g.setFont(lf);
            g.setTextAlign(TextAlignment.CENTER);
            g.setTextBaseline(VPos.CENTER);
            g.fillText(rel, lx, ly);
        }
        for (Placed p : placed) {
            Color col = colorOf(p.node().type());
            g.setFill(col.interpolate(Color.WHITE, 0.88));
            g.fillRoundRect(p.x() - p.w() / 2, p.y() - p.h() / 2, p.w(), p.h(), 10, 10);
            g.setStroke(col);
            g.setLineWidth(2);
            g.strokeRoundRect(p.x() - p.w() / 2, p.y() - p.h() / 2, p.w(), p.h(), 10, 10);
            g.setFill(Palette.INK);
            g.setFont(f);
            g.setTextAlign(TextAlignment.CENTER);
            g.setTextBaseline(VPos.CENTER);
            g.fillText(shorten(p.node().label(), 16), p.x(), p.y());
        }
        Font cf = Font.font(null, FontWeight.BOLD, 13);
        String ct = shorten(c.label(), 22);
        double cw = textWidth(ct, cf) + 28;
        g.setFill(colorOf(c.type()));
        g.fillRoundRect(cx - cw / 2, cy - 18, cw, 36, 14, 14);
        g.setFill(Color.WHITE);
        g.setFont(cf);
        g.fillText(ct, cx, cy);
        if (hidden > 0) {
            g.setFill(Palette.INK_MUTED);
            g.setFont(Font.font(11));
            g.setTextAlign(TextAlignment.RIGHT);
            g.fillText("另有 " + hidden + " 个关联未画出", w - 12, h - 12);
        }
    }

    private static String shorten(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n - 1) + "…";
    }

    private static double textWidth(String s, Font f) {
        Text t = new Text(s);
        t.setFont(f);
        return t.getLayoutBounds().getWidth();
    }

    Region node() {
        return holder;
    }
}
