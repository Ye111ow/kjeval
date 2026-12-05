package cn.edu.cumt.kjeval.ui;

import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 实时曲线：多个测点共用一条纵轴（同一单位），叠加报警门限（琥珀虚线）与断电门限（红色虚线），
 * 两条及以上曲线显示图例，曲线末端标注当前值，鼠标悬停显示十字线与各曲线在该时刻的数值。
 */
public final class TrendChart extends Region {
    private ChartTheme theme = ChartTheme.LIGHT;

    /** 切换配色（智慧大屏用深色）。 */
    public void setTheme(ChartTheme t) {
        this.theme = t;
        draw();
    }

    /** 一条曲线。 */
    public record Series(String name, Color color, List<double[]> points) {
    }

    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm:ss");
    private final Canvas canvas = new Canvas();
    private List<Series> series = List.of();
    private double alarm = Double.NaN;
    private double cut = Double.NaN;
    private String unit = "";
    private double hoverX = -1;

    public TrendChart() {
        getChildren().add(canvas);
        setMinSize(300, 220);
        canvas.setOnMouseMoved(e -> {
            hoverX = e.getX();
            draw();
        });
        canvas.setOnMouseExited(e -> {
            hoverX = -1;
            draw();
        });
    }

    public void set(List<Series> s, double alarm, double cut, String unit) {
        this.series = s;
        this.alarm = alarm;
        this.cut = cut;
        this.unit = unit;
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
        g.setFill(theme.surface());
        g.fillRect(0, 0, w, h);
        if (series.isEmpty() || series.stream().allMatch(s -> s.points().isEmpty())) {
            g.setFill(theme.muted());
            g.setFont(Font.font(12));
            g.setTextBaseline(VPos.CENTER);
            g.fillText("暂无数据", 12, 24);
            return;
        }
        double tMin = Double.MAX_VALUE;
        double tMax = -Double.MAX_VALUE;
        double vMax = Double.isNaN(cut) ? (Double.isNaN(alarm) ? 0 : alarm) : cut;
        for (Series s : series) {
            for (double[] p : s.points()) {
                tMin = Math.min(tMin, p[0]);
                tMax = Math.max(tMax, p[0]);
                if (!Double.isNaN(p[1])) {
                    vMax = Math.max(vMax, p[1]);
                }
            }
        }
        vMax = niceCeil(vMax * 1.15);
        double left = 52;
        double right = w - 70;
        double top = series.size() >= 2 ? 34 : 14;
        double bottom = h - 26;
        // 网格与纵轴
        g.setFont(Font.font(11));
        g.setTextBaseline(VPos.CENTER);
        g.setTextAlign(TextAlignment.RIGHT);
        for (int i = 0; i <= 4; i++) {
            double v = vMax * i / 4;
            double y = bottom - (bottom - top) * i / 4;
            g.setStroke(i == 0 ? theme.border() : theme.grid());
            g.setLineWidth(1);
            g.strokeLine(left, y, right, y);
            g.setFill(theme.muted());
            g.fillText(String.format("%.2f", v), left - 6, y);
        }
        // 时间轴
        g.setTextAlign(TextAlignment.CENTER);
        for (int i = 0; i <= 4; i++) {
            double t = tMin + (tMax - tMin) * i / 4;
            double x = left + (right - left) * i / 4;
            g.setFill(theme.muted());
            g.fillText(LocalTime.ofInstant(Instant.ofEpochMilli((long) t), ZoneId.systemDefault()).format(HM), x, bottom + 14);
        }
        final double t0 = tMin;
        final double span = Math.max(1, tMax - tMin);
        final double vm = vMax;
        // 门限
        if (!Double.isNaN(alarm) && !Double.isNaN(cut) && Math.abs(alarm - cut) < 1e-9) {
            threshold(g, cut, Palette.CRITICAL, "报警=断电 " + fmt(cut), left, right, top, bottom, vm);
        } else {
            threshold(g, alarm, Palette.AMBER, "报警 " + fmt(alarm), left, right, top, bottom, vm);
            threshold(g, cut, Palette.CRITICAL, "断电 " + fmt(cut), left, right, top, bottom, vm);
        }
        // 曲线
        for (Series s : series) {
            g.setStroke(s.color());
            g.setLineWidth(2);
            g.beginPath();
            boolean pen = false;
            for (double[] p : s.points()) {
                if (Double.isNaN(p[1])) {
                    pen = false;
                    continue;
                }
                double x = left + (p[0] - t0) / span * (right - left);
                double y = bottom - p[1] / vm * (bottom - top);
                if (!pen) {
                    g.moveTo(x, y);
                    pen = true;
                } else {
                    g.lineTo(x, y);
                }
            }
            g.stroke();
            double[] last = s.points().isEmpty() ? null : s.points().get(s.points().size() - 1);
            if (last != null && !Double.isNaN(last[1])) {
                double y = bottom - last[1] / vm * (bottom - top);
                g.setFill(s.color());
                g.fillOval(right - 4, y - 4, 8, 8);
                g.setFill(theme.ink2());
                g.setTextAlign(TextAlignment.LEFT);
                g.fillText(fmt(last[1]), right + 8, y);
            }
        }
        // 图例
        if (series.size() >= 2) {
            double x = left;
            g.setTextAlign(TextAlignment.LEFT);
            for (Series s : series) {
                g.setStroke(s.color());
                g.setLineWidth(2);
                g.strokeLine(x, 14, x + 16, 14);
                g.setFill(theme.ink2());
                g.fillText(s.name(), x + 20, 14);
                x += 30 + s.name().length() * 12;
            }
        }
        // 悬停十字线
        if (hoverX >= left && hoverX <= right) {
            double t = t0 + (hoverX - left) / (right - left) * span;
            g.setStroke(theme.muted());
            g.setLineWidth(1);
            g.setLineDashes(3, 3);
            g.strokeLine(hoverX, top, hoverX, bottom);
            g.setLineDashes((double[]) null);
            List<String> lines = new ArrayList<>();
            lines.add(LocalTime.ofInstant(Instant.ofEpochMilli((long) t), ZoneId.systemDefault()).format(HM));
            for (Series s : series) {
                double[] best = null;
                for (double[] p : s.points()) {
                    if (best == null || Math.abs(p[0] - t) < Math.abs(best[0] - t)) {
                        best = p;
                    }
                }
                if (best != null) {
                    lines.add(s.name() + "  " + fmt(best[1]) + " " + unit);
                }
            }
            double bw = 190;
            double bh = 16 * lines.size() + 10;
            double bx = hoverX + 12 + bw > w ? hoverX - 12 - bw : hoverX + 12;
            g.setFill(Color.web("#0F172A"));
            g.fillRoundRect(bx, top, bw, bh, 8, 8);
            g.setFill(Color.WHITE);
            g.setFont(Font.font(null, FontWeight.NORMAL, 11.5));
            for (int i = 0; i < lines.size(); i++) {
                g.fillText(lines.get(i), bx + 10, top + 13 + i * 16);
            }
        }
    }

    private static void threshold(GraphicsContext g, double v, Color c, String text, double left, double right,
                                  double top, double bottom, double vm) {
        if (Double.isNaN(v) || v > vm) {
            return;
        }
        double y = bottom - v / vm * (bottom - top);
        g.setStroke(c);
        g.setLineWidth(1.5);
        g.setLineDashes(6, 4);
        g.strokeLine(left, y, right, y);
        g.setLineDashes((double[]) null);
        g.setFill(c);
        g.setFont(Font.font(null, FontWeight.BOLD, 11));
        g.setTextAlign(TextAlignment.LEFT);
        g.fillText(text, left + 6, y - 8);
        g.setFont(Font.font(11));
    }

    /** 取 4 格整齐刻度的上限：每格为 0.05、0.1、0.2、0.25、0.5、1、2、2.5、5、10…… */
    private static double niceCeil(double v) {
        if (v <= 0) {
            return 1;
        }
        double raw = v / 4;
        double[] base = {1, 2, 2.5, 5, 10};
        double mag = Math.pow(10, Math.floor(Math.log10(raw)));
        for (double b : base) {
            if (b * mag >= raw - 1e-9) {
                return b * mag * 4;
            }
        }
        return 10 * mag * 4;
    }

    static String fmt(double v) {
        return Double.isNaN(v) ? "—" : String.format("%.2f", v);
    }
}
