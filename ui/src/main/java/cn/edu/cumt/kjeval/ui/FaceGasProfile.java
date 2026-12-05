package cn.edu.cumt.kjeval.ui;

import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 沿风流的甲烷分布：按风流经过的先后（工作面 T1 → 回风隅角 T0 → 回风巷 T2）每个测点一行，
 * 左侧为当前值条（0～2.0 %CH4，标出表19 报警、断电浓度），右侧为近 5 分钟走势。
 * 数值大小用单一品牌色表示；状态另用文字标出，不只靠颜色。
 */
final class FaceGasProfile extends Region {
    private static final double MAX = 2.0;
    private final Canvas canvas = new Canvas();
    private final Map<String, FaceTwinView.Point> points = new LinkedHashMap<>();
    private final Map<String, List<double[]>> trends = new LinkedHashMap<>();
    private static final String[] ORDER = {"T1", "T0", "T2"};
    private static final String[] WHERE = {"工作面", "回风隅角", "回风巷"};

    FaceGasProfile() {
        getChildren().add(canvas);
        setMinHeight(150);
        setPrefHeight(160);
        widthProperty().addListener((o, a, b) -> draw());
        heightProperty().addListener((o, a, b) -> draw());
    }

    void setPoint(FaceTwinView.Point p) {
        points.put(p.id(), p);
        draw();
    }

    void setTrend(String id, List<double[]> pts) {
        trends.put(id, new ArrayList<>(pts));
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
        if (w <= 0 || h <= 0) {
            return;
        }
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.setFill(Color.WHITE);
        g.fillRect(0, 0, w, h);
        double labelW = 150;
        double barX = labelW;
        double barW = Math.max(160, w * 0.36);
        double valX = barX + barW + 10;
        double sparkX = valX + 120;
        double sparkW = w - sparkX - 8;
        double rowH = (h - 22) / ORDER.length;
        // 表头
        text(g, "风流方向 ↓", 0, 9, Palette.INK_MUTED, 10.5, false, TextAlignment.LEFT);
        for (double v = 0; v <= MAX + 1e-9; v += 0.5) {
            double x = barX + v / MAX * barW;
            text(g, String.format("%.1f", v), x, 9, Palette.INK_MUTED, 10, false, TextAlignment.CENTER);
        }
        text(g, "近 5 分钟走势", sparkX, 9, Palette.INK_MUTED, 10.5, false, TextAlignment.LEFT);
        for (int i = 0; i < ORDER.length; i++) {
            FaceTwinView.Point p = points.get(ORDER[i]);
            double y0 = 22 + i * rowH;
            double cy = y0 + rowH / 2;
            if (i > 0) {
                g.setStroke(Palette.GRID);
                g.setLineWidth(1);
                g.strokeLine(0, y0, w, y0);
            }
            text(g, ORDER[i] + "  " + WHERE[i], 0, cy - 8, Palette.INK, 12.5, true, TextAlignment.LEFT);
            text(g, p == null ? "" : "报警 " + fmt(p.alarm()) + " · 断电 " + fmt(p.cut()), 0, cy + 10, Palette.INK_MUTED, 10.5, false,
                    TextAlignment.LEFT);
            // 底条与当前值
            g.setFill(Palette.GRID);
            g.fillRoundRect(barX, cy - 7, barW, 14, 7, 7);
            if (p != null && !Double.isNaN(p.value())) {
                double vw = Math.min(1, Math.max(0, p.value() / MAX)) * barW;
                g.setFill(Palette.SERIES[0]);
                g.fillRoundRect(barX, cy - 7, Math.max(4, vw), 14, 7, 7);
                tick(g, barX + p.alarm() / MAX * barW, cy, Palette.AMBER);
                tick(g, barX + p.cut() / MAX * barW, cy, Palette.CRITICAL);
                String st = (p.status() & 0x80) != 0 ? "故障" : p.value() >= p.cut() ? "断电" : p.value() >= p.alarm() ? "报警" : "正常";
                Color sc = st.equals("正常") ? Palette.GOOD : st.equals("报警") ? Palette.AMBER : Palette.CRITICAL;
                text(g, String.format("%.2f", p.value()), valX, cy, Palette.INK, 15, true, TextAlignment.LEFT);
                text(g, st, valX + 52, cy, sc, 12, true, TextAlignment.LEFT);
                spark(g, trends.get(ORDER[i]), sparkX, cy - rowH / 2 + 8, sparkW, rowH - 16, p.alarm());
            }
        }
    }

    private static void tick(GraphicsContext g, double x, double cy, Color c) {
        g.setStroke(c);
        g.setLineWidth(2);
        g.strokeLine(x, cy - 11, x, cy + 11);
    }

    private static void spark(GraphicsContext g, List<double[]> pts, double x, double y, double w, double h, double alarm) {
        if (pts == null || pts.size() < 2 || w < 40) {
            return;
        }
        double t0 = pts.get(0)[0];
        double t1 = pts.get(pts.size() - 1)[0];
        if (t1 <= t0) {
            return;
        }
        double hi = Math.max(alarm * 1.1, pts.stream().mapToDouble(p -> Double.isNaN(p[1]) ? 0 : p[1]).max().orElse(1));
        double ay = y + h - alarm / hi * h;
        g.setStroke(Palette.AMBER);
        g.setLineWidth(1);
        g.setLineDashes(4, 3);
        g.strokeLine(x, ay, x + w, ay);
        g.setLineDashes((double[]) null);
        g.setStroke(Palette.SERIES[0]);
        g.setLineWidth(2);
        g.beginPath();
        boolean first = true;
        for (double[] p : pts) {
            if (Double.isNaN(p[1])) {
                first = true;
                continue;
            }
            double px = x + (p[0] - t0) / (t1 - t0) * w;
            double py = y + h - p[1] / hi * h;
            if (first) {
                g.moveTo(px, py);
                first = false;
            } else {
                g.lineTo(px, py);
            }
        }
        g.stroke();
    }

    private static String fmt(double v) {
        return Double.isNaN(v) ? "—" : String.format("%.1f", v);
    }

    private static void text(GraphicsContext g, String s, double x, double y, Color c, double size, boolean bold, TextAlignment a) {
        g.setFill(c);
        g.setFont(Font.font(null, bold ? FontWeight.BOLD : FontWeight.NORMAL, size));
        g.setTextAlign(a);
        g.setTextBaseline(VPos.CENTER);
        g.fillText(s, x, y);
    }
}
