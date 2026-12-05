package cn.edu.cumt.kjeval.ui;

import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

import java.util.Arrays;
import java.util.function.DoubleUnaryOperator;

/**
 * 推演响应曲线：横轴为工作面风阻倍数（1～3），纵轴为推演的回风巷甲烷浓度；红色虚线为断电浓度，
 * 竖线标出当前情景。单一系列，用品牌色。
 */
final class VentResponseChart extends Region {
    private final Canvas canvas = new Canvas();
    private double[] xs = new double[0];
    private double[] ys = new double[0];
    private double current = 1;
    private double cut = Double.NaN;

    VentResponseChart() {
        getChildren().add(canvas);
        setMinHeight(100);
        setPrefHeight(110);
    }

    void set(double[] xs, double[] ys, double current, double cut) {
        this.xs = xs;
        this.ys = ys;
        this.current = current;
        this.cut = cut;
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
        if (xs.length < 2) {
            return;
        }
        double l = 40;
        double r = w - 10;
        double t = 10;
        double b = h - 22;
        double ymax = Arrays.stream(ys).filter(v -> !Double.isNaN(v)).max().orElse(1);
        double ymin = Arrays.stream(ys).filter(v -> !Double.isNaN(v)).min().orElse(0);
        double hi = Math.max(Double.isNaN(cut) ? ymax : cut * 1.08, ymax * 1.05);
        double lo = Math.max(0, Math.floor(ymin * 0.9 * 10) / 10);
        DoubleUnaryOperator px = x -> l + (x - xs[0]) / (xs[xs.length - 1] - xs[0]) * (r - l);
        DoubleUnaryOperator py = y -> b - (y - lo) / (hi - lo) * (b - t);
        g.setStroke(Palette.GRID);
        g.setLineWidth(1);
        for (int i = 0; i <= 3; i++) {
            double v = lo + (hi - lo) * i / 3;
            g.strokeLine(l, py.applyAsDouble(v), r, py.applyAsDouble(v));
            text(g, String.format("%.2f", v), l - 6, py.applyAsDouble(v), Palette.INK_MUTED, 10, TextAlignment.RIGHT);
        }
        for (double x = 1; x <= 3.001; x += 0.5) {
            text(g, String.format("%.1f×", x), px.applyAsDouble(x), b + 12, Palette.INK_MUTED, 10, TextAlignment.CENTER);
        }
        if (!Double.isNaN(cut)) {
            double cy = py.applyAsDouble(cut);
            g.setStroke(Palette.CRITICAL);
            g.setLineDashes(5, 4);
            g.strokeLine(l, cy, r, cy);
            g.setLineDashes((double[]) null);
            text(g, "断电 " + cut, r - 2, cy - 8, Palette.CRITICAL, 10, TextAlignment.RIGHT);
        }
        g.setStroke(Palette.SERIES[0]);
        g.setLineWidth(2);
        g.beginPath();
        for (int i = 0; i < xs.length; i++) {
            double x = px.applyAsDouble(xs[i]);
            double y = py.applyAsDouble(ys[i]);
            if (i == 0) {
                g.moveTo(x, y);
            } else {
                g.lineTo(x, y);
            }
        }
        g.stroke();
        // 当前情景
        double cx = px.applyAsDouble(current);
        int k = 0;
        while (k < xs.length - 1 && xs[k + 1] <= current) {
            k++;
        }
        double cyv = ys[k];
        g.setStroke(Palette.INK_2);
        g.setLineWidth(1);
        g.setLineDashes(3, 3);
        g.strokeLine(cx, t, cx, b);
        g.setLineDashes((double[]) null);
        g.setFill(Color.WHITE);
        g.fillOval(cx - 6, py.applyAsDouble(cyv) - 6, 12, 12);
        g.setFill(Palette.SERIES[0]);
        g.fillOval(cx - 4, py.applyAsDouble(cyv) - 4, 8, 8);
    }

    private static void text(GraphicsContext g, String s, double x, double y, Color c, double size, TextAlignment a) {
        g.setFill(c);
        g.setFont(Font.font(null, FontWeight.NORMAL, size));
        g.setTextAlign(a);
        g.setTextBaseline(VPos.CENTER);
        g.fillText(s, x, y);
    }
}
