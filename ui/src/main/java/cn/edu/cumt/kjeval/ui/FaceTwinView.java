package cn.edu.cumt.kjeval.ui;

import javafx.animation.AnimationTimer;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.scene.text.TextAlignment;

import java.util.HashMap;
import java.util.Map;

/**
 * 12301 综采工作面孪生平面图（扁平 2D，俯视）。
 * <ul>
 *   <li>布局：U 型通风，进风（运输）巷在下、工作面自下而上、回风巷在上；左侧采空区，右侧实体煤，工作面向右推进。</li>
 *   <li>三机：液压支架按假设面长 200m、中心距 1.75m 推算为 114 架；刮板输送机沿煤壁布置；采煤机位置由实测牵引速度与方向积分得到。
 *       综采工作面数字孪生以采煤机、液压支架、刮板输送机三机为核心（尤秀松、葛世荣等，煤炭学报）。</li>
 *   <li>测点：按 AQ 1029—2019 第6.2.1条图1 a)：T0 在回风隅角（距切顶线 ≤1m），T1 在工作面（距回风巷 ≤10m），
 *       T2 在回风巷（距工作面 10～15m）；数值来自 Methane 数据集（区域18 的测点映射）。</li>
 *   <li>断电范围：K1 断电时按表19“工作面及其回风巷内全部非本质安全型电气设备”标出，运输巷内的转载机、带式输送机不在范围内。</li>
 * </ul>
 * 几何尺寸、支架数和跟机移架区为示意或推算，图上注明。
 */
public final class FaceTwinView extends Region {
    /** 工作面的假设长度（m），仅用于孪生演示。 */
    public static final double FACE_LENGTH_M = 200;
    /** 液压支架中心距（m），常见值，用于推算支架数。 */
    public static final double SUPPORT_PITCH_M = 1.75;
    /** 推算的液压支架数。 */
    public static final int SUPPORTS = (int) Math.round(FACE_LENGTH_M / SUPPORT_PITCH_M);

    /** 一个测点在图上的显示数据。 */
    public record Point(String id, String label, double value, String unit, int status, double alarm, double cut) {
    }

    private static final Color COAL = Color.web("#F1F5F9");
    private static final Color ROAD = Color.web("#E2E8F0");
    private static final Color SUPPORT = Color.web("#CBD5E1");
    private static final Color SUPPORT_MOVE = Color.web("#FCD34D");
    private static final Color CUT_FILL = Color.web("#FEE2E2", 0.75);

    private final Canvas canvas = new Canvas();
    private final Map<String, Point> points = new HashMap<>();
    private boolean k1Power = true;
    private boolean k1Feed = true;
    private double windSpeed = 1.5;
    private double flowIntake = Double.NaN;
    private double flowFace = Double.NaN;
    private double flowReturn = Double.NaN;
    private double shearerPos = 0.35;
    private double shearerSpeed;
    private boolean shearerUp = true;
    private boolean cutting;
    private double phase;
    private double conveyorPhase;
    private long lastFrame;

    public FaceTwinView() {
        getChildren().add(canvas);
        setMinSize(640, 420);
        AnimationTimer t = new AnimationTimer() {
            @Override
            public void handle(long now) {
                if (lastFrame != 0) {
                    double dt = (now - lastFrame) / 1e9;
                    phase = (phase + dt * (0.04 + 0.03 * Math.max(0.2, windSpeed))) % 1.0;
                    if (cutting && k1Power) {
                        conveyorPhase = (conveyorPhase + dt * 0.6) % 1.0;
                    }
                    double mps = shearerSpeed * 0.2 / 60.0;
                    shearerPos += (shearerUp ? 1 : -1) * mps * dt / FACE_LENGTH_M;
                    shearerPos = Math.max(0.04, Math.min(0.96, shearerPos));
                }
                lastFrame = now;
                if (Ui.showing(FaceTwinView.this)) {
                    draw();
                }
            }
        };
        t.start();
    }

    public void setPoint(Point p) {
        points.put(p.id(), p);
    }

    public void setRelay(boolean power, boolean feed) {
        this.k1Power = power;
        this.k1Feed = feed;
    }

    public void setFlows(double intake, double face, double ret) {
        this.flowIntake = intake;
        this.flowFace = face;
        this.flowReturn = ret;
    }

    /** 采煤机：牵引频率（Hz）、方向（true 为向回风端）、是否割煤。 */
    public void setShearer(double freqHz, boolean towardReturn, boolean cutting) {
        this.shearerSpeed = Double.isNaN(freqHz) ? 0 : freqHz;
        this.shearerUp = towardReturn;
        this.cutting = cutting;
    }

    public void setWindSpeed(double v) {
        if (!Double.isNaN(v)) {
            windSpeed = v;
        }
    }

    /** 采煤机所在的支架号（1 号在进风端）。 */
    public int shearerSupport() {
        return 1 + (int) Math.round(shearerPos * (SUPPORTS - 1));
    }

    @Override
    protected void layoutChildren() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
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

        double pad = 16;
        double band = 26;
        double right = w - pad;
        double retY = 84;                        // 回风巷中线
        double inY = h - 78;                     // 进风（运输）巷中线
        double faceL = pad + Math.max(120, w * 0.17);   // 支架尾部（切顶线附近）
        double supW = 24;
        double convX = faceL + supW + 3;         // 刮板输送机
        double convW = 7;
        double laneX = convX + convW + 2;        // 采煤机所在通道
        double cw = laneX + 16;                  // 煤壁
        double faceTop = retY + band / 2;
        double faceBot = inY - band / 2;
        double scale = (faceBot - faceTop) / FACE_LENGTH_M;   // px/m

        // 采空区
        g.setFill(Color.web("#F8FAFC"));
        g.fillRect(pad, faceTop, faceL - pad, faceBot - faceTop);
        g.save();
        g.beginPath();
        g.rect(pad, faceTop, faceL - pad, faceBot - faceTop);
        g.closePath();
        g.clip();
        g.setStroke(Color.web("#E2E8F0"));
        g.setLineWidth(1);
        for (double x = pad - (faceBot - faceTop); x < faceL; x += 12) {
            g.strokeLine(x, faceBot, x + (faceBot - faceTop), faceTop);
        }
        g.restore();
        label(g, "采空区", pad + 14, (faceTop + faceBot) / 2, Palette.INK_MUTED, 12, false, TextAlignment.LEFT);

        // 实体煤与推进方向
        g.setFill(COAL);
        g.fillRect(cw, faceTop, right - cw, faceBot - faceTop);
        double coalY = faceTop + (faceBot - faceTop) * 0.42;
        label(g, "实体煤", cw + (right - cw) * 0.62, coalY - 14, Palette.INK_MUTED, 12, false);
        arrow(g, cw + (right - cw) * 0.50, coalY + 4, cw + (right - cw) * 0.76, Palette.INK_MUTED);
        label(g, "推进方向", cw + (right - cw) * 0.62, coalY + 20, Palette.INK_MUTED, 11, false);

        // 巷道
        g.setFill(ROAD);
        g.fillRoundRect(faceL, retY - band / 2, right - faceL, band, 8, 8);
        g.fillRoundRect(faceL, inY - band / 2, right - faceL, band, 8, 8);
        g.fillRect(laneX - 1, faceTop, cw - laneX + 1, faceBot - faceTop);

        // 断电范围（工作面及其回风巷）
        if (!k1Power) {
            g.setFill(CUT_FILL);
            g.fillRect(faceL - 4, faceTop - 2, cw - faceL + 8, faceBot - faceTop + 4);
            g.fillRoundRect(faceL - 4, retY - band / 2 - 4, right - faceL + 4, band + 8, 10, 10);
        }

        // 液压支架
        int sNo = shearerSupport();
        double pitch = (faceBot - faceTop) / SUPPORTS;
        for (int i = 1; i <= SUPPORTS; i++) {
            double y = faceBot - i * pitch;
            boolean moving = cutting && k1Power && (shearerUp ? i < sNo - 2 && i >= sNo - 12 : i > sNo + 2 && i <= sNo + 12);
            g.setFill(moving ? SUPPORT_MOVE : SUPPORT);   // 支架电液控制为本安型，不在断电范围内
            g.fillRect(faceL, y + 0.5, supW, Math.max(1, pitch - 1));
        }
        g.setTextAlign(TextAlignment.RIGHT);
        for (int i : new int[]{1, 20, 40, 60, 80, 100, SUPPORTS}) {
            double y = faceBot - (i - 0.5) * pitch;
            label(g, String.valueOf(i), faceL - 5, y, Palette.INK_MUTED, 10, false, TextAlignment.RIGHT);
        }

        // 刮板输送机（煤流向进风端）
        g.setFill(!k1Power ? Color.web("#FCA5A5") : Color.web("#94A3B8"));
        g.fillRect(convX, faceTop, convW, faceBot - faceTop);
        if (cutting && k1Power) {
            g.setStroke(Color.WHITE);
            g.setLineWidth(1.4);
            for (double y = faceTop + conveyorPhase * 14; y < faceBot; y += 14) {
                g.strokeLine(convX + 1, y, convX + convW / 2, y + 4);
                g.strokeLine(convX + convW - 1, y, convX + convW / 2, y + 4);
            }
        }

        // 风流粒子：进风巷向左 → 工作面向上 → 回风巷向右
        double laneMid = (laneX + cw) / 2;
        double lenIn = right - laneMid;
        double lenFace = faceBot - faceTop + band;
        double total = lenIn * 2 + lenFace;
        g.setFill(Palette.SERIES[0]);
        g.setGlobalAlpha(0.5);
        for (int i = 0; i < 30; i++) {
            double d = ((phase + i / 30.0) % 1.0) * total;
            double x;
            double y;
            if (d < lenIn) {
                x = right - d;
                y = inY;
            } else if (d < lenIn + lenFace) {
                x = laneMid;
                y = inY - (d - lenIn);
            } else {
                x = laneMid + (d - lenIn - lenFace);
                y = retY;
            }
            g.fillOval(x - 2.5, y - 2.5, 5, 5);
        }
        g.setGlobalAlpha(1);

        // 采煤机
        double sy = faceBot - shearerPos * (faceBot - faceTop);
        g.setFill(cutting ? Color.web("#1E293B") : Color.web("#64748B"));
        g.fillRoundRect(laneX, sy - 16, cw - laneX, 32, 5, 5);
        g.setFill(cutting ? Color.web("#F59E0B") : Color.web("#94A3B8"));
        g.fillOval(laneX - 1, sy - 24, cw - laneX + 2, 10);
        g.fillOval(laneX - 1, sy + 14, cw - laneX + 2, 10);
        String dir = shearerUp ? "↑ 向回风端" : "↓ 向进风端";
        String sl = "采煤机 " + (!k1Power ? "已断电" : cutting ? "割煤中" : "停机") + " · "
                + String.format("%.1f m/min ", shearerSpeed * 0.2) + dir + " · 约第 " + sNo + " 架";
        double slw = textWidth(sl, 11.5, true) + 22;
        double tagY = Math.max(faceTop + 70, Math.min(faceBot - 70, sy));
        g.setFill(Color.web("#0F172A"));
        g.fillRoundRect(cw + 12, tagY - 12, slw, 24, 24, 24);
        g.setStroke(Color.web("#0F172A"));
        g.setLineWidth(1);
        g.strokeLine(cw, sy, cw + 12, tagY);
        label(g, sl, cw + 23, tagY, Color.WHITE, 11.5, true, TextAlignment.LEFT);

        // 巷道名称与风量
        pill(g, "回风巷 → 采区回风" + flowText(flowReturn), right - 120, retY, 11.5);
        pill(g, "← 进风（运输）巷" + flowText(flowIntake), right - 120, inY, 11.5);
        pill(g, "工作面" + flowText(flowFace), laneMid + 76, faceBot - 34, 11);

        // 运输巷设备（不在 K1 断电范围内）
        g.setFill(Color.web("#94A3B8"));
        g.fillRoundRect(cw + 6, inY - 7, 46, 14, 4, 4);
        g.setStroke(Color.web("#94A3B8"));
        g.setLineWidth(3);
        g.strokeLine(cw + 52, inY, right - 250, inY);
        label(g, "转载机、破碎机、带式输送机（运输巷，不在 K1 断电范围）", cw + 6, inY + band / 2 + 12, Palette.INK_MUTED, 10.5, false,
                TextAlignment.LEFT);

        // 测点：按 AQ 1029—2019 图1 a)
        double t0x = faceL + 4;
        double t0y = faceTop + 5;
        double t1x = cw + 3;
        double t1y = faceTop + 8 * scale;
        double t2x = cw + 12.5 * scale;
        double roadLen = right - cw;
        // 尺寸标注
        dimV(g, cw + 7, faceTop, t1y, "≤10m");
        dimH(g, cw, t2x, retY - band / 2 - 7, "10～15m");
        sensorDot(g, points.get("T0"), t0x, t0y);
        sensorDot(g, points.get("T1"), t1x, t1y);
        sensorDot(g, points.get("T2"), t2x, retY);
        double fsx = cw + roadLen * 0.24;
        double cox = cw + roadLen * 0.38;
        double wdx = cw + roadLen * 0.50;
        sensorDot(g, points.get("FS1"), fsx, retY);
        sensorDot(g, points.get("CO1"), cox, retY);
        sensorDot(g, points.get("WD1"), wdx, retY);
        // 卡片与引线：巷道上方一排（T0、T2、风速），巷道下方一排（一氧化碳、温度），T1 在工作面右侧
        double x = pad;
        x = card(g, points.get("T0"), x, 6, t0x, t0y, "回风隅角，距切顶线 ≤1m") + 10;
        x = card(g, points.get("T2"), Math.max(x, t2x - 30), 6, t2x, retY, "回风巷，距工作面 10～15m") + 10;
        card(g, points.get("FS1"), Math.max(x, fsx - 40), 6, fsx, retY, "回风巷风速");
        double bx = Math.max(cw + 230, cox - 60);
        bx = card(g, points.get("CO1"), bx, retY + band / 2 + 14, cox, retY, "回风巷一氧化碳") + 10;
        card(g, points.get("WD1"), Math.max(bx, wdx - 20), retY + band / 2 + 14, wdx, retY, "回风巷温度");
        card(g, points.get("T1"), cw + 24, faceTop + 74, t1x, t1y, "工作面，距回风巷 ≤10m");

        // 断电器
        double kw = 196;
        double kx = right - kw;
        double ky = inY - band / 2 - 84;
        g.setFill(k1Power ? Color.web("#ECFDF5") : Color.web("#FEF2F2"));
        g.setStroke(k1Power ? Color.web("#A7F3D0") : Color.web("#FECACA"));
        g.fillRoundRect(kx, ky, kw, 66, 12, 12);
        g.strokeRoundRect(kx, ky, kw, 66, 12, 12);
        label(g, "K1 断电器 " + (k1Power ? "供电" : "断电"), kx + 12, ky + 16, k1Power ? Palette.GOOD : Palette.CRITICAL, 13, true,
                TextAlignment.LEFT);
        label(g, "馈电" + (k1Feed ? "有电" : "无电") + (k1Power != k1Feed ? "（与断电器不符）" : ""), kx + 12, ky + 35, Palette.INK_2, 11,
                false, TextAlignment.LEFT);
        label(g, "控制采煤机、刮板机及回风巷设备", kx + 12, ky + 52, Palette.INK_MUTED, 10.5, false, TextAlignment.LEFT);
        if (!k1Power) {
            label(g, "断电范围：工作面及其回风巷内全部非本质安全型电气设备（表19）", cw + 12, faceTop + 104, Palette.CRITICAL, 12, true,
                    TextAlignment.LEFT);
        }

        // 图例
        double ly = h - 14;
        double lx = pad;
        lx = legend(g, lx, ly, Palette.SERIES[0], "风流", true);
        lx = legend(g, lx, ly, SUPPORT, "液压支架 " + SUPPORTS + " 架（推算）", false);
        lx = legend(g, lx, ly, SUPPORT_MOVE, "跟机移架区（推算）", false);
        lx = legend(g, lx, ly, Color.web("#FEE2E2"), "断电范围", false);
        label(g, "测点按 AQ 1029 图1 a)；面长 200m 为假设", lx + 2, ly, Palette.INK_MUTED, 10.5, false, TextAlignment.LEFT);
    }

    private void sensorDot(GraphicsContext g, Point p, double x, double y) {
        if (p == null) {
            return;
        }
        g.setFill(Color.WHITE);
        g.fillOval(x - 7, y - 7, 14, 14);
        g.setFill(color(p));
        g.fillOval(x - 5, y - 5, 10, 10);
    }

    /** 画一张测点卡片及引线，返回卡片右边界。 */
    private double card(GraphicsContext g, Point p, double x, double y, double ax, double ay, String where) {
        if (p == null) {
            return x;
        }
        boolean fault = (p.status() & 0x80) != 0;
        boolean calib = (p.status() & 0x04) != 0;
        String v = fault || Double.isNaN(p.value()) ? "故障" : String.format("%.2f", p.value()) + " " + p.unit();
        String title = p.id() + "  " + v + (calib ? "（标校）" : "");
        double tw = Math.max(textWidth(title, 12, true), textWidth(where, 10.5, false)) + 34;
        double cx = Math.min(x, canvas.getWidth() - 16 - tw);
        g.setStroke(Palette.INK_MUTED);
        g.setLineWidth(1);
        double hx = Math.max(cx, Math.min(cx + tw, ax));
        double hy = ay < y ? y : y + 42;
        g.strokeLine(ax, ay, hx, hy);
        g.setFill(Color.WHITE);
        g.setStroke(Palette.BORDER);
        g.fillRoundRect(cx, y, tw, 42, 10, 10);
        g.strokeRoundRect(cx, y, tw, 42, 10, 10);
        g.setFill(color(p));
        g.fillOval(cx + 10, y + 10, 9, 9);
        label(g, title, cx + 25, y + 14, Palette.INK, 12, true, TextAlignment.LEFT);
        label(g, where, cx + 25, y + 30, Palette.INK_MUTED, 10.5, false, TextAlignment.LEFT);
        return cx + tw;
    }

    private static Color color(Point p) {
        if ((p.status() & 0x80) != 0) {
            return Palette.INK_MUTED;
        }
        if (!Double.isNaN(p.cut()) && p.value() >= p.cut()) {
            return Palette.CRITICAL;
        }
        if ((p.status() & 1) != 0) {
            return Palette.AMBER;
        }
        return Palette.GOOD;
    }

    /** 竖向尺寸线。 */
    private static void dimV(GraphicsContext g, double x, double y1, double y2, String s) {
        g.setStroke(Palette.INK_2);
        g.setLineWidth(1);
        g.strokeLine(x, y1, x, y2);
        g.strokeLine(x - 3, y1, x + 3, y1);
        g.strokeLine(x - 3, y2, x + 3, y2);
        label(g, s, x + 6, (y1 + y2) / 2, Palette.INK_2, 10, true, TextAlignment.LEFT);
    }

    /** 横向尺寸线。 */
    private static void dimH(GraphicsContext g, double x1, double x2, double y, String s) {
        g.setStroke(Palette.INK_2);
        g.setLineWidth(1);
        g.strokeLine(x1, y, x2, y);
        g.strokeLine(x1, y - 3, x1, y + 3);
        g.strokeLine(x2, y - 3, x2, y + 3);
        label(g, s, (x1 + x2) / 2, y - 8, Palette.INK_2, 10, true);
    }

    private static void arrow(GraphicsContext g, double x1, double y, double x2, Color c) {
        g.setStroke(c);
        g.setLineWidth(1.6);
        g.strokeLine(x1, y, x2, y);
        g.strokeLine(x2, y, x2 - 8, y - 5);
        g.strokeLine(x2, y, x2 - 8, y + 5);
    }

    private static double legend(GraphicsContext g, double x, double y, Color c, String s, boolean dot) {
        g.setFill(c);
        if (dot) {
            g.fillOval(x, y - 4, 8, 8);
        } else {
            g.fillRect(x, y - 5, 14, 10);
        }
        label(g, s, x + 18, y, Palette.INK_2, 10.5, false, TextAlignment.LEFT);
        return x + 18 + textWidth(s, 10.5, false) + 16;
    }

    private static String flowText(double q) {
        return Double.isNaN(q) ? "" : String.format(" · %.0f m³/min", q);
    }

    /** 带白色底的文字标签（压在风流粒子上时仍然清楚）。 */
    private static void pill(GraphicsContext g, String s, double x, double y, double size) {
        double tw = textWidth(s, size, true) + 16;
        double th = size + 9;
        g.setFill(Color.web("#FFFFFF", 0.94));
        g.fillRoundRect(x - tw / 2, y - th / 2, tw, th, th, th);
        label(g, s, x, y, Palette.INK_2, size, true);
    }

    private static double textWidth(String s, double size, boolean bold) {
        Text t = new Text(s);
        t.setFont(Font.font(null, bold ? FontWeight.BOLD : FontWeight.NORMAL, size));
        return t.getLayoutBounds().getWidth();
    }

    private static void label(GraphicsContext g, String s, double x, double y, Color c, double size, boolean bold) {
        label(g, s, x, y, c, size, bold, TextAlignment.CENTER);
    }

    private static void label(GraphicsContext g, String s, double x, double y, Color c, double size, boolean bold, TextAlignment a) {
        g.setFill(c);
        g.setFont(Font.font(null, bold ? FontWeight.BOLD : FontWeight.NORMAL, size));
        g.setTextAlign(a);
        g.setTextBaseline(VPos.CENTER);
        g.fillText(s, x, y);
    }
}
