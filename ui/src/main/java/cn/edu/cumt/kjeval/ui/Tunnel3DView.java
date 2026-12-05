package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.eval.twin.FaultDetector;
import cn.edu.cumt.kjeval.eval.twin.MineLayout3D;
import cn.edu.cumt.kjeval.eval.twin.MineLayout3D.P3;
import cn.edu.cumt.kjeval.eval.twin.MineLayout3D.Roadway;
import com.fasterxml.jackson.databind.JsonNode;
import javafx.animation.AnimationTimer;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.scene.text.TextAlignment;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 巷道三维孪生视图。没有使用 JavaFX 3D 场景（无头截图的软件渲染管线不支持），而是在 Canvas 上自行完成三维绘制：
 * 巷道按“中心线＋断面”沿中心线拉伸成多边形，透视投影后按深度由远到近绘制（画家算法），按面法线与光照方向做平面明暗。
 * <ul>
 *   <li>交互：左键拖动旋转，右键或 Shift＋左键拖动平移，滚轮缩放，双击复位；悬停测点、设备显示详情。</li>
 *   <li>实时数据：测点数值与状态、断电器、分站通信、链路状态，采煤机位置按牵引速度与方向推算。</li>
 *   <li>故障反馈：由 {@link FaultDetector} 判出的故障按故障目录中的“三维反馈”绘制（瓦斯云、设备断电、风流停止、通信中断等）。</li>
 * </ul>
 */
public final class Tunnel3DView extends Region {
    // ------------------------------------------------------------------ 配色（深色底，便于看清风流与告警）
    private static final Color BG_TOP = Color.web("#0B1426");
    private static final Color BG_BOTTOM = Color.web("#16233D");
    private static final Color FLOOR = Color.web("#57534E");
    private static final Color WALL_IN = Color.web("#60A5FA");
    private static final Color WALL_OUT = Color.web("#F59E0B");
    private static final Color WALL_FACE = Color.web("#A3B1C6");
    private static final Color WALL_HEAD = Color.web("#A3B1C6");
    private static final Color INK = Color.web("#E2E8F0");
    private static final Color MUTED = Color.web("#8A9BB8");
    private static final Color FRESH = Color.web("#38BDF8");
    private static final Color STALE = Color.web("#FB923C");
    private static final Color OK = Color.web("#34D399");
    private static final Color WARN = Color.web("#FBBF24");
    private static final Color BAD = Color.web("#F87171");
    private static final Color CABLE = Color.web("#22D3EE");
    private static final Color ROCK = Color.web("#8C8478");

    /** 一个多边形面：世界坐标顶点、底色、透明度、是否描边、是否参与明暗。 */
    private record Poly(P3[] pts, Color fill, double alpha, Color stroke, boolean shade) {
    }

    /** 巷道断面线（单独绘制，不参与排序）。 */
    private record Ring(P3[] pts, Color c) {
    }

    private final List<Ring> rings = new ArrayList<>();
    /** 本帧已占用的标签区域，后画的标签与之重叠时不画（按优先级先画重要标签）。 */
    private final List<double[]> placed = new ArrayList<>();
    private static final Text MEASURE = new Text();

    /** 屏幕上可悬停的对象。 */
    private record Pick(double x, double y, String text) {
    }

    private final MineLayout3D lay;
    private final Canvas canvas = new Canvas();
    private final Tooltip tip = new Tooltip();

    // 相机：绕 target 旋转，yaw 为水平角、pitch 为俯角
    private double yaw = 2.6;
    private double pitch = 0.82;
    private double dist = 480;
    private P3 target = new P3(108, 0, 55);
    private double tYaw = yaw;
    private double tPitch = pitch;
    private double tDist = dist;
    private P3 tTarget = target;
    private double dragX;
    private double dragY;

    // 投影参数（每帧计算）
    private P3 eye;
    private P3 fw;
    private P3 rt;
    private P3 upv;
    private double focal;
    private double cx;
    private double cy;

    // 实时状态
    private final Map<String, JsonNode> points = new HashMap<>();
    private final Map<String, JsonNode> relays = new HashMap<>();
    private final Map<Integer, Boolean> online = new HashMap<>();
    private final Map<Integer, JsonNode> links = new HashMap<>();
    private boolean hostA = true;
    private boolean hostB = true;
    private boolean activeA = true;
    private List<FaultDetector.Hit> hits = List.of();
    private final Set<String> hitKeys = new HashSet<>();
    private double shearer = 0.4;
    private double shearerSpeed;
    private boolean shearerUp = true;

    // 动画
    private double phase;
    private double fanAngle;
    private long last;
    private long lastDraw;
    private final List<Pick> picks = new ArrayList<>();
    private String focusTarget;
    /** 叠加显示：none、interlock（闭锁关系与断电范围）、ledger（设备台账调校状态）。 */
    private String overlay = "none";
    /** 闭锁关系：{测点, 断电器, 说明}。 */
    private List<String[]> interlocks = List.of();
    /** 断电器 → 断电范围内的巷道。 */
    private Map<String, List<String>> cutRange = Map.of();
    /** 设备台账：测点或断电器 → {级别, 到期时间}。 */
    private final Map<String, String[]> ledger = new HashMap<>();
    /** 测评回放时显示的说明（为空表示实时数据）。 */
    private String replayText;

    public Tunnel3DView(MineLayout3D lay) {
        this.lay = lay;
        getChildren().add(canvas);
        setMinSize(640, 440);
        canvas.setOnMousePressed(e -> {
            dragX = e.getX();
            dragY = e.getY();
        });
        canvas.setOnMouseDragged(e -> {
            double dx = e.getX() - dragX;
            double dy = e.getY() - dragY;
            dragX = e.getX();
            dragY = e.getY();
            if (e.getButton() == MouseButton.SECONDARY || e.isShiftDown()) {
                double k = dist / focal;
                tTarget = tTarget.plus(rt.times(-dx * k)).plus(new P3(fw.x(), 0, fw.z()).unit().times(dy * k));
                target = tTarget;
            } else {
                tYaw += dx * 0.008;
                tPitch = clamp(tPitch + dy * 0.006, 0.08, 1.52);
                yaw = tYaw;
                pitch = tPitch;
            }
        });
        canvas.setOnScroll(e -> {
            tDist = clamp(tDist * Math.pow(0.9985, e.getDeltaY()), 25, 1400);
        });
        canvas.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                view("overview");
            }
        });
        canvas.setOnMouseMoved(e -> {
            Pick best = null;
            double bd = 16;
            for (Pick p : picks) {
                double d = Math.hypot(p.x() - e.getX(), p.y() - e.getY());
                if (d < bd) {
                    bd = d;
                    best = p;
                }
            }
            if (best == null) {
                Tooltip.uninstall(canvas, tip);
            } else {
                tip.setText(best.text());
                Tooltip.install(canvas, tip);
            }
        });
        new AnimationTimer() {
            @Override
            public void handle(long now) {
                double dt = last == 0 ? 0 : Math.min(0.1, (now - last) / 1e9);
                last = now;
                phase += dt;
                if (fanRunning()) {
                    fanAngle += dt * 12;
                }
                double mps = shearerSpeed * 0.2 / 60.0;          // 与工作面孪生一致：牵引频率（Hz）×0.2 m/min/Hz
                shearer = clamp(shearer + (shearerUp ? 1 : -1) * mps * dt / MineLayout3D.FACE_LENGTH, 0.04, 0.96);
                // 相机缓动
                yaw += (tYaw - yaw) * 0.18;
                pitch += (tPitch - pitch) * 0.18;
                dist += (tDist - dist) * 0.18;
                target = target.plus(tTarget.minus(target).times(0.18));
                if (now - lastDraw >= Ui.FRAME_NS && Ui.showing(Tunnel3DView.this)) {
                    lastDraw = now;
                    draw();
                }
            }
        }.start();
    }

    private static double clamp(double v, double a, double b) {
        return Math.max(a, Math.min(b, v));
    }

    // ------------------------------------------------------------------ 数据

    /** 中心站 SNAPSHOT 的 regions。 */
    public void setRegions(JsonNode regions) {
        if (regions == null) {
            return;
        }
        for (JsonNode r : regions) {
            online.put(r.path("region").asInt(), r.path("online").asBoolean());
            for (JsonNode p : r.path("points")) {
                points.put(p.path("id").asText(), p);
            }
            for (JsonNode k : r.path("relays")) {
                relays.put(k.path("id").asText(), k);
            }
        }
        JsonNode freq = points.get("CJ1");
        JsonNode dir = points.get("CJ2");
        shearerSpeed = freq == null ? 0 : freq.path("value").asDouble(0);
        shearerUp = dir == null || dir.path("value").asDouble(1) >= 0.5;
    }

    public void setLinks(JsonNode l) {
        links.clear();
        if (l != null) {
            l.forEach(x -> links.put(x.path("region").asInt(), x));
        }
    }

    public void setHosts(boolean aUp, boolean bUp, boolean aActive) {
        hostA = aUp;
        hostB = bUp;
        activeA = aActive;
    }

    public void setOverlay(String o) {
        overlay = o;
    }

    public void setInterlocks(List<String[]> l, Map<String, List<String>> range) {
        interlocks = l;
        cutRange = range;
    }

    public void setLedger(JsonNode items) {
        ledger.clear();
        if (items != null) {
            for (JsonNode d : items) {
                if (!d.path("target").isNull() && !d.path("target").asText().isEmpty()) {
                    ledger.put(d.path("target").asText(), new String[]{d.path("level").asText(), d.path("due").asText(), d.path("name").asText(),
                            d.path("lastCalibrated").asText(), d.path("periodDays").asText() + " 天，" + d.path("periodBasis").asText(), d.path("note").asText(),
                            d.path("id").asText(), d.path("model").asText()});
                }
            }
        }
    }

    public void setReplay(String text) {
        replayText = text;
    }

    /** 回放时清空实时数据缓存，由回放数据重新填充。 */
    public void resetData() {
        points.clear();
        relays.clear();
        online.clear();
        links.clear();
    }

    public void setHits(List<FaultDetector.Hit> h) {
        hits = h;
        hitKeys.clear();
        for (FaultDetector.Hit x : h) {
            hitKeys.add(x.fault().id() + "@" + x.region() + "@" + x.target());
            hitKeys.add(x.fault().id());
        }
    }

    private boolean has(String faultId) {
        return hitKeys.contains(faultId);
    }

    private boolean has(String faultId, int region, String target) {
        return hitKeys.contains(faultId + "@" + region + "@" + target);
    }

    private boolean fanRunning() {
        JsonNode f = points.get("JF1");
        return f == null || f.path("value").asDouble(1) >= 0.5;
    }

    private boolean power(String relay) {
        JsonNode k = relays.get(relay);
        return k == null || k.path("power").asBoolean(true);
    }

    // ------------------------------------------------------------------ 相机

    /** 预设视角：overview 总览、face 综采工作面、heading 掘进工作面、top 俯视。 */
    public void view(String name) {
        switch (name) {
            case "face" -> set(3.35, 0.5, 165, new P3(120, 1, 150));
            case "heading" -> set(2.45, 0.5, 120, new P3(112, 0, 20));
            case "top" -> set(0, 1.5, 520, new P3(120, 0, 60));
            default -> set(2.6, 0.82, 480, new P3(108, 0, 55));
        }
    }

    private void set(double y, double p, double d, P3 t) {
        tYaw = y;
        tPitch = p;
        tDist = d;
        tTarget = t;
    }

    /** 把镜头移到某个位置（横截面所在处）。 */
    public void focusPoint(P3 p) {
        focusTarget = null;
        tTarget = new P3(p.x(), 0, p.z());
        tDist = 70;
        tPitch = 0.45;
    }

    /** 把镜头移到某个锚点（测点、分站、断电器）附近。 */
    public void focus(String anchorId) {
        P3 p = lay.position(anchorId);
        focusTarget = anchorId;
        if (p != null) {
            tTarget = new P3(p.x(), 0, p.z());
            tDist = 110;
            tPitch = 0.62;
        }
    }

    private void camera(double w, double h) {
        double cp = Math.cos(pitch);
        eye = target.plus(new P3(Math.sin(yaw) * cp, Math.sin(pitch), Math.cos(yaw) * cp).times(dist));
        fw = target.minus(eye).unit();
        P3 worldUp = new P3(0, 1, 0);
        rt = cross(worldUp, fw).unit();          // 右手系（x 东、y 上、z 北）：右 = 上 × 前
        upv = cross(fw, rt);
        focal = h * 1.05;
        cx = w / 2;
        cy = h / 2;
    }

    private static P3 cross(P3 a, P3 b) {
        return new P3(a.y() * b.z() - a.z() * b.y(), a.z() * b.x() - a.x() * b.z(), a.x() * b.y() - a.y() * b.x());
    }

    private static double dot(P3 a, P3 b) {
        return a.x() * b.x() + a.y() * b.y() + a.z() * b.z();
    }

    /** 投影：返回 {屏幕 x, 屏幕 y, 深度}；在相机后方时返回 null。 */
    private double[] proj(P3 p) {
        P3 d = p.minus(eye);
        double z = dot(d, fw);
        if (z < 2) {
            return null;
        }
        return new double[]{cx + dot(d, rt) * focal / z, cy - dot(d, upv) * focal / z, z};
    }

    // ------------------------------------------------------------------ 场景构建

    /** 巷道局部坐标系：沿巷道方向 t、侧向 s、断面向上 u。 */
    private static P3[] frame(P3 t) {
        P3 ref = Math.abs(t.y()) > 0.9 ? new P3(0, 0, 1) : new P3(0, 1, 0);
        P3 s = cross(t, ref).unit();
        P3 u = cross(s, t).unit();
        return new P3[]{t, s, u};
    }

    /** 断面轮廓（局部 s、u 坐标），从底板一侧开始逆时针。 */
    private static double[][] profile(Roadway r) {
        double w = r.width();
        double h = r.height();
        if (r.shape() == MineLayout3D.Shape.RECT) {
            return new double[][]{{-w / 2, 0}, {w / 2, 0}, {w / 2, h}, {-w / 2, h}};
        }
        double hw = h - w / 2;
        List<double[]> pts = new ArrayList<>(List.of(new double[]{-w / 2, 0}, new double[]{w / 2, 0}));
        for (int i = 0; i <= 6; i++) {
            double a = Math.PI * i / 6;
            pts.add(new double[]{w / 2 * Math.cos(a), hw + w / 2 * Math.sin(a)});
        }
        return pts.toArray(double[][]::new);
    }

    private void tunnel(Roadway r, List<Poly> out) {
        double[][] prof = profile(r);
        Color wall = switch (r.air()) {
            case INTAKE, SHAFT_IN -> WALL_IN;
            case RETURN, SHAFT_OUT -> WALL_OUT;
            case FACE -> WALL_FACE;
            case HEADING -> WALL_HEAD;
        };
        boolean outburst = has("F19") && (r.id().equals("face") || r.id().equals("tail"));
        if (outburst && ((int) (phase * 2.5)) % 2 == 0) {
            wall = BAD;
        }
        if (r.id().equals("heading") && !fanRunning()) {
            wall = Color.web("#64748B");
        }
        for (int i = 1; i < r.line().size(); i++) {
            P3 a = r.line().get(i - 1);
            P3 b = r.line().get(i);
            P3 seg = b.minus(a);
            double len = seg.len();
            P3[] f = frame(seg.unit());
            int n = Math.max(1, (int) Math.ceil(len / 12));
            for (int k = 0; k < n; k++) {
                P3 c0 = a.plus(seg.times((double) k / n));
                P3 c1 = a.plus(seg.times((double) (k + 1) / n));
                for (int j = 0; j < prof.length; j++) {
                    double[] p0 = prof[j];
                    double[] p1 = prof[(j + 1) % prof.length];
                    P3 q0 = c0.plus(f[1].times(p0[0])).plus(f[2].times(p0[1]));
                    P3 q1 = c0.plus(f[1].times(p1[0])).plus(f[2].times(p1[1]));
                    P3 q2 = c1.plus(f[1].times(p1[0])).plus(f[2].times(p1[1]));
                    P3 q3 = c1.plus(f[1].times(p0[0])).plus(f[2].times(p0[1]));
                    boolean floor = j == 0;
                    // 剖切显示：朝向观察者的近侧墙体与顶板只画淡轮廓，远侧墙体实心，便于看到巷道内部
                    P3 mid = c0.plus(c1).times(0.5).plus(f[2].times(r.height() / 2));
                    P3 cen = q0.plus(q1).plus(q2).plus(q3).times(0.25);
                    boolean near = dot(cen.minus(mid), eye.minus(cen)) > 0;
                    Color face = floor ? FLOOR : r.id().startsWith("shaft") ? wall : ROCK;
                    double alpha = floor ? 0.98 : near ? 0.06 : 0.92;
                    out.add(new Poly(new P3[]{q0, q1, q2, q3}, face, alpha, null, true));
                }
                if (k % 2 == 0) {
                    // 支护断面线（每约 24 m 一圈），表现巷道的立体轮廓
                    P3[] ring = new P3[prof.length];
                    for (int j = 0; j < prof.length; j++) {
                        ring[j] = c0.plus(f[1].times(prof[j][0])).plus(f[2].times(prof[j][1]));
                    }
                    rings.add(new Ring(ring, wall));
                }
            }
        }
    }

    private static void box(List<Poly> out, P3 c, double sx, double sy, double sz, Color col, double alpha, Color stroke) {
        double x0 = c.x() - sx / 2;
        double x1 = c.x() + sx / 2;
        double z0 = c.z() - sz / 2;
        double z1 = c.z() + sz / 2;
        double y0 = c.y();
        double y1 = c.y() + sy;
        P3 a = new P3(x0, y0, z0);
        P3 b = new P3(x1, y0, z0);
        P3 cc = new P3(x1, y0, z1);
        P3 d = new P3(x0, y0, z1);
        P3 e = new P3(x0, y1, z0);
        P3 f = new P3(x1, y1, z0);
        P3 g = new P3(x1, y1, z1);
        P3 h = new P3(x0, y1, z1);
        out.add(new Poly(new P3[]{e, f, g, h}, col, alpha, stroke, true));
        out.add(new Poly(new P3[]{a, b, f, e}, col, alpha, stroke, true));
        out.add(new Poly(new P3[]{d, cc, g, h}, col, alpha, stroke, true));
        out.add(new Poly(new P3[]{a, d, h, e}, col, alpha, stroke, true));
        out.add(new Poly(new P3[]{b, cc, g, f}, col, alpha, stroke, true));
    }

    private void equipment(List<Poly> out) {
        boolean k1 = power("K1");
        boolean k2 = power("K2");
        Color off = Color.web("#475569");
        // 液压支架：沿工作面采空区一侧，按中心距 1.75 m 推算 114 架（电液控制为本质安全型，不在断电范围内）
        int n = (int) Math.round(MineLayout3D.FACE_LENGTH / 1.75);
        double sh = shearer * MineLayout3D.FACE_LENGTH;
        for (int i = 0; i < n; i++) {
            double x = 1 + i * 1.75;
            boolean moving = Math.abs(x - (sh - 8)) < 6;           // 跟机移架区（推算）
            box(out, new P3(x, 0, 162.0), 1.5, 2.9, 3.2, moving ? Color.web("#FCD34D") : Color.web("#94A3B8"), 1, null);
        }
        // 刮板输送机（煤壁侧）
        box(out, new P3(100, 0, 158.0), 200, 0.45, 1.0, k1 ? Color.web("#CBD5E1") : off, 1, k1 ? null : BAD);
        // 采煤机
        box(out, new P3(sh, 0.45, 158.2), 11, 1.6, 2.2, k1 ? Color.web("#F59E0B") : off, 1, k1 ? null : BAD);
        box(out, new P3(sh - 6.2, 0.4, 157.6), 1.4, 2.6, 2.4, k1 ? Color.web("#FBBF24") : off, 1, k1 ? null : BAD);
        box(out, new P3(sh + 6.2, 0.4, 157.6), 1.4, 2.6, 2.4, k1 ? Color.web("#FBBF24") : off, 1, k1 ? null : BAD);
        // 运输巷带式输送机（不在 K1 断电范围内）
        box(out, new P3(-1.4, 0, 60), 1.2, 0.9, 200, Color.web("#64748B"), 1, null);
        // 掘进机
        box(out, new P3(120, 0, 75), 3.0, 2.2, 9, k2 ? Color.web("#F59E0B") : off, 1, k2 ? null : BAD);
        // 一采区变电所（K4 控制）
        P3 st = lay.position("K4");
        box(out, new P3(st.x() + 6, 0, st.z() - 4.5), 8, 2.6, 4, power("K4") ? Color.web("#A78BFA") : off, 1, power("K4") ? null : BAD);
        // 分站、断电器
        for (String s : List.of("ST18", "ST19", "ST20")) {
            int region = lay.anchors().get(s).region();
            boolean on = online.getOrDefault(region, true);
            boolean blink = !on && ((int) (phase * 3)) % 2 == 0;
            P3 p = lay.position(s);
            box(out, new P3(p.x(), 0, p.z()), 0.9, 1.4, 0.7, blink ? BAD : Color.web("#3B82F6"), 1, on ? null : BAD);
        }
        for (String k : List.of("K1", "K2", "K3", "K4")) {
            P3 p = lay.position(k);
            box(out, new P3(p.x(), 0, p.z()), 0.7, 1.1, 0.6, power(k) ? Color.web("#10B981") : BAD, 1, null);
        }
        // 局部通风机（JF1）
        P3 fan = lay.position("JF1");
        box(out, new P3(fan.x(), 0.6, fan.z()), 3.2, 1.1, 1.1, fanRunning() ? Color.web("#22C55E") : Color.web("#64748B"), 1,
                has("F07") ? BAD : null);
        // 地面中心站
        box(out, new P3(-60, 60, -62), 18, 6, 10, Color.web("#1E3A8A"), 1, null);
        // 传感器（吊挂在顶板下）
        for (String id : List.of("T0", "T1", "T2", "FS1", "WD1", "CO1", "T3", "T4", "T5", "FS2")) {
            P3 p = lay.position(id);
            if (p != null) {
                box(out, new P3(p.x(), p.y() - 0.6, p.z()), 0.35, 0.6, 0.35, sensorColor(id), 1, null);
            }
        }
    }

    private Color sensorColor(String id) {
        JsonNode p = points.get(id);
        if (p == null) {
            return MUTED;
        }
        boolean blink = ((int) (phase * 3)) % 2 == 0;
        for (FaultDetector.Hit h : hits) {
            if (!h.target().equals(id)) {
                continue;
            }
            return switch (h.fault().id()) {
                case "F08" -> Color.web("#64748B");
                case "F09" -> blink ? Color.web("#C084FC") : Color.web("#7C3AED");
                case "F10" -> Color.web("#93C5FD");
                default -> h.fault().level().equals("critical") ? (blink ? BAD : Color.web("#B91C1C")) : (blink ? WARN : Color.web("#B45309"));
            };
        }
        return OK;
    }

    // ------------------------------------------------------------------ 绘制

    private void draw() {
        double w = canvas.getWidth();
        double h = canvas.getHeight();
        if (w < 50 || h < 50) {
            return;
        }
        camera(w, h);
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.setFill(new LinearGradient(0, 0, 0, 1, true, CycleMethod.NO_CYCLE,
                new Stop(0, BG_TOP), new Stop(1, BG_BOTTOM)));
        g.fillRect(0, 0, w, h);
        picks.clear();
        rings.clear();
        placed.clear();
        surfaceGrid(g);
        List<Poly> polys = new ArrayList<>();
        for (Roadway r : lay.roadways().values()) {
            tunnel(r, polys);
        }
        equipment(polys);
        render(g, polys);
        g.setLineWidth(0.8);
        for (Ring r : rings) {
            g.setStroke(r.c().deriveColor(0, 1, 1, 0.45));
            for (int i = 0; i < r.pts().length; i++) {
                line3(g, r.pts()[i], r.pts()[(i + 1) % r.pts().length]);
            }
        }
        duct(g);
        cable(g);
        airflow(g);
        gas(g);
        sections(g);
        if (overlay.equals("interlock")) {
            interlockOverlay(g);
        }
        labels(g);
        overlay(g, w, h);
    }

    /** 画家算法：按平均深度由远到近；平面明暗 = 环境光 0.55 ＋ 漫反射 0.45×|n·L|。 */
    private void render(GraphicsContext g, List<Poly> polys) {
        P3 light = new P3(-0.35, 0.85, 0.4).unit();
        record Drawn(double[] xs, double[] ys, double depth, Color c, double alpha, Color stroke) {
        }
        List<Drawn> list = new ArrayList<>(polys.size());
        for (Poly p : polys) {
            double[] xs = new double[p.pts().length];
            double[] ys = new double[p.pts().length];
            double depth = 0;
            boolean ok = true;
            for (int i = 0; i < p.pts().length; i++) {
                double[] q = proj(p.pts()[i]);
                if (q == null) {
                    ok = false;
                    break;
                }
                xs[i] = q[0];
                ys[i] = q[1];
                depth += q[2];
            }
            if (!ok) {
                continue;
            }
            Color c = p.fill();
            if (p.shade()) {
                P3 n = cross(p.pts()[1].minus(p.pts()[0]), p.pts()[2].minus(p.pts()[0])).unit();
                double k = 0.55 + 0.45 * Math.abs(dot(n, light));
                c = c.deriveColor(0, 1, k, 1);
            }
            list.add(new Drawn(xs, ys, depth / p.pts().length, c, p.alpha(), p.stroke()));
        }
        list.sort((a, b) -> Double.compare(b.depth(), a.depth()));
        for (Drawn d : list) {
            g.setGlobalAlpha(d.alpha());
            g.setFill(d.c());
            g.fillPolygon(d.xs(), d.ys(), d.xs().length);
            if (d.stroke() != null) {
                g.setGlobalAlpha(1);
                g.setStroke(d.stroke());
                g.setLineWidth(1.6);
                g.strokePolygon(d.xs(), d.ys(), d.xs().length);
            }
        }
        g.setGlobalAlpha(1);
    }

    private void surfaceGrid(GraphicsContext g) {
        g.setStroke(Color.web("#1E2E4D"));
        g.setLineWidth(1);
        for (int x = -100; x <= 340; x += 40) {
            line3(g, new P3(x, 60, -80), new P3(x, 60, 200));
        }
        for (int z = -80; z <= 200; z += 40) {
            line3(g, new P3(-100, 60, z), new P3(340, 60, z));
        }
    }

    private void line3(GraphicsContext g, P3 a, P3 b) {
        double[] p = proj(a);
        double[] q = proj(b);
        if (p != null && q != null) {
            g.strokeLine(p[0], p[1], q[0], q[1]);
        }
    }

    private void polyline(GraphicsContext g, List<P3> pts) {
        for (int i = 1; i < pts.size(); i++) {
            line3(g, pts.get(i - 1), pts.get(i));
        }
    }

    /** 风筒：局部通风机 → 沿大巷 → 掘进巷道一帮，末端距工作面 5 m。 */
    private List<P3> ductPath() {
        P3 fan = lay.position("JF1");
        return List.of(new P3(fan.x() + 1.6, 2.6, fan.z()), new P3(118, 2.6, fan.z()), new P3(118.4, 2.6, -38), new P3(118.4, 2.6, 75));
    }

    private void duct(GraphicsContext g) {
        boolean run = fanRunning();
        List<P3> path = ductPath();
        g.setLineCap(StrokeLineCap.ROUND);
        for (int i = 1; i < path.size(); i++) {
            double[] p = proj(path.get(i - 1));
            double[] q = proj(path.get(i));
            if (p == null || q == null) {
                continue;
            }
            g.setStroke(run ? Color.web("#FDE047", 0.85) : Color.web("#94A3B8", 0.9));
            g.setLineWidth(Math.max(1.5, 0.8 * focal / ((p[2] + q[2]) / 2)));
            g.strokeLine(p[0], p[1], q[0], q[1]);
        }
        // 叶轮
        P3 fan = lay.position("JF1");
        double[] c = proj(new P3(fan.x() - 1.7, 1.15, fan.z()));
        if (c != null) {
            double r = Math.max(4, 0.55 * focal / c[2]);
            g.setStroke(run ? Color.web("#BBF7D0") : Color.web("#94A3B8"));
            g.setLineWidth(1.5);
            for (int i = 0; i < 3; i++) {
                double a = fanAngle + i * Math.PI * 2 / 3;
                g.strokeLine(c[0], c[1], c[0] + r * Math.cos(a), c[1] + r * Math.sin(a));
            }
            if (has("F07")) {
                tag(g, c[0], c[1] - r - 12, "风电闭锁", BAD);
            }
        }
    }

    /** 通信电缆：地面中心站 → 进风井 → 大巷 → 各分站；数据包粒子按链路状态流动。 */
    private void cable(GraphicsContext g) {
        P3 s18 = lay.position("ST18");
        P3 s19 = lay.position("ST19");
        P3 s20 = lay.position("ST20");
        double y = 3.4;
        List<P3> trunk = List.of(new P3(-60, 60, -57), new P3(-58, 60, -42), new P3(-58, y, -42), new P3(0 - 2.2, y, -42));
        Map<Integer, List<P3>> branch = Map.of(
                18, List.of(new P3(-2.2, y, -42), new P3(-2.2, y, s18.z()), new P3(s18.x(), 1.4, s18.z())),
                19, List.of(new P3(-2.2, y, -42), new P3(s19.x(), y, -42), new P3(s19.x(), 1.4, s19.z())),
                20, List.of(new P3(-2.2, y, -42), new P3(258, y, -42), new P3(258, y, -12), new P3(s20.x(), y, -12), new P3(s20.x(), 1.4, s20.z())));
        g.setLineDashes();
        g.setStroke(CABLE);
        g.setLineWidth(2);
        polyline(g, trunk);
        for (Map.Entry<Integer, List<P3>> e : branch.entrySet()) {
            int r = e.getKey();
            JsonNode l = links.get(r);
            boolean down = l != null && l.path("down").asBoolean();
            boolean frozen = l != null && l.path("frozen").asBoolean();
            boolean slow = l != null && l.path("latencyMs").asLong() > 0;
            boolean thin = l != null && l.path("bandwidthBps").asLong() > 0;
            boolean off = !online.getOrDefault(r, true);
            Color c = down || off ? BAD : frozen ? Color.web("#64748B") : slow ? WARN : CABLE;
            g.setStroke(c);
            g.setLineWidth(thin ? 1 : 2);
            if (down || off) {
                g.setLineDashes(6, 5);
            }
            List<P3> pts = e.getValue();
            if (down) {
                // 断点：分支中部断开并标红叉
                List<P3> a = pts.subList(0, pts.size() - 1);
                polyline(g, a);
                P3 m1 = pts.get(pts.size() - 2);
                P3 m2 = pts.get(pts.size() - 1);
                double[] q = proj(m1.plus(m2.minus(m1).times(0.5)));
                if (q != null) {
                    g.setLineDashes();
                    g.setStroke(BAD);
                    g.setLineWidth(2.5);
                    g.strokeLine(q[0] - 7, q[1] - 7, q[0] + 7, q[1] + 7);
                    g.strokeLine(q[0] - 7, q[1] + 7, q[0] + 7, q[1] - 7);
                    tag(g, q[0], q[1] - 16, "区域" + r + " 链路断开", BAD);
                }
            } else {
                polyline(g, pts);
            }
            g.setLineDashes();
            // 数据包：沿 trunk＋分支流动
            if (!down && !frozen && !off) {
                List<P3> all = new ArrayList<>(trunk);
                all.addAll(pts.subList(1, pts.size()));
                double speed = slow ? 0.08 : 0.25;
                int count = thin ? 2 : 5;
                boolean corrupt = l != null && l.path("pendingFaults").asLong() > 0;
                for (int i = 0; i < count; i++) {
                    double t = (phase * speed + (double) i / count) % 1.0;
                    double[] q = proj(along(all, t));
                    if (q != null) {
                        g.setFill(corrupt && i % 2 == 0 ? BAD : Color.web("#A5F3FC"));
                        g.fillOval(q[0] - 2.5, q[1] - 2.5, 5, 5);
                    }
                }
            }
            if (off) {
                double[] q = proj(lay.position(r == 18 ? "ST18" : r == 19 ? "ST19" : "ST20").plus(new P3(0, 3, 0)));
                if (q != null) {
                    tag(g, q[0], q[1], "分站" + (r - 17 < 10 ? "0" : "") + (r - 17) + " 通信中断", BAD);
                }
            }
        }
        // 断电器到被控设备的馈电线（馈电异常时闪烁）
        if (has("F11")) {
            for (FaultDetector.Hit h : hits) {
                if (h.fault().id().equals("F11")) {
                    P3 k = lay.position(h.target());
                    if (k != null && ((int) (phase * 4)) % 2 == 0) {
                        double[] q = proj(k.plus(new P3(0, 2, 0)));
                        if (q != null) {
                            tag(g, q[0], q[1], h.target() + " 馈电异常", WARN);
                        }
                    }
                }
            }
        }
    }

    private static P3 along(List<P3> pts, double t) {
        double total = 0;
        for (int i = 1; i < pts.size(); i++) {
            total += pts.get(i).minus(pts.get(i - 1)).len();
        }
        double d = t * total;
        for (int i = 1; i < pts.size(); i++) {
            P3 a = pts.get(i - 1);
            P3 seg = pts.get(i).minus(a);
            double l = seg.len();
            if (d <= l) {
                return a.plus(seg.times(l == 0 ? 0 : d / l));
            }
            d -= l;
        }
        return pts.get(pts.size() - 1);
    }

    /** 风流粒子：进风蓝、回风橙；速度按风速测点，局部通风机停风时掘进巷道无风流。 */
    private void airflow(GraphicsContext g) {
        for (MineLayout3D.FlowPath f : lay.flows()) {
            List<P3> path = new ArrayList<>();
            List<Boolean> fresh = new ArrayList<>();
            for (String spec : f.roadways()) {
                String[] parts = spec.split(":");
                Roadway r = lay.roadways().get(parts[0]);
                double from = 0;
                double to = r.length();
                if (parts.length > 1) {
                    String[] ab = parts[1].split("-");
                    from = Double.parseDouble(ab[0]);
                    to = Double.parseDouble(ab[1]);
                }
                boolean in = r.air() == MineLayout3D.Air.INTAKE || r.air() == MineLayout3D.Air.SHAFT_IN;
                for (double d = from; d <= to + 0.01; d += 6) {
                    path.add(r.at(d).plus(new P3(0, r.height() * 0.55, 0)));
                    fresh.add(in);
                }
            }
            if (f.region() == 19) {
                // 掘进巷道：风筒出风到工作面，再沿巷道回到大巷；局部通风机停风时没有风流
                if (!fanRunning()) {
                    continue;
                }
            }
            double v = 1.5;
            JsonNode sp = points.get(f.speedPoint());
            if (sp != null && "风速".equals(sp.path("kind").asText()) && sp.path("value").isNumber()) {
                v = sp.path("value").asDouble();
            }
            double total = 0;
            for (int i = 1; i < path.size(); i++) {
                total += path.get(i).minus(path.get(i - 1)).len();
            }
            int count = (int) Math.max(6, total / 14);
            double speed = clamp(v, 0, 6) * 6;                    // 视觉速度：m/s ×6 倍
            for (int i = 0; i < count; i++) {
                double t = ((phase * speed / total) + (double) i / count) % 1.0;
                int idx = (int) Math.min(path.size() - 1, Math.floor(t * (path.size() - 1)));
                double[] q = proj(along(path, t));
                if (q == null) {
                    continue;
                }
                double r = Math.max(1.2, 0.7 * focal / q[2]);
                g.setFill((fresh.get(idx) ? FRESH : STALE).deriveColor(0, 1, 1, 0.8));
                g.fillOval(q[0] - r, q[1] - r, r * 2, r * 2);
            }
        }
    }

    /** 瓦斯云：甲烷超限测点沿风流下游 30 m 范围内的半透明云团，报警琥珀、断电红。 */
    private void gas(GraphicsContext g) {
        for (FaultDetector.Hit h : hits) {
            String id = h.fault().id();
            if (!id.equals("F01") && !id.equals("F03")) {
                continue;
            }
            MineLayout3D.Anchor a = lay.anchors().get(h.target());
            if (a == null) {
                continue;
            }
            Roadway r = lay.roadways().get(a.roadway());
            JsonNode p = points.get(h.target());
            boolean cut = p != null && p.path("cut").isNumber() && p.path("value").asDouble() >= p.path("cut").asDouble();
            Color c = id.equals("F03") ? Color.web("#9CA3AF") : cut ? BAD : WARN;
            for (int k = 0; k < 7; k++) {
                double d = a.along() + k * 5 - 4 + Math.sin(phase * 1.5 + k) * 1.5;
                P3 pos = d > r.length() && a.roadway().equals("face") ? lay.roadways().get("tail").at(d - r.length())
                        : r.at(Math.min(d, r.length()));
                double[] q = proj(pos.plus(new P3(0, 2.0, 0)));
                if (q == null) {
                    continue;
                }
                double rad = Math.max(6, (3.2 + k * 0.25) * focal / q[2]);
                g.setFill(c.deriveColor(0, 1, 1, 0.16 + 0.06 * Math.sin(phase * 3 + k)));
                g.fillOval(q[0] - rad, q[1] - rad * 0.7, rad * 2, rad * 1.4);
            }
        }
    }

    /** 横截面剖切位置：断面线框＋剖切号。 */
    private void sections(GraphicsContext g) {
        for (MineLayout3D.Section sec : lay.sections()) {
            Roadway r = lay.roadways().get(sec.roadway());
            P3 c = r.at(sec.along());
            P3 dir = r.at(Math.min(r.length(), sec.along() + 1)).minus(r.at(Math.max(0, sec.along() - 1))).unit();
            P3[] f = frame(dir);
            double[][] prof = profile(r);
            g.setStroke(Color.web("#F8FAFC", 0.9));
            g.setLineWidth(1.4);
            g.setLineDashes(5, 4);
            for (int j = 0; j < prof.length; j++) {
                double[] a = prof[j];
                double[] b = prof[(j + 1) % prof.length];
                line3(g, c.plus(f[1].times(a[0] * 1.15)).plus(f[2].times(a[1] * 1.1)), c.plus(f[1].times(b[0] * 1.15)).plus(f[2].times(b[1] * 1.1)));
            }
            g.setLineDashes();
            double[] q = proj(c.plus(f[1].times(r.width() * 0.75)).plus(f[2].times(r.height() * 1.2)));
            if (q != null) {
                g.setFill(Color.web("#F8FAFC"));
                g.fillOval(q[0] - 9, q[1] - 9, 18, 18);
                g.setFill(Color.web("#0F172A"));
                g.setFont(Font.font(null, FontWeight.BOLD, 11));
                g.setTextAlign(TextAlignment.CENTER);
                g.setTextBaseline(VPos.CENTER);
                g.fillText(sec.id(), q[0], q[1]);
                placed.add(new double[]{q[0] - 10, q[1] - 10, 20, 20});
            }
        }
    }

    /** 闭锁关系：测点到受控断电器的连线，断电器的断电范围内巷道底板着色。 */
    private void interlockOverlay(GraphicsContext g) {
        for (Map.Entry<String, List<String>> e : cutRange.entrySet()) {
            boolean cut = !power(e.getKey());
            for (String rid : e.getValue()) {
                Roadway r = lay.roadways().get(rid);
                if (r == null) {
                    continue;
                }
                g.setStroke(cut ? BAD.deriveColor(0, 1, 1, 0.75) : Color.web("#FCA5A5", 0.45));
                g.setLineWidth(Math.max(3, 3.2 * focal / dist));
                for (int i = 1; i < r.line().size(); i++) {
                    line3(g, r.line().get(i - 1).plus(new P3(0, 0.05, 0)), r.line().get(i).plus(new P3(0, 0.05, 0)));
                }
                P3 mid = r.at(r.length() * 0.35);
                double[] q = proj(mid.plus(new P3(0, r.height() + 6, 0)));
                if (q != null) {
                    tag(g, q[0], q[1], e.getKey() + " 断电范围", cut ? BAD : Color.web("#FCA5A5"));
                }
            }
        }
        g.setLineDashes(7, 5);
        for (String[] l : interlocks) {
            P3 a = lay.position(l[0]);
            P3 b = lay.position(l[1]);
            if (a == null || b == null) {
                continue;
            }
            P3 up = new P3(0, 14, 0);
            boolean remote = l[2].startsWith("异地");
            g.setStroke(remote ? Color.web("#C084FC") : Color.web("#FDE047"));
            g.setLineWidth(1.6);
            line3(g, a, a.plus(up));
            line3(g, a.plus(up), b.plus(up));
            line3(g, b.plus(up), b);
            P3 m = a.plus(b).times(0.5).plus(up);
            double[] q = proj(m);
            if (q != null) {
                tag(g, q[0], q[1], l[0] + "→" + l[1] + " " + l[2], remote ? Color.web("#C084FC") : Color.web("#FDE047"));
            }
        }
        g.setLineDashes();
    }

    private void labels(GraphicsContext g) {
        // 测点
        List<String> order = new ArrayList<>(List.of("T0", "T1", "T2", "FS1", "WD1", "CO1", "T3", "T4", "T5", "FS2", "JF1"));
        order.sort(Comparator.comparingInt(x -> hits.stream().anyMatch(h -> h.target().equals(x)) ? 0 : 1));
        for (String id : order) {
            P3 pos = lay.position(id);
            JsonNode p = points.get(id);
            if (pos == null || p == null) {
                continue;
            }
            double[] q = proj(pos.plus(new P3(0, 1.2, 0)));
            if (q == null) {
                continue;
            }
            String val = valueText(p);
            Color c = sensorColor(id);
            boolean fault = hits.stream().anyMatch(h -> h.target().equals(id) && h.fault().id().equals("F08"));
            String label = id + " " + (fault ? "断线" : val);
            Color lc = c == OK ? INK : c;
            if (overlay.equals("ledger")) {
                String[] d = ledger.get(id);
                label = id + " " + (d == null ? "未入台账" : d[0] + " · 到期 " + d[1].substring(0, Math.min(10, d[1].length())));
                lc = d == null ? MUTED : d[0].equals("正常") ? OK : d[0].contains("超期") || d[0].contains("逾期") || d[0].contains("8h") || d[0].contains("超差") ? BAD : WARN;
            }
            tag(g, q[0], q[1] - 10, label, lc);
            if (fault) {
                g.setStroke(BAD);
                g.setLineWidth(2);
                g.strokeLine(q[0] - 5, q[1] - 5, q[0] + 5, q[1] + 5);
                g.strokeLine(q[0] - 5, q[1] + 5, q[0] + 5, q[1] - 5);
            }
            if (hits.stream().anyMatch(h -> h.target().equals(id) && h.fault().id().equals("F10"))) {
                g.setStroke(Color.web("#93C5FD"));
                g.setLineDashes(3, 3);
                g.strokeOval(q[0] - 11, q[1] - 11, 22, 22);
                g.setLineDashes();
            }
            MineLayout3D.Anchor a = lay.anchors().get(id);
            StringBuilder sb = new StringBuilder(p.path("name").asText() + "（" + id + "）\n当前值 " + val);
            if (p.path("alarm").isNumber()) {
                sb.append("\n报警 ").append(p.path("alarm").asDouble()).append("　断电 ").append(p.path("cut").asDouble())
                        .append("　复电 ").append(p.path("restore").asDouble());
            }
            sb.append("\n状态 ").append(p.path("statusText").asText()).append("\n安放：").append(a.basis());
            String[] lg = ledger.get(id);
            if (lg != null) {
                sb.append("\n台账 ").append(lg[6]).append("（").append(lg[7]).append("）：").append(lg[0]).append("，上次调校 ").append(lg[3])
                        .append("，到期 ").append(lg[1]).append("\n调校周期 ").append(lg[4]);
                if (!lg[5].isEmpty()) {
                    sb.append("\n").append(lg[5]);
                }
            } else if (overlay.equals("ledger")) {
                sb.append("\n台账：该测点未登记传感器");
            }
            for (FaultDetector.Hit h : hits) {
                if (h.target().equals(id)) {
                    sb.append("\n故障 ").append(h.fault().id()).append(" ").append(h.fault().name()).append("：").append(h.evidence());
                }
            }
            picks.add(new Pick(q[0], q[1], sb.toString()));
        }
        // 知识库告警标签
        for (FaultDetector.Hit h : hits) {
            if (h.fault().id().equals("F19") || h.fault().id().equals("F20")) {
                P3 pos = lay.position(h.target());
                if (pos != null) {
                    double[] q = proj(pos.plus(new P3(0, 4.5, 0)));
                    if (q != null) {
                        tag(g, q[0], q[1] - 18, h.targetName().split(" ")[0], h.fault().id().equals("F19") ? BAD : Color.web("#93C5FD"));
                    }
                }
            }
        }
        // 分站、断电器
        for (String id : List.of("ST18", "ST19", "ST20", "K1", "K2", "K3", "K4")) {
            P3 pos = lay.position(id);
            double[] q = proj(pos.plus(new P3(0, 1.8, 0)));
            if (q == null) {
                continue;
            }
            MineLayout3D.Anchor a = lay.anchors().get(id);
            String text;
            if (id.startsWith("ST")) {
                boolean on = online.getOrDefault(a.region(), true);
                text = "分站（区域" + a.region() + "）" + (on ? "通信正常" : "通信中断") + "\n" + a.basis();
            } else {
                JsonNode k = relays.get(id);
                text = (k == null ? id : k.path("name").asText()) + "\n" + (power(id) ? "供电" : "断电") + "，馈电"
                        + (k != null && k.path("feed").asBoolean() ? "有电" : "无电") + "\n" + a.basis();
                if (!power(id)) {
                    tag(g, q[0], q[1], id + " 断电", BAD);
                }
            }
            picks.add(new Pick(q[0], q[1], text));
        }
        // 巷道名称
        for (Roadway r : lay.roadways().values()) {
            if (r.id().startsWith("shaft") || r.id().equals("link")) {
                text3(g, r.at(r.length() * 0.5).plus(new P3(8, 0, 0)), r.name(), MUTED, 11, false);
                continue;
            }
            text3(g, r.at(r.length() * 0.5).plus(new P3(0, r.height() + 2, 0)), r.name(), INK, 12, true);
        }
        text3(g, new P3(-60, 70, -62), "地面中心站  主机A " + (hostA ? (activeA ? "工作" : "备用") : "故障") + " · 主机B "
                + (hostB ? (!activeA ? "工作" : "热备") : "故障"), hostA && hostB ? INK : BAD, 12, true);
        if (focusTarget != null) {
            P3 pos = lay.position(focusTarget);
            double[] q = pos == null ? null : proj(pos);
            if (q != null) {
                double r = 16 + 5 * Math.sin(phase * 4);
                g.setStroke(Color.web("#F8FAFC"));
                g.setLineWidth(1.5);
                g.strokeOval(q[0] - r, q[1] - r, r * 2, r * 2);
            }
        }
    }

    private static String valueText(JsonNode p) {
        double v = p.path("value").asDouble(Double.NaN);
        if (Double.isNaN(v)) {
            return "—";
        }
        String kind = p.path("kind").asText();
        if (kind.equals("局部通风机开停")) {
            return v >= 0.5 ? "运行" : "停止";
        }
        return String.format(kind.equals("一氧化碳") ? "%.0f %s" : "%.2f %s", v, p.path("unit").asText()).trim();
    }

    private static double textWidth(String s, Font f) {
        MEASURE.setFont(f);
        MEASURE.setText(s);
        return MEASURE.getLayoutBounds().getWidth();
    }

    /** 申请一块标签区域；与已画标签重叠时返回 false。 */
    private boolean place(double x, double y, double w, double h) {
        for (double[] r : placed) {
            if (x < r[0] + r[2] && x + w > r[0] && y < r[1] + r[3] && y + h > r[1]) {
                return false;
            }
        }
        placed.add(new double[]{x, y, w, h});
        return true;
    }

    private void text3(GraphicsContext g, P3 p, String s, Color c, double size, boolean bold) {
        double[] q = proj(p);
        if (q == null) {
            return;
        }
        Font f = Font.font(null, bold ? FontWeight.BOLD : FontWeight.NORMAL, size);
        double w = textWidth(s, f) + 10;
        if (!place(q[0] - w / 2, q[1] - size * 0.8, w, size * 1.6)) {
            return;
        }
        g.setFont(f);
        g.setTextAlign(TextAlignment.CENTER);
        g.setTextBaseline(VPos.CENTER);
        g.setFill(Color.web("#0B1426", 0.65));
        g.fillRoundRect(q[0] - w / 2, q[1] - size * 0.75, w, size * 1.5, 6, 6);
        g.setFill(c);
        g.fillText(s, q[0], q[1]);
    }

    private boolean tag(GraphicsContext g, double x, double y, String s, Color c) {
        Font f = Font.font(null, FontWeight.BOLD, 11);
        double w = textWidth(s, f) + 12;
        if (!place(x - w / 2, y - 9, w, 18)) {
            return false;
        }
        g.setFont(f);
        g.setTextAlign(TextAlignment.CENTER);
        g.setTextBaseline(VPos.CENTER);
        g.setFill(Color.web("#0B1426", 0.82));
        g.fillRoundRect(x - w / 2, y - 9, w, 18, 8, 8);
        g.setStroke(c);
        g.setLineWidth(1);
        g.strokeRoundRect(x - w / 2, y - 9, w, 18, 8, 8);
        g.setFill(c);
        g.fillText(s, x, y);
        return true;
    }

    private void overlay(GraphicsContext g, double w, double h) {
        if (replayText != null) {
            Font f = Font.font(null, FontWeight.BOLD, 13);
            double tw = textWidth(replayText, f) + 24;
            g.setFill(Color.web("#1D4ED8", 0.92));
            g.fillRoundRect(w / 2 - tw / 2, 38, tw, 28, 10, 10);
            g.setFill(Color.WHITE);
            g.setFont(f);
            g.setTextAlign(TextAlignment.CENTER);
            g.setTextBaseline(VPos.CENTER);
            g.fillText(replayText, w / 2, 52);
        }
        g.setTextAlign(TextAlignment.LEFT);
        g.setTextBaseline(VPos.CENTER);
        double x = 14;
        double y = h - 16;
        Object[][] legend = {{FRESH, "进风"}, {STALE, "回风"}, {CABLE, "通信电缆"}, {Color.web("#FDE047"), "风筒"},
                {WARN, "报警"}, {BAD, "断电 / 故障"}};
        g.setFont(Font.font(11.5));
        for (Object[] l : legend) {
            g.setFill((Color) l[0]);
            g.fillOval(x, y - 5, 10, 10);
            g.setFill(INK);
            g.fillText((String) l[1], x + 15, y);
            x += 15 + ((String) l[1]).length() * 12 + 16;
        }
        g.setFill(MUTED);
        g.setTextAlign(TextAlignment.RIGHT);
        g.fillText("示意布置：巷道长度按比例缩短，断面为常见取值的假设；测点按 AQ 1029—2019 布置", w - 14, h - 38);
        g.fillText("左键拖动旋转 · 右键或 Shift 拖动平移 · 滚轮缩放 · 双击复位", w - 14, 16);
        // 指北针
        double[] o = proj(target);
        double[] n = proj(target.plus(new P3(0, 0, 30)));
        if (o != null && n != null) {
            double dx = n[0] - o[0];
            double dy = n[1] - o[1];
            double l = Math.hypot(dx, dy);
            if (l > 0.1) {
                double ax = 34;
                double ay = 34;
                g.setStroke(INK);
                g.setLineWidth(1.5);
                g.strokeLine(ax, ay, ax + dx / l * 16, ay + dy / l * 16);
                g.setTextAlign(TextAlignment.CENTER);
                g.setFill(INK);
                g.fillText("北", ax + dx / l * 26, ay + dy / l * 26);
            }
        }
    }

    @Override
    protected void layoutChildren() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
    }
}
