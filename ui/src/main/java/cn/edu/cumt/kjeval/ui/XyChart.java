package cn.edu.cumt.kjeval.ui;

import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.scene.text.TextAlignment;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleUnaryOperator;

/**
 * 折线图（单一纵轴）：横轴为数值（如分站数），每个系列一条 2px 折线并带 8px 圆点；
 * 可画一条水平限值线（如巡检周期上限 20s）。系列不超过 3 条，同时显示图例和线尾直接标注；鼠标悬停显示数据点数值。
 */
public final class XyChart extends Region {
    /** 一条系列：名称与数据点（x, y）。 */
    public record Series(String name, List<double[]> points) {
    }

    private final Canvas canvas = new Canvas();
    private final Tooltip tip = new Tooltip();
    private final List<double[]> hits = new ArrayList<>();
    private final List<String> hitText = new ArrayList<>();
    private List<Series> series = List.of();
    private String xLabel = "";
    private String yLabel = "";
    private double limit = Double.NaN;
    private String limitLabel = "";

    public XyChart() {
        getChildren().add(canvas);
        setMinSize(300, 240);
        tip.setShowDelay(Duration.millis(60));
        canvas.setOnMouseMoved(e -> {
            for (int i = 0; i < hits.size(); i++) {
                double[] h = hits.get(i);
                if (Math.abs(e.getX() - h[0]) <= 9 && Math.abs(e.getY() - h[1]) <= 9) {
                    tip.setText(hitText.get(i));
                    tip.show(canvas, e.getScreenX() + 12, e.getScreenY() + 8);
                    return;
                }
            }
            tip.hide();
        });
        canvas.setOnMouseExited(e -> tip.hide());
    }

    public void setData(List<Series> s, String xLabel, String yLabel, double limit, String limitLabel) {
        this.series = s == null ? List.of() : List.copyOf(s);
        this.xLabel = xLabel;
        this.yLabel = yLabel;
        this.limit = limit;
        this.limitLabel = limitLabel;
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
        g.clearRect(0, 0, w, h);
        hits.clear();
        hitText.clear();
        if (w < 50 || h < 50) {
            return;
        }
        double left = 56;
        double right = 80;
        double top = 52;
        double bottom = 44;
        double pw = w - left - right;
        double ph = h - top - bottom;
        double xmin = Double.MAX_VALUE;
        double xmax = -Double.MAX_VALUE;
        double ymax = Double.isNaN(limit) ? 0 : limit;
        List<Double> xs = new ArrayList<>();
        for (Series s : series) {
            for (double[] p : s.points()) {
                xmin = Math.min(xmin, p[0]);
                xmax = Math.max(xmax, p[0]);
                ymax = Math.max(ymax, p[1]);
                if (!xs.contains(p[0])) {
                    xs.add(p[0]);
                }
            }
        }
        g.setFont(Font.font(12));
        if (xs.isEmpty()) {
            g.setFill(Palette.INK_MUTED);
            g.setTextAlign(TextAlignment.CENTER);
            g.fillText("暂无数据", w / 2, h / 2);
            return;
        }
        if (xmax == xmin) {
            xmax = xmin + 1;
        }
        double step = niceStep(ymax / 5);
        double ytop = Math.ceil(ymax * 1.08 / step) * step;
        final double fx0 = xmin;
        final double fx1 = xmax;
        DoubleUnaryOperator X = x -> left + (x - fx0) / (fx1 - fx0) * pw;
        DoubleUnaryOperator Y = y -> top + ph - y / ytop * ph;
        // 网格与纵轴刻度
        g.setTextBaseline(VPos.CENTER);
        g.setTextAlign(TextAlignment.RIGHT);
        for (double v = 0; v <= ytop + 1e-9; v += step) {
            double y = Y.applyAsDouble(v);
            g.setStroke(Palette.GRID);
            g.setLineWidth(1);
            g.strokeLine(left, y, left + pw, y);
            g.setFill(Palette.INK_2);
            g.fillText(fmt(v), left - 8, y);
        }
        g.setStroke(Palette.BORDER);
        g.strokeLine(left, top + ph, left + pw, top + ph);
        g.setTextAlign(TextAlignment.CENTER);
        g.setTextBaseline(VPos.TOP);
        xs.sort(Double::compare);
        for (double x : xs) {
            g.setFill(Palette.INK_2);
            g.fillText(fmt(x), X.applyAsDouble(x), top + ph + 6);
        }
        g.setFill(Palette.INK_MUTED);
        g.fillText(xLabel, left + pw / 2, top + ph + 24);
        g.setTextAlign(TextAlignment.LEFT);
        g.setTextBaseline(VPos.BOTTOM);
        g.fillText(yLabel, left - 40, top - 8);
        // 限值线
        if (!Double.isNaN(limit)) {
            double y = Y.applyAsDouble(limit);
            g.setStroke(Palette.CRITICAL);
            g.setLineWidth(1.5);
            g.setLineDashes(6, 4);
            g.strokeLine(left, y, left + pw, y);
            g.setLineDashes();
            g.setFill(Palette.CRITICAL);
            g.setTextBaseline(VPos.BOTTOM);
            g.setTextAlign(TextAlignment.RIGHT);
            g.setFont(Font.font(null, FontWeight.BOLD, 12));
            g.fillText(limitLabel, left + pw, y - 4);
            g.setFont(Font.font(12));
        }
        // 系列
        double legendX = left;
        List<double[]> endLabels = new ArrayList<>();
        for (int i = 0; i < series.size() && i < Palette.SERIES.length; i++) {
            Series s = series.get(i);
            Color c = Palette.SERIES[i];
            List<double[]> pts = new ArrayList<>(s.points());
            pts.sort((a, b) -> Double.compare(a[0], b[0]));
            g.setStroke(c);
            g.setLineWidth(2);
            for (int k = 1; k < pts.size(); k++) {
                g.strokeLine(X.applyAsDouble(pts.get(k - 1)[0]), Y.applyAsDouble(pts.get(k - 1)[1]),
                        X.applyAsDouble(pts.get(k)[0]), Y.applyAsDouble(pts.get(k)[1]));
            }
            for (double[] p : pts) {
                double px = X.applyAsDouble(p[0]);
                double py = Y.applyAsDouble(p[1]);
                g.setFill(Palette.SURFACE);
                g.fillOval(px - 6, py - 6, 12, 12);
                g.setFill(c);
                g.fillOval(px - 4, py - 4, 8, 8);
                hits.add(new double[]{px, py});
                hitText.add(s.name() + "\n" + xLabel + " " + fmt(p[0]) + "：" + fmt(p[1]) + " " + yLabel);
            }
            if (!pts.isEmpty()) {
                double[] last = pts.get(pts.size() - 1);
                endLabels.add(new double[]{i, Y.applyAsDouble(last[1]), last[1]});
            }
            // 图例（顶部一行）
            g.setFill(c);
            g.fillRoundRect(legendX, 12, 14, 4, 2, 2);
            g.setFill(Palette.INK);
            g.setTextAlign(TextAlignment.LEFT);
            g.setTextBaseline(VPos.CENTER);
            g.fillText(s.name(), legendX + 20, 14);
            legendX += 20 + textWidth(s.name()) + 28;
        }
        // 线尾直接标注（按纵坐标排开，避免重叠）
        endLabels.sort((a, b) -> Double.compare(a[1], b[1]));
        double prev = -1e9;
        for (double[] e : endLabels) {
            double y = Math.max(e[1], prev + 16);
            prev = y;
            g.setFill(Palette.INK_2);
            g.setTextAlign(TextAlignment.LEFT);
            g.setTextBaseline(VPos.CENTER);
            g.fillText(fmt(e[2]) + " " + yLabel, left + pw + 10, y);
        }
    }

    private static double textWidth(String t) {
        Text n = new Text(t);
        n.setFont(Font.font(12));
        return n.getLayoutBounds().getWidth();
    }

    private static double niceStep(double raw) {
        if (raw <= 0) {
            return 1;
        }
        double p = Math.pow(10, Math.floor(Math.log10(raw)));
        double f = raw / p;
        return (f <= 1 ? 1 : f <= 2 ? 2 : f <= 5 ? 5 : 10) * p;
    }

    private static String fmt(double v) {
        return Math.abs(v - Math.rint(v)) < 1e-9 ? String.valueOf((long) Math.rint(v)) : String.format("%.1f", v);
    }
}
