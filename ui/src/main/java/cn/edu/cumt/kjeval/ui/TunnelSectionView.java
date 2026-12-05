package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.eval.twin.FaultDetector;
import cn.edu.cumt.kjeval.eval.twin.MineLayout3D;
import cn.edu.cumt.kjeval.eval.twin.MineLayout3D.Anchor;
import cn.edu.cumt.kjeval.eval.twin.MineLayout3D.Roadway;
import cn.edu.cumt.kjeval.eval.twin.MineLayout3D.Section;
import com.fasterxml.jackson.databind.JsonNode;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.scene.text.TextAlignment;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 巷道横截面图，按煤矿作业规程中巷道断面图的画法绘制：围岩剖面线、净断面轮廓、锚杆（带托盘）与锚索、金属网（或锚喷层），
 * 断面内的设备与管线（带式输送机、液压支架、刮板输送机、采煤机、掘进机、风筒、消防供水管、压风管、动力电缆、监控通信电缆），
 * 以及剖切位置附近的测点。构件用编号引出，下方列出构件说明和按规程逐条核对的距离：
 * 《煤矿安全规程》(2025)第112条（带式输送机巷道净高、上输送带距顶板金属构件 ≥0.5 m、下输送带距底板 ≥0.2 m、表4 输送机与巷帮间隙 ≥0.5 m）、
 * 第113条（人行道宽 ≥1.0 m（综采矿井）、管道吊挂高度 ≥1.8 m）、第501条（电缆与管子同侧时敷设在上方且间距 ≥0.3 m）、
 * 第157条表6（风速范围），AQ 1029—2019 第7.1.1条（传感器距顶板 ≤300 mm、距巷壁 ≥200 mm）。
 * 坐标单位为 m：x 自左帮（沿风流方向看）向右，y 自底板向上。断面尺寸与设备、支护参数为常见取值的示意，图中注明。
 */
public final class TunnelSectionView extends Region {
    private static final Color INK = Color.web("#0F172A");
    private static final Color INK2 = Color.web("#475569");
    private static final Color MUTED = Color.web("#94A3B8");
    private static final Color ROCK = Color.web("#EDE9E3");
    private static final Color HATCH = Color.web("#B8AFA4");
    private static final Color STEEL = Color.web("#57534E");
    private static final Color OK = Color.web("#059669");
    private static final Color WARN = Color.web("#D97706");
    private static final Color BAD = Color.web("#DC2626");
    private static final Color WATER = Color.web("#0EA5E9");
    private static final Color AIR = Color.web("#64748B");
    private static final Color POWER = Color.web("#B45309");
    private static final Color COMM = Color.web("#0891B2");

    /** 一条核对：内容、是否满足。 */
    private record Check(String text, boolean ok) {
    }

    private final MineLayout3D lay;
    private final Canvas canvas = new Canvas();
    private Section section;
    private final Map<String, JsonNode> points = new HashMap<>();
    private final Map<String, JsonNode> relays = new HashMap<>();
    private List<FaultDetector.Hit> hits = List.of();
    private boolean fanRunning = true;

    // 每次绘制的变换与收集
    private double ox;
    private double oy;
    private double s;
    private GraphicsContext g;
    private final List<String> parts = new ArrayList<>();
    private final List<Check> checks = new ArrayList<>();

    public TunnelSectionView(MineLayout3D lay) {
        this.lay = lay;
        this.section = lay.sections().get(0);
        getChildren().add(canvas);
        setMinSize(200, 400);
        setPrefSize(600, 700);
    }

    public void show(String id) {
        section = lay.sections().stream().filter(x -> x.id().equals(id)).findFirst().orElse(section);
        draw();
    }

    public Section section() {
        return section;
    }

    public void update(JsonNode regions, List<FaultDetector.Hit> h) {
        if (regions != null) {
            for (JsonNode r : regions) {
                r.path("points").forEach(p -> points.put(p.path("id").asText(), p));
                r.path("relays").forEach(k -> relays.put(k.path("id").asText(), k));
            }
        }
        JsonNode jf = points.get("JF1");
        fanRunning = jf == null || jf.path("value").asDouble(1) >= 0.5;
        hits = h;
        draw();
    }

    @Override
    protected void layoutChildren() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
        draw();
    }

    private double X(double x) {
        return ox + x * s;
    }

    private double Y(double y) {
        return oy - y * s;
    }

    // ------------------------------------------------------------------ 绘制入口

    private void draw() {
        double w = canvas.getWidth();
        double h = canvas.getHeight();
        if (w < 100 || h < 100 || section == null) {
            return;
        }
        g = canvas.getGraphicsContext2D();
        g.setFill(Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.setLineCap(StrokeLineCap.BUTT);
        g.setLineDashes();
        parts.clear();
        checks.clear();
        Roadway r = lay.roadways().get(section.roadway());
        double bw = r.width();
        double bh = r.height();
        boolean face = section.roadway().equals("face");
        double rockL = face ? 1.7 : 1.1;
        double rockR = face ? 0.7 : 1.1;
        double drawH = Math.min(h * 0.58, h - 250);
        s = Math.min((w - 100) / (bw + rockL + rockR), (drawH - 80) / (bh + 1.4));
        ox = (w - (bw + rockL + rockR) * s) / 2 + rockL * s;
        oy = 64 + (bh + 0.9) * s;

        title(r);
        rock(r, rockL, rockR);
        if (face) {
            faceSection(r);
        } else {
            roadwaySection(r);
        }
        sensors(r);
        dims(r);
        lists(w, h, Y(-0.3) + 74);
    }

    private void title(Roadway r) {
        text(section.id() + "—" + section.id() + " 断面　" + section.name(), 14, 18, INK, 14, true, TextAlignment.LEFT);
        String air = r.air() == MineLayout3D.Air.INTAKE ? "进风" : r.air() == MineLayout3D.Air.FACE ? "工作面风流"
                : r.air() == MineLayout3D.Air.HEADING ? "掘进巷道风流" : "回风";
        boolean noWind = section.roadway().equals("heading") && !fanRunning;
        text("剖切于" + r.name() + " " + (int) section.along() + " m 处，沿风流方向看；" + (noWind ? "局部通风机停风" : air + windText()),
                14, 38, noWind ? BAD : INK2, 11.5, false, TextAlignment.LEFT);
    }

    // ------------------------------------------------------------------ 围岩、轮廓与支护

    private void rock(Roadway r, double rockL, double rockR) {
        double bw = r.width();
        double bh = r.height();
        double x0 = X(-rockL);
        double x1 = X(bw + rockR);
        double y0 = Y(bh + 0.9);
        double y1 = Y(-0.3);
        g.setFill(ROCK);
        g.fillRect(x0, y0, x1 - x0, y1 - y0);
        g.setStroke(HATCH);
        g.setLineWidth(0.7);
        double hh = y1 - y0;
        for (double t = x0 - hh; t < x1; t += 9) {                   // 围岩剖面线（45°）
            double ax = t;
            double ay = y1;
            double bx = t + hh;
            double by = y0;
            if (ax < x0) {
                ay -= x0 - ax;
                ax = x0;
            }
            if (bx > x1) {
                by += bx - x1;
                bx = x1;
            }
            g.strokeLine(ax, ay, bx, by);
        }
        double[][] p = outline(r, 0);
        double[] xs = new double[p.length];
        double[] ys = new double[p.length];
        for (int i = 0; i < p.length; i++) {
            xs[i] = X(p[i][0]);
            ys[i] = Y(p[i][1]);
        }
        g.setFill(Color.WHITE);
        g.fillPolygon(xs, ys, xs.length);
        if (r.shape() == MineLayout3D.Shape.ARCH) {
            double[][] in = outline(r, 0.10);
            double[] ix = new double[in.length];
            double[] iy = new double[in.length];
            for (int i = 0; i < in.length; i++) {
                ix[i] = X(in[i][0]);
                iy[i] = Y(in[i][1]);
            }
            g.setFill(Color.web("#D6D3D1"));
            g.fillPolygon(xs, ys, xs.length);
            g.setFill(Color.WHITE);
            g.fillPolygon(ix, iy, ix.length);
        }
        g.setStroke(INK);
        g.setLineWidth(1.8);
        g.strokePolygon(xs, ys, xs.length);
        if (!section.roadway().equals("face")) {
            bolts(r);
        }
    }

    /** 锚杆 Φ20×2200 mm、间距 900 mm（顶板与两帮），顶板 2 根锚索 Φ17.8×6300 mm；金属网或锚喷层。均为常见取值的示意。 */
    private void bolts(Roadway r) {
        double bw = r.width();
        double bh = r.height();
        g.setStroke(STEEL);
        g.setLineWidth(1.6);
        List<Double> roofXs = new ArrayList<>();
        for (double x = 0.45; x <= bw - 0.44; x += 0.9) {
            roofXs.add(x);
        }
        for (double x : roofXs) {
            double[] n = normalAt(r, x);
            bolt(x, topAt(r, x - bw / 2), n[0], n[1]);
        }
        double wallTop = r.shape() == MineLayout3D.Shape.ARCH ? bh - bw / 2 : bh;
        for (double y = 0.6; y <= wallTop - 0.3; y += 0.9) {
            bolt(0, y, -1, 0);
            bolt(bw, y, 1, 0);
        }
        // 锚索：画出 0.85 m 后加折断线
        Color cableC = Color.web("#7C2D12");
        for (double x : new double[]{bw / 2 - 0.9, bw / 2 + 0.9}) {
            double top = topAt(r, x - bw / 2);
            g.setStroke(cableC);
            g.setLineWidth(2.2);
            g.strokeLine(X(x), Y(top), X(x), Y(top + 0.85));
            g.setLineWidth(1);
            g.strokeLine(X(x) - 5, Y(top + 0.85) + 3, X(x) + 5, Y(top + 0.85) - 3);
            g.setFill(cableC);
            g.fillRect(X(x) - 7, Y(top) - 1, 14, 4);
        }
        if (r.shape() == MineLayout3D.Shape.RECT) {
            g.setStroke(Color.web("#78716C"));
            g.setLineWidth(0.8);
            g.setLineDashes(3, 3);
            double e = 0.06;
            g.strokePolyline(new double[]{X(e), X(e), X(bw - e), X(bw - e)}, new double[]{Y(0.25), Y(bh - e), Y(bh - e), Y(0.25)}, 4);
            g.setLineDashes();
        }
        double lx = roofXs.get(0);
        part("锚杆 Φ20×2200 mm，间排距 900 mm×900 mm，带托盘", X(lx), Y(topAt(r, lx - bw / 2) + 0.55));
        part("锚索 Φ17.8×6300 mm，顶板 2 根（图中截断）", X(bw / 2 + 0.9) + 12, Y(topAt(r, 0.9) + 0.6));
        part(r.shape() == MineLayout3D.Shape.ARCH ? "喷射混凝土 100 mm＋金属网（锚网喷）" : "金属网（顶板与两帮）",
                X(bw * 0.3), Y(topAt(r, bw * 0.3 - bw / 2) - 0.12));
    }

    private void bolt(double x, double y, double nx, double ny) {
        double vis = 0.85;
        g.setStroke(STEEL);
        g.setLineWidth(1.6);
        g.strokeLine(X(x), Y(y), X(x + nx * vis), Y(y + ny * vis));
        double px = -ny;
        double py = nx;
        g.setFill(STEEL);
        g.fillPolygon(new double[]{X(x + px * 0.1), X(x - px * 0.1), X(x - px * 0.1 - nx * 0.04), X(x + px * 0.1 - nx * 0.04)},
                new double[]{Y(y + py * 0.1), Y(y - py * 0.1), Y(y - py * 0.1 - ny * 0.04), Y(y + py * 0.1 - ny * 0.04)}, 4);
    }

    // ------------------------------------------------------------------ 普通巷道断面

    private void roadwaySection(Roadway r) {
        double bw = r.width();
        double bh = r.height();
        String id = section.roadway();
        boolean belt = section.contents().contains("belt");
        double walkL = 0;
        if (belt) {
            // 带式输送机 B=1000 mm：机架宽 1.3 m 靠左帮，机架距左帮 0.55 m；上输送带（槽角 35°）高 1.05 m，下输送带 0.30 m
            double fx0 = 0.55;
            double fx1 = fx0 + 1.3;
            walkL = fx1;
            double cx = (fx0 + fx1) / 2;
            double y1 = 1.05;
            g.setStroke(STEEL);
            g.setLineWidth(1.6);
            g.strokeLine(X(fx0), Y(0), X(fx0), Y(y1 - 0.1));
            g.strokeLine(X(fx1), Y(0), X(fx1), Y(y1 - 0.1));
            g.strokeLine(X(fx0), Y(0.18), X(fx1), Y(0.18));
            g.strokeLine(X(fx0), Y(y1 - 0.1), X(fx1), Y(y1 - 0.1));
            g.setFill(Color.web("#A8A29E"));
            for (double c : new double[]{cx - 0.42, cx, cx + 0.42}) {
                g.fillOval(X(c) - 0.07 * s, Y(y1 - 0.04) - 0.07 * s, 0.14 * s, 0.14 * s);
            }
            g.fillOval(X(cx) - 0.07 * s, Y(0.26) - 0.07 * s, 0.14 * s, 0.14 * s);
            g.setStroke(INK);
            g.setLineWidth(3);
            g.strokePolyline(new double[]{X(cx - 0.62), X(cx - 0.3), X(cx + 0.3), X(cx + 0.62)},
                    new double[]{Y(y1 + 0.2), Y(y1 + 0.03), Y(y1 + 0.03), Y(y1 + 0.2)}, 4);
            g.setLineWidth(2.4);
            g.strokeLine(X(cx - 0.55), Y(0.34), X(cx + 0.55), Y(0.34));
            part("带式输送机 B=1000 mm（槽形上托辊，上输送带高 1.05 m，下输送带 0.30 m）", X(cx), Y(1.5));
            checks.add(new Check(String.format("输送机与巷帮间隙 %.2f m ≥0.5 m（规程第112条表4）", fx0), fx0 >= 0.5));
            double topGap = bh - 0.05 - (y1 + 0.2);
            checks.add(new Check(String.format("上输送带距顶板金属构件 %.2f m ≥0.5 m（第112条）", topGap), topGap >= 0.5));
            checks.add(new Check("下输送带距底板 0.30 m ≥0.2 m（第112条）", true));
            checks.add(new Check(String.format("带宽 ≤1.4 m 的输送机巷道净高 %.1f m ≥2.2 m（第112条）", bh), bh >= 2.2));
        }
        // 掘进机（剖切处为机身后部）
        if (section.contents().contains("roadheader")) {
            boolean k2 = power("K2");
            double x0 = 1.15;
            double x1 = 3.15;
            walkL = x1;
            g.setFill(k2 ? Color.web("#FCD34D") : Color.web("#F1F5F9"));
            g.fillRect(X(x0), Y(1.7), (x1 - x0) * s, 1.25 * s);
            g.setStroke(k2 ? INK2 : BAD);
            g.setLineWidth(k2 ? 1.4 : 2);
            g.strokeRect(X(x0), Y(1.7), (x1 - x0) * s, 1.25 * s);
            g.setFill(Color.web("#44403C"));
            g.fillRoundRect(X(x0 - 0.05), Y(0.45), 0.6 * s, 0.45 * s, 6, 6);
            g.fillRoundRect(X(x1 - 0.55), Y(0.45), 0.6 * s, 0.45 * s, 6, 6);
            part("掘进机（剖切处为机身后部与履带）" + (k2 ? "，K2 供电" : "，K2 断电"), X((x0 + x1) / 2), Y(1.15));
        }
        // 人行道（右侧，底板起 1.6 m 高度内无障碍）
        if (belt || section.contents().contains("roadheader")) {
            double walkR = bw;
            double ww = walkR - walkL;
            g.setStroke(OK);
            g.setLineWidth(1);
            g.setLineDashes(4, 3);
            g.strokeRect(X(walkL + 0.03), Y(1.6), (ww - 0.06) * s, 1.6 * s);
            g.setLineDashes();
            text("人行道", X(walkL + ww / 2), Y(0.95), OK, 11, true, TextAlignment.CENTER);
            text(String.format("宽 %.2f m，高 1.6 m", ww), X(walkL + ww / 2), Y(0.7), OK, 10, false, TextAlignment.CENTER);
            checks.add(new Check(String.format("人行道宽 %.2f m ≥1.0 m，高 1.6 m 内无障碍（规程第113条，综采矿井）", ww), ww >= 1.0));
        }
        // 风筒（左帮上部吊挂）
        if (section.contents().contains("duct")) {
            double cx = 0.6;
            double cy = bh - 0.6;
            g.setFill(fanRunning ? Color.web("#FEF3C7") : Color.web("#F1F5F9"));
            g.fillOval(X(cx) - 0.4 * s, Y(cy) - 0.4 * s, 0.8 * s, 0.8 * s);
            g.setStroke(fanRunning ? WARN : MUTED);
            g.setLineWidth(1.8);
            g.strokeOval(X(cx) - 0.4 * s, Y(cy) - 0.4 * s, 0.8 * s, 0.8 * s);
            g.setStroke(STEEL);
            g.setLineWidth(1);
            g.strokeLine(X(cx), Y(cy + 0.4), X(cx), Y(bh));
            part("风筒 Φ800 mm（抗静电阻燃）" + (fanRunning ? "，压入式供风" : "，局部通风机停风"), X(cx), Y(cy));
        }
        // 管路（右帮）
        double pipeX = bw - 0.17;
        double water = 1.9;
        pipe(pipeX, water, WATER);
        part("消防供水管 Φ108 mm，吊挂高度 1.9 m（规程第247条）", X(pipeX) - 16, Y(water));
        double topPipe = water + 0.054;
        if (id.equals("gate")) {
            pipe(pipeX, 2.2, AIR);
            topPipe = 2.2 + 0.054;
            part("压风管 Φ108 mm，吊挂高度 2.2 m", X(pipeX) - 16, Y(2.2));
        }
        double pipeLow = water - 0.054;
        checks.add(new Check(String.format("管道吊挂高度 %.2f m ≥1.8 m（规程第113条）", pipeLow), pipeLow >= 1.8));
        // 动力电缆（右帮，管子上方）
        if (id.equals("gate") || id.equals("heading")) {
            double hv = topPipe + 0.36;
            double lv = hv + 0.16;
            cable(bw - 0.1, hv, POWER, 1);
            cable(bw - 0.1, lv, POWER, 1);
            part(id.equals("gate") ? "动力电缆（高压、低压各 1 根，吊钩悬挂）" : "掘进机动力电缆（吊钩悬挂）", X(bw - 0.1) - 16, Y(lv));
            double gap = hv - 0.03 - topPipe;
            checks.add(new Check(String.format("电缆在管子上方，间距 %.2f m ≥0.3 m（规程第501条）", gap), gap >= 0.3));
            checks.add(new Check("高、低压电缆间距 0.13 m ＞0.1 m（规程第501条）", true));
        }
        // 安全监控通信电缆（左帮，与动力电缆分挂两帮）
        double commY = id.equals("heading") ? bh - 1.4 : 2.5;
        cable(0.1, commY, COMM, -1);
        part("安全监控通信电缆（与动力电缆分挂两帮）", X(0.1) + 16, Y(commY));
        // 风速
        double vmax = id.equals("heading") ? 4 : 6;
        for (Anchor a : lay.anchors().values()) {
            JsonNode p = points.get(a.id());
            if (p != null && "风速".equals(p.path("kind").asText()) && a.roadway().equals(id)) {
                double v = p.path("value").asDouble();
                checks.add(new Check(String.format("%s 风速 %.2f m/s，允许 0.25～%.0f m/s（规程第157条表6）", a.id(), v, vmax),
                        v >= 0.25 && v <= vmax));
            }
        }
        if (id.equals("heading")) {
            checks.add(new Check(fanRunning ? "掘进巷道由局部通风机经风筒压入式供风"
                    : "局部通风机停风：撤出人员，切断停风区非本质安全型电源（规程第184条）", fanRunning));
        }
    }

    private void pipe(double x, double y, Color c) {
        double r = Math.max(4, 0.054 * s);
        g.setStroke(STEEL);
        g.setLineWidth(1);
        g.strokeLine(X(x), Y(y), X(x + 0.17), Y(y));                                   // 托架
        g.setFill(Color.WHITE);
        g.fillOval(X(x) - r, Y(y) - r, r * 2, r * 2);
        g.setStroke(c);
        g.setLineWidth(2.2);
        g.strokeOval(X(x) - r, Y(y) - r, r * 2, r * 2);
    }

    private void cable(double x, double y, Color c, int side) {
        g.setStroke(STEEL);
        g.setLineWidth(1);
        g.strokeLine(X(x), Y(y) - 3, X(x + side * 0.1), Y(y + 0.08));                      // 吊钩
        g.setFill(c);
        g.fillOval(X(x) - 3.5, Y(y) - 3.5, 7, 7);
    }

    // ------------------------------------------------------------------ 综采工作面断面

    /** 垂直于工作面剖切：左为采空区（垮落矸石），右为煤壁；两柱掩护式液压支架、刮板输送机、采煤机。 */
    private void faceSection(Roadway r) {
        double bw = r.width();
        double bh = r.height();
        boolean k1 = power("K1");
        g.setFill(Color.web("#D6D3D1"));
        g.setStroke(Color.web("#A8A29E"));
        g.setLineWidth(1);
        double[][] blocks = {{-1.6, 0, 0.8, 0.7}, {-0.85, 0, 0.75, 0.55}, {-1.5, 0.7, 0.9, 0.8}, {-0.65, 0.55, 0.55, 0.95},
                {-1.3, 1.5, 0.9, 0.75}, {-0.55, 1.5, 0.45, 0.6}, {-1.6, 2.25, 0.7, 0.55}};
        for (double[] b : blocks) {
            g.fillRect(X(b[0]), Y(b[1] + b[3]), b[2] * s, b[3] * s);
            g.strokeRect(X(b[0]), Y(b[1] + b[3]), b[2] * s, b[3] * s);
        }
        text("采空区（垮落矸石）", X(-0.85), Y(bh + 0.45), INK2, 11, true, TextAlignment.CENTER);
        g.setFill(Color.web("#292524"));
        g.fillRect(X(bw), Y(bh + 0.9), 0.7 * s, (bh + 1.2) * s);
        text("煤壁", X(bw + 0.35), Y(bh * 0.5), Color.WHITE, 11, true, TextAlignment.CENTER);
        // 两柱掩护式液压支架
        Color sup = Color.web("#94A3B8");
        rect(0.2, 0, 2.8, 0.32, sup, INK2);
        rect(-0.1, bh - 0.3, bw - 1.05, 0.3, sup, INK2);
        double[] shX = {X(-0.1), X(0.35), X(0.6), X(0.2)};
        double[] shY = {Y(bh - 0.3), Y(bh - 0.3), Y(0.95), Y(0.8)};
        g.setFill(Color.web("#CBD5E1"));
        g.fillPolygon(shX, shY, 4);
        g.setStroke(INK2);
        g.setLineWidth(1.2);
        g.strokePolygon(shX, shY, 4);
        g.setStroke(Color.web("#334155"));
        g.setLineWidth(Math.max(4, 0.2 * s));
        g.strokeLine(X(1.25), Y(0.32), X(1.45), Y(bh - 0.3));
        g.strokeLine(X(2.35), Y(0.32), X(2.25), Y(bh - 0.3));
        g.setLineWidth(1.2);
        g.strokeLine(X(0.6), Y(0.9), X(1.3), Y(0.35));
        part("两柱掩护式液压支架（顶梁、掩护梁、立柱、底座），中心距 1.75 m", X(1.85), Y(bh - 0.15));
        // 人行道：前立柱与电缆槽之间
        double wl = 2.5;
        double wr = 3.25;
        text("人行道", X((wl + wr) / 2), Y(1.25), OK, 10.5, true, TextAlignment.CENTER);
        // 电缆槽、刮板输送机
        rect(3.25, 0, 0.35, 0.75, Color.web("#E2E8F0"), INK2);
        rect(3.6, 0, 1.05, 0.42, k1 ? Color.web("#CBD5E1") : Color.web("#F1F5F9"), k1 ? INK2 : BAD);
        part("电缆槽（采煤机电缆、监控通信电缆）", X(3.42), Y(0.95));
        part("刮板输送机中部槽" + (k1 ? "" : "（K1 断电）"), X(4.12), Y(0.21));
        // 采煤机
        Color sh = k1 ? Color.web("#FCD34D") : Color.web("#F1F5F9");
        Color sk = k1 ? INK2 : BAD;
        rect(3.7, 0.42, 1.2, 0.95, sh, sk);
        // 滚筒：轴线垂直于煤壁，本断面中显示为截深 0.8 m × 直径 1.8 m 的矩形，带螺旋叶片
        double web = 0.8;
        double dx0 = bw - web;
        double dy0 = bh - 1.85;
        g.setStroke(sk);
        g.setLineWidth(Math.max(3, 0.16 * s));
        g.strokeLine(X(4.85), Y(1.2), X(dx0 + 0.1), Y(dy0 + 0.9));               // 摇臂
        rect(dx0, dy0, web, 1.8, sh, sk);
        g.setStroke(sk);
        g.setLineWidth(1);
        for (double t = 0; t < 1.8; t += 0.3) {
            g.strokeLine(X(dx0), Y(dy0 + t), X(bw), Y(dy0 + t + 0.22));
        }
        text("截深 0.8 m", X(dx0 + web / 2), Y(dy0 - 0.18), INK2, 10, false, TextAlignment.CENTER);
        part("采煤机（滚筒直径 1.8 m，截深 0.8 m）" + (k1 ? "，K1 供电" : "，K1 断电"), X(4.3), Y(0.9));
        checks.add(new Check(String.format("采高 %.1f m；K1 断电范围为工作面及其回风巷内全部非本质安全型电气设备（规程第536条表19）", bh), true));
        checks.add(new Check("液压支架电液控制为本质安全型，不在断电范围内", true));
    }

    private void rect(double x, double y, double w, double h, Color c, Color stroke) {
        g.setFill(c);
        g.fillRect(X(x), Y(y + h), w * s, h * s);
        g.setStroke(stroke);
        g.setLineWidth(stroke == BAD ? 2 : 1.2);
        g.strokeRect(X(x), Y(y + h), w * s, h * s);
    }

    // ------------------------------------------------------------------ 测点

    private void sensors(Roadway r) {
        double bw = r.width();
        boolean face = section.roadway().equals("face");
        List<Anchor> near = new ArrayList<>();
        for (Anchor a : lay.anchors().values()) {
            if (a.roadway().equals(section.roadway()) && Math.abs(a.along() - section.along()) <= section.window()
                    && !a.id().startsWith("ST") && !a.id().startsWith("K")) {
                near.add(a);
            }
        }
        near.sort(Comparator.comparingDouble(Anchor::along));
        int k = 0;
        for (Anchor a : near) {
            JsonNode p = points.get(a.id());
            if (face && a.id().equals("T0")) {
                sensorRow(a, p, Double.NaN, Double.NaN);                         // T0 在回风隅角，不在本断面
                continue;
            }
            double top;
            double x;
            if (face) {
                x = 2.85;                                                         // 吊挂在支架顶梁下、人行道上方
                top = r.height() - 0.3;
            } else {
                x = bw / 2 + lay.lateral(a.id()) - 0.35 + k * 0.35;
                top = topAt(r, x - bw / 2);
            }
            k++;
            double bodyTop = face ? top - 0.15 : Math.min(top - 0.15, a.height() + 0.3);
            double body = 0.3;
            Color c = colorOf(a.id());
            g.setStroke(INK2);
            g.setLineWidth(1);
            g.strokeLine(X(x), Y(bodyTop), X(x), Y(top));
            g.setFill(c);
            g.fillRect(X(x) - 5, Y(bodyTop), 10, body * s);
            g.setStroke(INK);
            g.strokeRect(X(x) - 5, Y(bodyTop), 10, body * s);
            part(a.id() + " " + (p == null ? "" : p.path("name").asText()), X(x), Y(bodyTop - body - 0.18));
            sensorRow(a, p, Math.round((top - bodyTop) * 1000), face ? Double.POSITIVE_INFINITY : Math.round(Math.min(x, bw - x) * 1000));
        }
    }

    private void sensorRow(Anchor a, JsonNode p, double roofGap, double wallGap) {
        String val = p == null ? "—" : valueText(p) + " " + p.path("statusText").asText();
        if (Double.isNaN(roofGap)) {
            checks.add(new Check(a.id() + " 在回风隅角，距切顶线 ≤1 m（AQ 1029 第6.2.1条），不在本断面；当前 " + val, true));
            return;
        }
        if (a.id().matches("T\\d|CO1|WD1")) {
            boolean ok = roofGap <= 300 && wallGap >= 200;
            checks.add(new Check(Double.isInfinite(wallGap)
                    ? String.format("%s 当前 %s；吊挂在支架顶梁下，距顶梁 %.0f mm ≤300（AQ 1029 第7.1.1条）", a.id(), val, roofGap)
                    : String.format("%s 当前 %s；距顶板 %.0f mm ≤300、距帮 %.0f mm ≥200（AQ 1029 第7.1.1条）", a.id(), val, roofGap, wallGap), ok));
        } else {
            checks.add(new Check(String.format("%s 当前 %s；设于前后 10 m 无分支、无拐弯处（AQ 1029 第7.2条）", a.id(), val), true));
        }
    }

    // ------------------------------------------------------------------ 尺寸与清单

    private void dims(Roadway r) {
        double bw = r.width();
        double bh = r.height();
        double py = Y(-0.3) + 14;
        g.setStroke(INK);
        g.setLineWidth(0.9);
        g.strokeLine(X(0), py, X(bw), py);
        g.strokeLine(X(0), py - 5, X(0), py + 5);
        g.strokeLine(X(bw), py - 5, X(bw), py + 5);
        text(String.format("%.0f", bw * 1000), X(bw / 2), py + 11, INK, 10.5, false, TextAlignment.CENTER);
        double vx = X(section.roadway().equals("face") ? -1.7 : -1.1) - 12;
        g.strokeLine(vx, Y(0), vx, Y(bh));
        g.strokeLine(vx - 5, Y(0), vx + 5, Y(0));
        g.strokeLine(vx - 5, Y(bh), vx + 5, Y(bh));
        text(String.format("%.0f", bh * 1000), vx - 4, Y(bh / 2), INK, 10.5, false, TextAlignment.RIGHT);
        double area = r.shape() == MineLayout3D.Shape.RECT ? bw * bh : bw * (bh - bw / 2) + Math.PI * bw * bw / 8;
        String kind = r.shape() == MineLayout3D.Shape.RECT ? "矩形" : "半圆拱形";
        String sum = section.roadway().equals("face") ? String.format("工作面控顶区宽 %.1f m　采高 %.1f m（尺寸单位 mm）", bw, bh)
                : String.format("%s断面　净宽 %.1f m　净高 %.1f m　净断面 %.1f m²（尺寸单位 mm）", kind, bw, bh, area);
        text(sum, X(bw / 2), py + 30, INK, 11.5, true, TextAlignment.CENTER);
    }

    /** 编号引出：编号为 parts 中的序号。 */
    private void part(String text, double x, double y) {
        parts.add(text);
        g.setFill(INK);
        g.fillOval(x - 8, y - 8, 16, 16);
        text(String.valueOf(parts.size()), x, y, Color.WHITE, 10, true, TextAlignment.CENTER);
    }

    private void lists(double w, double h, double y0) {
        double colW = (w - 40) / 2;
        double x1 = 14;
        double x2 = 14 + colW + 12;
        text("构件与设备", x1, y0, INK, 12, true, TextAlignment.LEFT);
        text("按规程与标准核对", x2, y0, INK, 12, true, TextAlignment.LEFT);
        double y = y0 + 20;
        for (int i = 0; i < parts.size(); i++) {
            g.setFill(INK);
            g.fillOval(x1, y - 7, 14, 14);
            text(String.valueOf(i + 1), x1 + 7, y, Color.WHITE, 9.5, true, TextAlignment.CENTER);
            y = wrap(parts.get(i), x1 + 20, y, colW - 24, INK2) + 3;
        }
        y = y0 + 20;
        for (Check c : checks) {
            text(c.ok() ? "✓" : "✗", x2, y, c.ok() ? OK : BAD, 12, true, TextAlignment.LEFT);
            y = wrap(c.text(), x2 + 16, y, colW - 20, c.ok() ? INK2 : BAD) + 3;
        }
        text("断面尺寸、支护参数和设备外形为常见取值的示意；测点颜色：绿 正常、琥珀 报警、红 断电或故障、灰 断线", 14, h - 10, MUTED, 10, false,
                TextAlignment.LEFT);
    }

    private double wrap(String s0, double x, double y, double maxW, Color c) {
        Text m = new Text();
        m.setFont(Font.font(11));
        StringBuilder line = new StringBuilder();
        for (char ch : s0.toCharArray()) {
            m.setText(line.toString() + ch);
            if (m.getLayoutBounds().getWidth() > maxW && !line.isEmpty()) {
                text(line.toString(), x, y, c, 11, false, TextAlignment.LEFT);
                y += 15;
                line.setLength(0);
            }
            line.append(ch);
        }
        text(line.toString(), x, y, c, 11, false, TextAlignment.LEFT);
        return y + 15;
    }

    // ------------------------------------------------------------------ 几何

    /** 净断面轮廓；inset 为向内收缩量（锚喷层内轮廓）。 */
    private static double[][] outline(Roadway r, double inset) {
        double w = r.width() - 2 * inset;
        double h = r.height() - inset;
        double x0 = inset;
        if (r.shape() == MineLayout3D.Shape.RECT) {
            return new double[][]{{x0, 0}, {x0 + w, 0}, {x0 + w, h}, {x0, h}};
        }
        double rad = w / 2;
        double wall = h - rad;
        List<double[]> pts = new ArrayList<>(List.of(new double[]{x0, 0}, new double[]{x0 + w, 0}, new double[]{x0 + w, wall}));
        for (int i = 1; i < 30; i++) {
            double a = Math.PI * i / 30;
            pts.add(new double[]{x0 + rad + rad * Math.cos(a), wall + rad * Math.sin(a)});
        }
        pts.add(new double[]{x0, wall});
        return pts.toArray(double[][]::new);
    }

    /** 横向位置 t（相对中线）处的顶板高度。 */
    private static double topAt(Roadway r, double t) {
        if (r.shape() == MineLayout3D.Shape.RECT) {
            return r.height();
        }
        double rad = r.width() / 2;
        return r.height() - rad + Math.sqrt(Math.max(0, rad * rad - t * t));
    }

    /** 顶板（自左帮 x）处的外法线。 */
    private static double[] normalAt(Roadway r, double x) {
        if (r.shape() == MineLayout3D.Shape.RECT) {
            return new double[]{0, 1};
        }
        double rad = r.width() / 2;
        double t = x - rad;
        double cy = r.height() - rad;
        double y = topAt(r, t);
        double len = Math.hypot(t, y - cy);
        return new double[]{t / len, (y - cy) / len};
    }

    private boolean power(String id) {
        JsonNode k = relays.get(id);
        return k == null || k.path("power").asBoolean(true);
    }

    private Color colorOf(String id) {
        for (FaultDetector.Hit h : hits) {
            if (h.target().equals(id)) {
                return h.fault().id().equals("F08") ? MUTED : h.fault().level().equals("critical") ? BAD : WARN;
            }
        }
        return OK;
    }

    private String windText() {
        for (Anchor a : lay.anchors().values()) {
            JsonNode p = points.get(a.id());
            if (p != null && "风速".equals(p.path("kind").asText()) && a.roadway().equals(section.roadway())) {
                return String.format(" %.2f m/s（%s）", p.path("value").asDouble(), a.id());
            }
        }
        return "";
    }

    private static String valueText(JsonNode p) {
        double v = p.path("value").asDouble(Double.NaN);
        if (Double.isNaN(v)) {
            return "—";
        }
        if ("局部通风机开停".equals(p.path("kind").asText())) {
            return v >= 0.5 ? "运行" : "停止";
        }
        return String.format("%.2f %s", v, p.path("unit").asText()).trim();
    }

    private void text(String s0, double x, double y, Color c, double size, boolean bold, TextAlignment a) {
        g.setFill(c);
        g.setFont(Font.font(null, bold ? FontWeight.BOLD : FontWeight.NORMAL, size));
        g.setTextAlign(a);
        g.setTextBaseline(VPos.CENTER);
        g.fillText(s0, x, y);
    }
}
