package cn.edu.cumt.kjeval.ui;

import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.Region;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 分类条形图：每个类别一行，横向条形表示 0~100 的数值（如各类测评项通过率），多组数据在同一基线上分组对比。
 * 两个及以上版本时显示图例；条末标注数值；鼠标悬停显示该条的完整信息。
 */
public final class ProfileChart extends Region {
    private ChartTheme theme = ChartTheme.LIGHT;

    /** 切换配色（智慧大屏用深色）。 */
    public void setTheme(ChartTheme t) {
        this.theme = t;
        draw();
    }

    /** 一个版本的画像。 */
    public record Series(String label, Map<String, Double> profile) {
    }

    private static final double LABEL_W = 92;
    private static final double BAR_GAP = 2;
    private final Canvas canvas = new Canvas();
    private final Tooltip tip = new Tooltip();
    private final List<double[]> hitBoxes = new ArrayList<>();
    private final List<String> hitTexts = new ArrayList<>();
    private List<Series> series = List.of();
    private String title = "健壮性画像";

    /** 单个版本时条形更粗；多版本对比时收紧，保证 8 个类别都能放下。 */
    private double barH() {
        return series.size() >= 2 ? 9 : categories().size() > 8 ? 10 : 12;
    }

    private double rowPad() {
        return series.size() >= 2 ? 10 : categories().size() > 8 ? 9 : 14;
    }

    public ProfileChart() {
        getChildren().add(canvas);
        setMinSize(200, 220);
        tip.setShowDelay(Duration.millis(80));
        canvas.setOnMouseMoved(e -> {
            for (int i = 0; i < hitBoxes.size(); i++) {
                double[] b = hitBoxes.get(i);
                if (e.getX() >= b[0] && e.getX() <= b[2] && e.getY() >= b[1] - 2 && e.getY() <= b[3] + 2) {
                    tip.setText(hitTexts.get(i));
                    tip.show(canvas, e.getScreenX() + 12, e.getScreenY() + 8);
                    return;
                }
            }
            tip.hide();
        });
        canvas.setOnMouseExited(e -> tip.hide());
    }

    public void setSeries(String title, List<Series> s) {
        this.title = title;
        this.series = s.size() > 3 ? s.subList(s.size() - 3, s.size()) : s;
        requestLayout();
        draw();
    }

    @Override
    protected void layoutChildren() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
        draw();
    }

    @Override
    protected double computePrefHeight(double width) {
        int rows = categories().size();
        int n = Math.max(1, series.size());
        return (title == null ? 10 : 34) + (series.size() >= 2 ? 18 : 0) + rows * (n * (barH() + BAR_GAP) + rowPad()) + 30;
    }

    private List<String> categories() {
        Set<String> set = new LinkedHashSet<>();
        for (Series s : series) {
            set.addAll(s.profile().keySet());
        }
        return new ArrayList<>(set);
    }

    private void draw() {
        double w = canvas.getWidth();
        double h = canvas.getHeight();
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.setFill(theme.surface());
        g.fillRect(0, 0, w, h);
        hitBoxes.clear();
        hitTexts.clear();
        g.setTextBaseline(VPos.CENTER);
        g.setTextAlign(TextAlignment.LEFT);
        double top = 10;
        if (title != null) {
            g.setFill(theme.ink());
            g.setFont(Font.font(null, FontWeight.BOLD, 14));
            g.fillText(title, 8, 14);
            top = 34;
        }
        if (series.isEmpty()) {
            g.setFont(Font.font(12));
            g.setFill(theme.muted());
            g.fillText("暂无评测结果", 8, top + 10);
            return;
        }
        if (series.size() >= 2) {
            double x = 8;
            g.setFont(Font.font(12));
            for (int i = 0; i < series.size(); i++) {
                g.setFill(theme.series()[i]);
                g.fillRoundRect(x, top - 5, 10, 10, 3, 3);
                g.setFill(theme.ink2());
                g.fillText(series.get(i).label(), x + 16, top);
                x += 24 + series.get(i).label().length() * 8 + 18;
            }
            top += 18;
        }
        double plotX = 8 + LABEL_W;
        double plotW = Math.max(60, w - plotX - 46);
        List<String> cats = categories();
        int n = series.size();
        double rowH = n * (barH() + BAR_GAP) + rowPad();
        double bh = barH();
        double fit = (h - top - 22) / Math.max(1, categories().size());
        if (fit < rowH) {                  // 高度不够时等比压缩行高与条高，保证全部类别可见
            bh = Math.max(4, barH() * fit / rowH);
            rowH = fit;
        }
        double plotBottom = top + cats.size() * rowH;
        g.setFont(Font.font(11));
        g.setTextAlign(TextAlignment.CENTER);
        for (int t = 0; t <= 100; t += 25) {
            double x = plotX + plotW * t / 100.0;
            g.setStroke(t == 0 ? theme.border() : theme.grid());
            g.setLineWidth(1);
            g.strokeLine(x, top, x, plotBottom);
            g.setFill(theme.muted());
            g.fillText(String.valueOf(t), x, plotBottom + 10);
        }
        for (int r = 0; r < cats.size(); r++) {
            String c = cats.get(r);
            double y0 = top + r * rowH + (rowH - n * (bh + BAR_GAP)) / 2;
            g.setTextAlign(TextAlignment.RIGHT);
            g.setFont(Font.font(Math.min(12, rowH * 0.92)));
            g.setFill(theme.ink());
            g.fillText(c, plotX - 8, y0 + n * (bh + BAR_GAP) / 2 - 1);
            for (int i = 0; i < n; i++) {
                Double v = series.get(i).profile().get(c);
                double y = y0 + i * (bh + BAR_GAP);
                if (v == null) {
                    continue;
                }
                double bw = Math.max(2, plotW * v / 100.0);
                g.setFill(theme.series()[i]);
                g.fillRoundRect(plotX, y, bw, bh, 4, 4);
                g.fillRect(plotX, y, Math.min(bw, 4), bh);
                g.setTextAlign(TextAlignment.LEFT);
                g.setFont(Font.font(11));
                g.setFill(theme.ink2());
                g.fillText(fmt(v), plotX + bw + 4, y + bh / 2);
                hitBoxes.add(new double[]{plotX, y, plotX + Math.max(bw, 24), y + bh});
                hitTexts.add(series.get(i).label() + " · " + c + "：" + fmt(v) + "%");
            }
        }
    }

    private static String fmt(double v) {
        return v == Math.rint(v) ? String.valueOf((int) v) : String.format("%.1f", v);
    }
}
