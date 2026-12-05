package cn.edu.cumt.kjeval.ui;

import com.fasterxml.jackson.databind.JsonNode;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.TextAlignment;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleUnaryOperator;
import java.util.function.LongToDoubleFunction;
import java.util.function.ToDoubleFunction;

/**
 * 模拟量历史曲线（AQ 6201—2019 第5.6.9条）：平均值、最大值、最小值用不同颜色；报警、断电、复电门限分别用
 * 平行于横轴的黄色、红色、蓝色虚线；游标所到之处标出时刻、平均值、最大值、最小值，以及该时刻所在的报警、断电记录与措施。
 */
final class HistoryChart extends Region {
    private static final Color AVG = Color.web("#0F172A");
    private static final Color MAX = Color.web("#EB6834");
    private static final Color MIN = Color.web("#1BAF7A");
    private static final Color ALARM = Color.web("#D4A017");
    private static final Color CUT = Color.web("#DC2626");
    private static final Color RESTORE = Color.web("#2563EB");
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private record P(long t, double avg, double max, double min) {
    }

    private final Canvas canvas = new Canvas();
    private final List<P> pts = new ArrayList<>();
    private final List<JsonNode> recs = new ArrayList<>();
    private double alarm = Double.NaN;
    private double cut = Double.NaN;
    private double restore = Double.NaN;
    private String unit = "";
    private long from;
    private long to;
    private double cursorX = -1;

    HistoryChart() {
        getChildren().add(canvas);
        canvas.widthProperty().bind(widthProperty());
        canvas.heightProperty().bind(heightProperty());
        canvas.widthProperty().addListener((o, a, b) -> draw());
        canvas.heightProperty().addListener((o, a, b) -> draw());
        canvas.setOnMouseMoved(e -> {
            cursorX = e.getX();
            draw();
        });
        canvas.setOnMouseExited(e -> {
            cursorX = -1;
            draw();
        });
        setMinHeight(200);
    }

    void set(JsonNode points, List<JsonNode> records, long from, long to, double alarm, double cut, double restore, String unit) {
        pts.clear();
        if (points != null) {
            points.forEach(n -> pts.add(new P(n.path("t").asLong(), n.path("avg").asDouble(), n.path("max").asDouble(),
                    n.path("min").asDouble())));
        }
        recs.clear();
        recs.addAll(records);
        this.from = from;
        this.to = to;
        this.alarm = alarm;
        this.cut = cut;
        this.restore = restore;
        this.unit = unit == null ? "" : unit;
        draw();
    }

    /** 把游标放到某一时刻（截图用）。 */
    void cursorAt(double fraction) {
        cursorX = 56 + (getWidth() - 56 - 16) * fraction;
        draw();
    }

    private void draw() {
        double w = getWidth();
        double h = getHeight();
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.setFill(Palette.SURFACE);
        g.fillRect(0, 0, w, h);
        double left = 56;
        double right = w - 16;
        double top = 34;
        double bottom = h - 28;
        g.setFont(Font.font(11));
        if (pts.isEmpty() || to <= from || w < 100) {
            g.setFill(Palette.INK_MUTED);
            g.setTextAlign(TextAlignment.CENTER);
            g.fillText("所选时段没有历史数据", w / 2, h / 2);
            return;
        }
        double lo = Double.MAX_VALUE;
        double hi = -Double.MAX_VALUE;
        for (P p : pts) {
            lo = Math.min(lo, p.min());
            hi = Math.max(hi, p.max());
        }
        for (double th : new double[]{alarm, cut, restore}) {
            if (!Double.isNaN(th)) {
                hi = Math.max(hi, th * 1.08);
            }
        }
        lo = Math.min(lo, 0);
        if (hi - lo < 1e-6) {
            hi = lo + 1;
        }
        double fLo = lo;
        double fHi = hi;
        DoubleUnaryOperator y = v -> bottom - (v - fLo) / (fHi - fLo) * (bottom - top);
        LongToDoubleFunction x = t -> left + (double) (t - from) / (to - from) * (right - left);
        // 网格与坐标
        g.setStroke(Palette.GRID);
        g.setLineWidth(1);
        g.setFill(Palette.INK_MUTED);
        g.setTextAlign(TextAlignment.RIGHT);
        g.setTextBaseline(VPos.CENTER);
        for (int i = 0; i <= 4; i++) {
            double v = lo + (hi - lo) * i / 4;
            double yy = y.applyAsDouble(v);
            g.strokeLine(left, yy, right, yy);
            g.fillText(String.format("%.2f", v), left - 6, yy);
        }
        g.setTextAlign(TextAlignment.CENTER);
        g.setTextBaseline(VPos.TOP);
        for (int i = 0; i <= 4; i++) {
            long t = from + (to - from) * i / 4;
            g.fillText(HM.format(Instant.ofEpochMilli(t)), x.applyAsDouble(t), bottom + 6);
        }
        // 报警、断电区段（浅色底）
        for (JsonNode r : recs) {
            long s = Math.max(from, r.path("start").asLong());
            long e = r.path("end").asLong() == 0 ? to : Math.min(to, r.path("end").asLong());
            if (e <= s) {
                continue;
            }
            boolean isCut = "002".equals(r.path("code").asText());
            g.setFill(isCut ? Color.web("#FEE2E2", 0.55) : Color.web("#FEF3C7", 0.6));
            g.fillRect(x.applyAsDouble(s), top, Math.max(1, x.applyAsDouble(e) - x.applyAsDouble(s)), bottom - top);
        }
        // 门限虚线（第5.6.9条：黄—报警，红—断电，蓝—复电）
        threshold(g, alarm, ALARM, "报警 ", left, right, y);
        threshold(g, cut, CUT, "断电 ", left, right, y);
        if (!Double.isNaN(restore) && (Double.isNaN(alarm) || Math.abs(restore - alarm) > 1e-9)) {
            threshold(g, restore, RESTORE, "复电 ", left, right, y);
        }
        line(g, pts, P::max, MAX, x, y);
        line(g, pts, P::min, MIN, x, y);
        line(g, pts, P::avg, AVG, x, y);
        // 图例
        g.setTextAlign(TextAlignment.LEFT);
        g.setTextBaseline(VPos.CENTER);
        double lx = left;
        for (Object[] it : new Object[][]{{"平均值", AVG, false}, {"最大值", MAX, false}, {"最小值", MIN, false},
                {"报警门限", ALARM, true}, {"断电门限", CUT, true}, {"复电门限", RESTORE, true}}) {
            g.setStroke((Color) it[1]);
            g.setLineWidth(2);
            g.setLineDashes((Boolean) it[2] ? new double[]{5, 4} : null);
            g.strokeLine(lx, 14, lx + 18, 14);
            g.setLineDashes((double[]) null);
            g.setFill(Palette.INK_2);
            g.fillText((String) it[0], lx + 22, 14);
            lx += 80;
        }
        g.setTextAlign(TextAlignment.RIGHT);
        g.fillText("单位 " + unit, right, 14);
        // 游标
        if (cursorX >= left && cursorX <= right) {
            long t = from + (long) ((cursorX - left) / (right - left) * (to - from));
            P near = pts.get(0);
            for (P p : pts) {
                if (Math.abs(p.t() - t) < Math.abs(near.t() - t)) {
                    near = p;
                }
            }
            double cx = x.applyAsDouble(near.t());
            g.setStroke(Palette.INK_2);
            g.setLineWidth(1);
            g.setLineDashes(3, 3);
            g.strokeLine(cx, top, cx, bottom);
            g.setLineDashes((double[]) null);
            List<String> lines = new ArrayList<>();
            lines.add(HM.format(Instant.ofEpochMilli(near.t())));
            lines.add(String.format("平均 %.2f  最大 %.2f  最小 %.2f", near.avg(), near.max(), near.min()));
            for (JsonNode r : recs) {
                long s = r.path("start").asLong();
                long e = r.path("end").asLong() == 0 ? Long.MAX_VALUE : r.path("end").asLong();
                if (near.t() >= s && near.t() <= e) {
                    lines.add(r.path("kind").asText() + " " + HM.format(Instant.ofEpochMilli(s)) + "～"
                            + (e == Long.MAX_VALUE ? "未结束" : HM.format(Instant.ofEpochMilli(e)))
                            + (r.path("measure").asText().isEmpty() ? "" : "；措施：" + r.path("measure").asText()));
                }
            }
            double bw = 300;
            double bh = 8 + lines.size() * 16;
            double bx = cx + 10 + bw > right ? cx - 10 - bw : cx + 10;
            g.setFill(Color.web("#FFFFFF", 0.95));
            g.fillRoundRect(bx, top + 6, bw, bh, 8, 8);
            g.setStroke(Palette.BORDER);
            g.strokeRoundRect(bx, top + 6, bw, bh, 8, 8);
            g.setFill(Palette.INK);
            g.setTextAlign(TextAlignment.LEFT);
            g.setTextBaseline(VPos.TOP);
            for (int i = 0; i < lines.size(); i++) {
                String s = lines.get(i);
                g.fillText(s.length() > 40 ? s.substring(0, 40) + "…" : s, bx + 8, top + 10 + i * 16);
            }
        }
    }

    private static void threshold(GraphicsContext g, double v, Color c, String label, double left, double right,
                                  DoubleUnaryOperator y) {
        if (Double.isNaN(v)) {
            return;
        }
        double yy = y.applyAsDouble(v);
        g.setStroke(c);
        g.setLineWidth(1.5);
        g.setLineDashes(6, 4);
        g.strokeLine(left, yy, right, yy);
        g.setLineDashes((double[]) null);
        g.setFill(c);
        g.setTextAlign(TextAlignment.RIGHT);
        g.setTextBaseline(VPos.BOTTOM);
        g.fillText(label + String.format("%.2f", v), right - 4, yy - 2);
    }

    private static void line(GraphicsContext g, List<P> pts, ToDoubleFunction<P> f, Color c,
                             LongToDoubleFunction x, DoubleUnaryOperator y) {
        g.setStroke(c);
        g.setLineWidth(2);
        g.beginPath();
        boolean first = true;
        for (P p : pts) {
            double v = f.applyAsDouble(p);
            if (Double.isNaN(v)) {
                first = true;
                continue;
            }
            double xx = x.applyAsDouble(p.t());
            double yy = y.applyAsDouble(v);
            if (first) {
                g.moveTo(xx, yy);
                first = false;
            } else {
                g.lineTo(xx, yy);
            }
        }
        g.stroke();
    }

    @Override
    protected void layoutChildren() {
        canvas.relocate(0, 0);
    }
}
