package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.eval.twin.FaultDetector;
import cn.edu.cumt.kjeval.eval.twin.MineLayout3D;
import cn.edu.cumt.kjeval.eval.twin.MineLayout3D.Anchor;
import cn.edu.cumt.kjeval.eval.twin.MineLayout3D.P3;
import cn.edu.cumt.kjeval.eval.twin.MineLayout3D.Roadway;
import com.fasterxml.jackson.databind.JsonNode;
import javafx.animation.AnimationTimer;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.RadialGradient;
import javafx.scene.paint.Stop;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.scene.text.TextAlignment;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleUnaryOperator;

/**
 * 巷道巡检漫游：在巷道内部以第三人称（或第一人称）行走巡检。
 * <p>
 * 场景由 {@link MineLayout3D} 的中心线与断面生成：围岩、煤壁、锚喷层、底板贴材质纹理（ambientCG，CC0 许可，见 tex/LICENSE-textures.txt），
 * 岩面按位置散列外凸形成不平整面；顶帮有金属网、W 钢带和 900 mm 网格的锚杆托盘；沿巷道布置与横截面一致的管道、吊挂电缆、风筒、
 * 带式输送机（槽形托辊）、液压支架、刮板输送机、采煤机（滚筒按直径与截深建模）、掘进机与巷道灯。
 * 照明为人员矿灯（聚光）、巷道灯（点光源）与弱环境光，远处雾化；用 {@link SoftRaster} 做深度缓冲光栅化。
 * <p>
 * 交互：W/S 前进后退、A/D 平移、鼠标拖动转向、Shift 加速、V 切换第一/第三人称、滚轮调整跟随距离；
 * 左上为小地图与方位，屏幕中心准心对准测点或设备时显示详情。行走范围限制在巷道断面内。
 * 场景为按设计参数生成的示意，不是激光扫描或倾斜摄影得到的实景模型。
 */
public final class TunnelWalkView extends Region {
    private static final double NEAR = 0.12;
    private static final double VIEW_RANGE = 95;
    private static final int FOG_RGB = 0x07090C;
    private static final Color INK = Color.web("#F1F5F9");
    private static final Color MUTED = Color.web("#94A3B8");
    private static final Color OK = Color.web("#34D399");
    private static final Color WARN = Color.web("#FBBF24");
    private static final Color BAD = Color.web("#F87171");

    private final MineLayout3D lay;
    private final Canvas canvas = new Canvas();
    private final List<P3> lamps = new ArrayList<>();

    // 实时状态
    private final Map<String, JsonNode> points = new HashMap<>();
    private final Map<String, JsonNode> relays = new HashMap<>();
    private final Map<Integer, Boolean> online = new HashMap<>();
    private List<FaultDetector.Hit> hits = List.of();
    private double shearer = 0.4;

    // 人员与相机
    private P3 pos;
    private double yaw;
    private double pitch = -0.06;
    private double follow = 3.4;
    private boolean firstPerson;
    private final Set<KeyCode> keys = EnumSet.noneOf(KeyCode.class);
    private double walkPhase;
    private boolean moving;
    private double dragX;
    private double dragY;
    private Runnable onExit = () -> { };

    // 剖切鸟瞰：同一场景在 CUT_H 高度水平剖切（去掉顶板），相机绕目标点旋转
    private static final double CUT_H = 2.3;
    private boolean orbit;
    private double oYaw = 2.4;
    private double oPitch = 0.75;
    private double oDist = 46;
    private P3 oTarget = new P3(0, 0, 0);

    // 投影
    private P3 eye;
    private P3 fw;
    private P3 rt;
    private P3 up;
    private double focal;
    private double cx;
    private double cy;
    private double phase;
    private long last;
    private long lastDraw;

    public TunnelWalkView(MineLayout3D lay) {
        this.lay = lay;
        getChildren().add(canvas);
        setMinSize(200, 200);
        canvas.setFocusTraversable(true);
        build();
        place("gate", 20, 0);
        canvas.setOnMousePressed(e -> {
            canvas.requestFocus();
            dragX = e.getX();
            dragY = e.getY();
        });
        canvas.setOnMouseDragged(e -> {
            if (orbit) {
                oYaw += (e.getX() - dragX) * 0.006;
                oPitch = clamp(oPitch + (e.getY() - dragY) * 0.004, 0.25, 1.45);
            } else {
                yaw += (e.getX() - dragX) * 0.006;
                pitch = clamp(pitch - (e.getY() - dragY) * 0.004, -0.9, 0.7);
            }
            dragX = e.getX();
            dragY = e.getY();
        });
        canvas.setOnScroll(e -> {
            if (orbit) {
                oDist = clamp(oDist * Math.pow(0.998, e.getDeltaY()), 12, 260);
            } else {
                follow = clamp(follow - e.getDeltaY() * 0.01, 2.2, 7);
            }
        });
        canvas.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.V) {
                firstPerson = !firstPerson;
            }
            if (e.getCode() == KeyCode.B) {
                setOrbit(!orbit);
            }
            if (e.getCode() == KeyCode.ESCAPE) {
                keys.clear();
                onExit.run();
                return;
            }
            keys.add(e.getCode());
        });
        canvas.setOnKeyReleased(e -> keys.remove(e.getCode()));
        new AnimationTimer() {
            @Override
            public void handle(long now) {
                double dt = last == 0 ? 0 : Math.min(0.1, (now - last) / 1e9);
                last = now;
                phase += dt;
                step(dt);
                if (now - lastDraw >= Ui.FRAME_NS && getWidth() > 50 && Ui.showing(TunnelWalkView.this)) {
                    lastDraw = now;
                    draw();
                }
            }
        }.start();
    }

    private static double clamp(double v, double a, double b) {
        return Math.max(a, Math.min(b, v));
    }

    // ------------------------------------------------------------------ 外部接口

    /** 把人员放到某条巷道距起点 along 米处，turn 为相对巷道方向的转角（弧度）。 */
    public void place(String roadway, double along, double turn) {
        Roadway r = lay.roadways().get(roadway);
        P3 a = r.at(along);
        P3 b = r.at(Math.min(r.length(), along + 1));
        P3 d = b.minus(a);
        yaw = Math.atan2(d.x(), d.z()) + turn;
        pos = new P3(a.x(), 0, a.z());
    }

    /** 转向使屏幕中心准心对准某个测点（演示与截图用）。 */
    public void aim(String anchorId) {
        P3 p = lay.position(anchorId);
        if (p == null) {
            return;
        }
        P3 at = anchorId.startsWith("ST") || anchorId.startsWith("K") ? new P3(p.x(), 0.8, p.z()) : p.minus(new P3(0, 0.25, 0));
        for (int i = 0; i < 5; i++) {
            camera(Math.max(getWidth(), 800), Math.max(getHeight(), 600));
            P3 d = at.minus(eye);
            yaw = Math.atan2(d.x(), d.z());
            pitch = clamp(Math.atan2(d.y(), Math.hypot(d.x(), d.z())), -0.9, 0.7);
        }
    }

    /** 切换剖切鸟瞰；进入时以人员当前位置为中心。 */
    public void setOrbit(boolean v) {
        orbit = v;
        if (v) {
            oTarget = new P3(pos.x(), 0.8, pos.z());
        }
    }

    public boolean isOrbit() {
        return orbit;
    }

    /** 剖切鸟瞰的视角：以 (x, z) 为中心，水平角 yawRad、俯角 pitchRad、距离 dist（米）。 */
    public void orbitView(double x, double z, double yawRad, double pitchRad, double dist) {
        orbit = true;
        oTarget = new P3(x, 0.8, z);
        oYaw = yawRad;
        oPitch = pitchRad;
        oDist = dist;
    }

    public void setOnExit(Runnable r) {
        onExit = r;
    }

    public void focusInput() {
        canvas.requestFocus();
    }

    public void setFirstPerson(boolean v) {
        firstPerson = v;
    }

    public void setRegions(JsonNode regions) {
        if (regions == null) {
            return;
        }
        for (JsonNode r : regions) {
            online.put(r.path("region").asInt(), r.path("online").asBoolean());
            r.path("points").forEach(p -> points.put(p.path("id").asText(), p));
            r.path("relays").forEach(k -> relays.put(k.path("id").asText(), k));
        }
    }

    public void setHits(List<FaultDetector.Hit> h) {
        hits = h;
    }

    public void resetData() {
        points.clear();
        relays.clear();
        online.clear();
    }

    private boolean power(String id) {
        JsonNode k = relays.get(id);
        return k == null || k.path("power").asBoolean(true);
    }

    private boolean fanRunning() {
        JsonNode f = points.get("JF1");
        return f == null || f.path("value").asDouble(1) >= 0.5;
    }

    // ------------------------------------------------------------------ 行走

    private void step(double dt) {
        double speed = keys.contains(KeyCode.SHIFT) ? 6.0 : 2.2;
        double f = (keys.contains(KeyCode.W) || keys.contains(KeyCode.UP) ? 1 : 0) - (keys.contains(KeyCode.S) || keys.contains(KeyCode.DOWN) ? 1 : 0);
        double s = (keys.contains(KeyCode.D) ? 1 : 0) - (keys.contains(KeyCode.A) ? 1 : 0);
        if (keys.contains(KeyCode.LEFT)) {
            yaw -= dt * 1.6;
        }
        if (keys.contains(KeyCode.RIGHT)) {
            yaw += dt * 1.6;
        }
        moving = !orbit && (f != 0 || s != 0);
        if (moving) {
            P3 d = new P3(Math.sin(yaw), 0, Math.cos(yaw));
            P3 r = new P3(Math.cos(yaw), 0, -Math.sin(yaw));
            P3 next = pos.plus(d.times(f * speed * dt)).plus(r.times(s * speed * dt));
            if (inside(next, 0.45)) {
                pos = next;
            } else if (inside(new P3(next.x(), 0, pos.z()), 0.45)) {
                pos = new P3(next.x(), 0, pos.z());
            } else if (inside(new P3(pos.x(), 0, next.z()), 0.45)) {
                pos = new P3(pos.x(), 0, next.z());
            }
            walkPhase += dt * speed * 2.2;
        }
        JsonNode freq = points.get("CJ1");
        JsonNode dir = points.get("CJ2");
        double mps = (freq == null ? 0 : freq.path("value").asDouble(0)) * 0.2 / 60.0;
        boolean upDir = dir == null || dir.path("value").asDouble(1) >= 0.5;
        shearer = clamp(shearer + (upDir ? 1 : -1) * mps * dt / MineLayout3D.FACE_LENGTH, 0.06, 0.94);
    }

    /** 平面位置是否在某条水平巷道断面内（距中心线不超过半宽减 margin）。 */
    private boolean inside(P3 p, double margin) {
        for (Roadway r : lay.roadways().values()) {
            if (r.id().startsWith("shaft")) {
                continue;
            }
            for (int i = 1; i < r.line().size(); i++) {
                double[] q = toSegment(r.line().get(i - 1), r.line().get(i), p);
                if (q[1] >= -r.width() / 2 && q[1] <= q[2] + r.width() / 2 && Math.abs(q[0]) <= r.width() / 2 - margin) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 点相对线段的 {横向偏移, 沿线距离, 线段长}（平面）。 */
    private static double[] toSegment(P3 a, P3 b, P3 p) {
        double dx = b.x() - a.x();
        double dz = b.z() - a.z();
        double len = Math.hypot(dx, dz);
        double ux = dx / len;
        double uz = dz / len;
        double px = p.x() - a.x();
        double pz = p.z() - a.z();
        double along = px * ux + pz * uz;
        double lat = px * uz - pz * ux;            // 右侧为正（与 cross(up, dir) 一致）
        return new double[]{lat, along, len};
    }

    /** 当前所在巷道与沿线距离。 */
    private Object[] where() {
        Roadway best = null;
        double bestD = 1e9;
        double alongBest = 0;
        for (Roadway r : lay.roadways().values()) {
            if (r.id().startsWith("shaft")) {
                continue;
            }
            double acc = 0;
            for (int i = 1; i < r.line().size(); i++) {
                double[] q = toSegment(r.line().get(i - 1), r.line().get(i), pos);
                double al = clamp(q[1], 0, q[2]);
                double d = Math.abs(q[0]) + Math.max(0, Math.abs(q[1] - al));
                if (d < bestD) {
                    bestD = d;
                    best = r;
                    alongBest = acc + al;
                }
                acc += q[2];
            }
        }
        return new Object[]{best, alongBest};
    }

    // ------------------------------------------------------------------ 场景构建（一次）

    /** 场景面片：世界坐标、纹理坐标（米）、纹理、颜色、是否自发光、最远绘制距离。 */
    private static final class Poly {
        final double[] xyz;
        final double[] uv;
        final int tex;
        final int tint;
        final boolean glow;
        final double range;
        boolean keep;
        final double cx;
        final double cy;
        final double cz;
        final double nx;
        final double ny;
        final double nz;

        Poly(double[] xyz, double[] uv, int tex, int tint, boolean glow, double range) {
            this.xyz = xyz;
            this.uv = uv;
            this.tex = tex;
            this.tint = tint;
            this.glow = glow;
            this.range = range;
            int n = xyz.length / 3;
            double sx = 0;
            double sy = 0;
            double sz = 0;
            for (int i = 0; i < n; i++) {
                sx += xyz[i * 3];
                sy += xyz[i * 3 + 1];
                sz += xyz[i * 3 + 2];
            }
            cx = sx / n;
            cy = sy / n;
            cz = sz / n;
            double ax = xyz[3] - xyz[0];
            double ay = xyz[4] - xyz[1];
            double az = xyz[5] - xyz[2];
            double bx = xyz[(n - 1) * 3] - xyz[0];
            double by = xyz[(n - 1) * 3 + 1] - xyz[1];
            double bz = xyz[(n - 1) * 3 + 2] - xyz[2];
            double x = ay * bz - az * by;
            double y = az * bx - ax * bz;
            double z = ax * by - ay * bx;
            double l = Math.sqrt(x * x + y * y + z * z);
            if (l < 1e-12) {
                l = 1;
            }
            nx = x / l;
            ny = y / l;
            nz = z / l;
        }
    }

    private static final int NONE = -1;
    private static final int T_ROCK = 0;
    private static final int T_COAL = 1;
    private static final int T_SHOT = 2;
    private static final int T_FLOOR = 3;
    private static final int T_METAL = 4;
    private static final int T_MESH = 5;
    private static final double CELL = 10;

    /** 静态面片按 10 m 平面网格分桶，绘制时只取视距内的格子。 */
    private final Map<Long, List<Poly>> cells = new HashMap<>();
    private final SoftRaster.Texture[] tex = new SoftRaster.Texture[6];

    private static long key(double x, double z) {
        return ((long) Math.floor(x / CELL) << 32) ^ ((long) Math.floor(z / CELL) & 0xffffffffL);
    }

    private void addStatic(Poly p) {
        cells.computeIfAbsent(key(p.cx, p.cz), k -> new ArrayList<>()).add(p);
    }

    private void loadTextures() {
        String base = "/cn/edu/cumt/kjeval/ui/tex/";
        tex[T_ROCK] = SoftRaster.Texture.load(base + "rock.jpg", 512, 2.4);
        tex[T_COAL] = SoftRaster.Texture.load(base + "coal.jpg", 512, 2.0);
        tex[T_SHOT] = SoftRaster.Texture.load(base + "shotcrete.jpg", 512, 2.6);
        tex[T_FLOOR] = SoftRaster.Texture.load(base + "floor.jpg", 512, 2.2);
        tex[T_METAL] = SoftRaster.Texture.load(base + "metal.jpg", 512, 1.2);
        // 金属网：Φ6 钢筋、网格 100 mm（程序生成，透明处不画）
        int s = 256;
        int[] px = new int[s * s];
        for (int y = 0; y < s; y++) {
            for (int x = 0; x < s; x++) {
                boolean wire = (x % 26) < 2 || (y % 26) < 2;
                px[y * s + x] = wire ? 0xFF5B544C : 0;
            }
        }
        tex[T_MESH] = new SoftRaster.Texture(px, s, 1.0);
    }

    private void build() {
        loadTextures();
        for (Roadway r : lay.roadways().values()) {
            if (r.id().startsWith("shaft")) {
                continue;
            }
            walls(r);
            services(r);
        }
        conveyor();
        Roadway hd = lay.roadways().get("heading");
        P3[] hf = frame(hd.line().get(0), hd.line().get(1));
        P3 o = hd.line().get(0).minus(hf[0].times(0.05));
        double w = hd.width();
        double hh = hd.height();
        quad(o.plus(hf[1].times(-w / 2)), o.plus(hf[1].times(w / 2)), o.plus(hf[1].times(w / 2)).plus(new P3(0, hh, 0)),
                o.plus(hf[1].times(-w / 2)).plus(new P3(0, hh, 0)), new double[]{0, 0, w, 0, w, hh, 0, hh}, T_COAL, 0xFFFFFF, false, VIEW_RANGE, true); // 掘进迎头煤壁
    }

    private static long hash(long a, long b, long c) {
        long h = a * 73856093L ^ b * 19349663L ^ c * 83492791L;
        h ^= h >>> 13;
        h *= 0x5bd1e995L;
        h ^= h >>> 15;
        return h & 0x7fffffff;
    }

    private static int gray(double k) {
        int g = (int) Math.round(clamp(k, 0, 1) * 255);
        return g << 16 | g << 8 | g;
    }

    private static int rgb(String web) {
        Color c = Color.web(web);
        return (int) Math.round(c.getRed() * 255) << 16 | (int) Math.round(c.getGreen() * 255) << 8 | (int) Math.round(c.getBlue() * 255);
    }

    /** 断面轮廓（局部横向 u、竖向 v、所属面：0 底板、1 右帮、2 顶板、3 左帮），按 0.6 m 左右细分。 */
    private static List<double[]> profile(Roadway r) {
        double w = r.width();
        double h = r.height();
        List<double[]> pts = new ArrayList<>();
        if (r.shape() == MineLayout3D.Shape.RECT) {
            double[][] corners = {{-w / 2, 0, 0}, {w / 2, 0, 1}, {w / 2, h, 2}, {-w / 2, h, 3}};
            for (int i = 0; i < 4; i++) {
                double[] a = corners[i];
                double[] b = corners[(i + 1) % 4];
                double len = Math.hypot(b[0] - a[0], b[1] - a[1]);
                int n = Math.max(1, (int) Math.round(len / 0.6));
                for (int k = 0; k < n; k++) {
                    double t = (double) k / n;
                    pts.add(new double[]{a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2]});
                }
            }
        } else {
            double wall = h - w / 2;
            int nf = (int) Math.round(w / 0.6);
            for (int k = 0; k < nf; k++) {
                pts.add(new double[]{-w / 2 + w * k / nf, 0, 0});
            }
            int nw = Math.max(1, (int) Math.round(wall / 0.6));
            for (int k = 0; k < nw; k++) {
                pts.add(new double[]{w / 2, wall * k / nw, 1});
            }
            for (int k = 0; k < 14; k++) {
                double a = Math.PI * k / 14;
                pts.add(new double[]{w / 2 * Math.cos(a), wall + w / 2 * Math.sin(a), 2});
            }
            for (int k = 0; k < nw; k++) {
                pts.add(new double[]{-w / 2, wall - wall * k / nw, 3});
            }
        }
        return pts;
    }

    private static P3[] frame(P3 a, P3 b) {
        P3 t = b.minus(a).unit();
        P3 s = new P3(t.z(), 0, -t.x()).unit();             // 右侧（朝前进方向）
        return new P3[]{t, s, new P3(0, 1, 0)};
    }

    private void walls(Roadway r) {
        List<double[]> prof = profile(r);
        double[] arc = new double[prof.size() + 1];
        for (int j = 1; j <= prof.size(); j++) {
            double[] a = prof.get(j - 1);
            double[] b = prof.get(j % prof.size());
            arc[j] = arc[j - 1] + Math.hypot(b[0] - a[0], b[1] - a[1]);
        }
        boolean arch = r.shape() == MineLayout3D.Shape.ARCH;
        boolean face = r.id().equals("face");
        int seg = 0;
        double alongBase = 0;
        for (int i = 1; i < r.line().size(); i++) {
            P3 a = r.line().get(i - 1);
            P3 b = r.line().get(i);
            P3[] f = frame(a, b);
            double len = b.minus(a).len();
            int n = (int) Math.ceil(len / 1.8);
            for (int k = 0; k < n; k++, seg++) {
                double t0 = len * k / n;
                double t1 = len * (k + 1) / n;
                P3 c0 = a.plus(f[0].times(t0));
                P3 c1 = a.plus(f[0].times(t1));
                for (int j = 0; j < prof.size(); j++) {
                    double[] p0 = prof.get(j);
                    double[] p1 = prof.get((j + 1) % prof.size());
                    int side = (int) p0[2];
                    int j1 = (j + 1) % prof.size();
                    if (side != 0 && junction(r, c0.plus(c1).times(0.5).plus(f[1].times((p0[0] + p1[0]) / 2)), (p0[1] + p1[1]) / 2)) {
                        continue;                                  // 交叉口：落在另一条巷道断面内的墙面不画
                    }
                    P3 q0 = vertex(r, c0, f, p0, seg, j);
                    P3 q1 = vertex(r, c0, f, p1, seg, j1);
                    P3 q2 = vertex(r, c1, f, p1, seg + 1, j1);
                    P3 q3 = vertex(r, c1, f, p0, seg + 1, j);
                    double u0 = alongBase + t0;
                    double u1 = alongBase + t1;
                    double v0 = arc[j];
                    double v1 = arc[j + 1];
                    double n1 = (hash(r.id().hashCode(), seg, j) % 1000) / 1000.0;
                    int texId;
                    int tint;
                    if (side == 0) {
                        texId = T_FLOOR;
                        tint = gray(0.9 + 0.1 * n1);
                    } else if (face && side == 1) {
                        texId = T_COAL;
                        tint = gray(0.85 + 0.15 * n1);
                    } else if (face && side == 3) {
                        texId = T_ROCK;
                        tint = gray(0.42 + 0.1 * n1);                     // 采空区一侧：掩护梁后垮落矸石，较暗
                    } else if (arch) {
                        texId = T_SHOT;
                        tint = gray(0.88 + 0.12 * n1);
                    } else {
                        texId = T_ROCK;
                        tint = gray(0.8 + 0.2 * n1);
                    }
                    quad(q0, q1, q2, q3, new double[]{u0, v0, u0, v1, u1, v1, u1, v0}, texId, tint, false, VIEW_RANGE, true);
                    if (!face && !arch && side != 0 && (side == 2 || (p0[1] + p1[1]) / 2 > 0.4)) {
                        // 金属网（贴近岩面）
                        P3 m0 = nominal(r, c0, f, p0, 0.03);
                        P3 m1 = nominal(r, c0, f, p1, 0.03);
                        P3 m2 = nominal(r, c1, f, p1, 0.03);
                        P3 m3 = nominal(r, c1, f, p0, 0.03);
                        quad(m0, m1, m2, m3, new double[]{u0, v0, u0, v1, u1, v1, u1, v0}, T_MESH, 0xFFFFFF, false, 24, true);
                    }
                }
                if (!face && !arch) {
                    support(r, f, c0, t1 - t0);
                }
            }
            for (double t = 10; t < len; t += 20) {
                lamp(a.plus(f[0].times(t)), f, r.height());
            }
            alongBase += len;
        }
    }

    /** 锚杆托盘（顶板与两帮 900 mm 网格）与顶板 W 钢带。 */
    private void support(Roadway r, P3[] f, P3 c0, double len) {
        double w = r.width();
        double h = r.height();
        int steel = rgb("#5E574E");
        for (double t = 0.45; t < len; t += 0.9) {
            P3 c = c0.plus(f[0].times(t));
            P3 roof = c.plus(f[2].times(h - 0.045));
            // W 钢带：沿横向贯通顶板，宽 0.25 m
            P3 l = roof.plus(f[1].times(-w / 2 + 0.15));
            P3 rr = roof.plus(f[1].times(w / 2 - 0.15));
            P3 dt = f[0].times(0.125);
            quad(l.minus(dt), rr.minus(dt), rr.plus(dt), l.plus(dt), null, NONE, rgb("#55514B"), false, 45, true);
            for (double u = -w / 2 + 0.45; u < w / 2 - 0.3; u += 0.9) {
                plate(roof.plus(f[1].times(u)).minus(new P3(0, 0.01, 0)), f[0], f[1], steel);
            }
            for (double v = 0.7; v < h - 0.3; v += 0.9) {
                plate(c.plus(f[1].times(w / 2 - 0.05)).plus(f[2].times(v)), f[0], f[2], steel);
                plate(c.plus(f[1].times(-w / 2 + 0.05)).plus(f[2].times(v)), f[0], f[2], steel);
            }
        }
    }

    private void plate(P3 c, P3 a, P3 b, int tint) {
        double s = 0.075;
        quad(c.plus(a.times(s)).plus(b.times(s)), c.minus(a.times(s)).plus(b.times(s)), c.minus(a.times(s)).minus(b.times(s)),
                c.plus(a.times(s)).minus(b.times(s)), null, NONE, tint, false, 28, true);
    }

    /** 矿用隔爆型巷道灯：灯体与发光面；同时记入光源表。 */
    private void lamp(P3 at, P3[] f, double h) {
        P3 c = at.plus(f[2].times(h - 0.22));
        lamps.add(c);
        boxS(c.minus(new P3(0, 0.08, 0)), f[0], f[1], 0.5, 0.18, 0.14, 0, NONE, rgb("#3A3D40"), false, 60);
        P3 hw = f[0].times(0.2);
        P3 hs = f[1].times(0.07);
        P3 low = c.minus(new P3(0, 0.085, 0));
        quad(low.plus(hw).plus(hs), low.minus(hw).plus(hs), low.minus(hw).minus(hs), low.plus(hw).minus(hs), null, NONE, rgb("#FFF6D8"), true, VIEW_RANGE, true);
    }

    /** 点（平面位置 c，离底板高 v）是否落在 r 以外某条巷道的断面内部。 */
    private boolean junction(Roadway r, P3 c, double v) {
        for (Roadway o : lay.roadways().values()) {
            if (o == r || o.id().startsWith("shaft") || v > o.height() - 0.05) {
                continue;
            }
            for (int i = 1; i < o.line().size(); i++) {
                double[] q = toSegment(o.line().get(i - 1), o.line().get(i), c);
                if (q[1] > 0.02 && q[1] < q[2] - 0.02 && Math.abs(q[0]) < o.width() / 2 - 0.02) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 断面轮廓点的三维位置。两帮与顶板向外随机凸出 0～0.1 m（煤壁 0～0.14 m，锚喷拱 0～0.03 m），模拟爆破或截割后的不平整面；
     * 偏移只取决于巷道、环号与轮廓点号，相邻面片共用同一顶点，不会出现裂缝。底板不偏移。
     */
    private static P3 vertex(Roadway r, P3 c, P3[] f, double[] p, int ring, int j) {
        double u = p[0];
        double v = p[1];
        if (v > 0.01) {
            double amp = r.shape() == MineLayout3D.Shape.ARCH ? 0.03 : r.id().equals("face") ? 0.14 : 0.1;
            double k = (hash(r.id().hashCode() * 31L, ring, j) % 1000) / 1000.0 * amp;
            double du = u;
            double dv = v - r.height() / 2;
            double len = Math.hypot(du, dv);
            u += du / len * k;
            v += dv / len * k;
        }
        return c.plus(f[1].times(u)).plus(f[2].times(v));
    }

    /** 名义轮廓向内收 inset 米（金属网等贴面构件）。 */
    private static P3 nominal(Roadway r, P3 c, P3[] f, double[] p, double inset) {
        double u = p[0];
        double v = p[1];
        double du = u;
        double dv = v - r.height() / 2;
        double len = Math.hypot(du, dv);
        u -= du / len * inset;
        v -= dv / len * inset;
        return c.plus(f[1].times(u)).plus(f[2].times(v));
    }

    /** 管线与电缆，布置与横截面一致：右帮自下而上为消防供水管、压风管（运输巷）、动力电缆；左帮为安全监控通信电缆。 */
    private void services(Roadway r) {
        if (r.id().equals("face")) {
            return;
        }
        double w = r.width();
        double wallTop = r.shape() == MineLayout3D.Shape.ARCH ? r.height() - w / 2 + 0.3 : r.height() - 0.3;
        pipe(r, w / 2 - 0.17, Math.min(1.9, wallTop - 0.4), 0.054, rgb("#3F7FAF"));
        if (r.id().equals("gate") || r.id().equals("main")) {
            pipe(r, w / 2 - 0.17, 2.2, 0.054, rgb("#7E8996"));
        }
        if (r.id().equals("gate") || r.id().equals("heading") || r.id().equals("main")) {
            cable(r, w / 2 - 0.1, 2.62, 0.035, rgb("#202020"));
            cable(r, w / 2 - 0.1, 2.78, 0.03, rgb("#202020"));
        }
        cable(r, -w / 2 + 0.1, r.id().equals("heading") ? r.height() - 1.4 : Math.min(2.5, wallTop - 0.2), 0.014, rgb("#1F6FA0"));
        if (r.id().equals("heading")) {
            duct(r, -w / 2 + 0.6, r.height() - 0.6, 0.4);
        }
    }

    /** 管道：六棱柱分节（每节 3 m），每节一个托架。 */
    private void pipe(Roadway r, double u, double v, double rad, int tint) {
        for (int i = 1; i < r.line().size(); i++) {
            P3 a = r.line().get(i - 1);
            P3 b = r.line().get(i);
            P3[] f = frame(a, b);
            double len = b.minus(a).len();
            for (double t = 0; t < len; t += 3) {
                P3 p0 = a.plus(f[0].times(t)).plus(f[1].times(u)).plus(f[2].times(v));
                P3 p1 = a.plus(f[0].times(Math.min(len, t + 3))).plus(f[1].times(u)).plus(f[2].times(v));
                cylS(p0, p1, rad, rad, 6, T_METAL, tint, false, 60);
                double sign = Math.signum(u);
                P3 br = p0.plus(f[0].times(1.5)).minus(new P3(0, rad + 0.03, 0));
                boxS(br.plus(f[1].times(sign * 0.08)), f[0], f[1], 0.05, 0.22, 0.03, 0, NONE, rgb("#4A4A4A"), false, 30);
            }
        }
    }

    /** 电缆：吊挂在电缆钩上，钩间距 3 m（规程第 500 条），两钩之间自然下垂。 */
    private void cable(Roadway r, double u, double v, double rad, int tint) {
        for (int i = 1; i < r.line().size(); i++) {
            P3 a = r.line().get(i - 1);
            P3 b = r.line().get(i);
            P3[] f = frame(a, b);
            double len = b.minus(a).len();
            for (double t = 0; t < len; t += 3) {
                double span = Math.min(3, len - t);
                P3 prev = null;
                for (int k = 0; k <= 3; k++) {
                    double x = span * k / 3;
                    double sag = 0.07 * 4 * (x / span) * (1 - x / span);
                    P3 p = a.plus(f[0].times(t + x)).plus(f[1].times(u)).plus(f[2].times(v - sag));
                    if (prev != null) {
                        cylS(prev, p, rad, rad, 4, NONE, tint, false, 50);
                    }
                    prev = p;
                }
                P3 hook = a.plus(f[0].times(t)).plus(f[1].times(u + Math.signum(u) * 0.05)).plus(f[2].times(v + 0.02));
                boxS(hook, f[0], f[1], 0.02, 0.12, 0.06, -0.02, NONE, rgb("#5A5A5A"), false, 25);
            }
        }
    }

    /** 风筒 Φ800：十边形分节，节间颜色略有深浅，表示吊挂处的环箍。 */
    private void duct(Roadway r, double u, double v, double rad) {
        for (int i = 1; i < r.line().size(); i++) {
            P3 a = r.line().get(i - 1);
            P3 b = r.line().get(i);
            P3[] f = frame(a, b);
            double len = b.minus(a).len();
            for (double t = 2.5; t < len; t += 2) {
                P3 p0 = a.plus(f[0].times(t)).plus(f[1].times(u)).plus(f[2].times(v));
                P3 p1 = a.plus(f[0].times(Math.min(len, t + 1.85))).plus(f[1].times(u)).plus(f[2].times(v - 0.03));
                P3 p2 = a.plus(f[0].times(Math.min(len, t + 2))).plus(f[1].times(u)).plus(f[2].times(v));
                cylS(p0, p1, rad, rad, 10, NONE, rgb("#D8A93C"), false, VIEW_RANGE);
                cylS(p1, p2, rad + 0.015, rad + 0.015, 10, NONE, rgb("#8C6C22"), false, 40);
            }
        }
    }

    /** 运输巷带式输送机（B=1000 mm）：H 架、槽形托辊组（35°）、上下输送带。机架距左帮 0.55 m，与 A—A 断面一致。 */
    private void conveyor() {
        Roadway g = lay.roadways().get("gate");
        P3[] f = frame(g.line().get(0), g.line().get(1));
        double uc = -g.width() / 2 + 0.55 + 0.65;
        int frameC = rgb("#3B3F44");
        int roller = rgb("#9AA0A6");
        int belt = rgb("#1B1B1B");
        double side = Math.toRadians(35);
        for (double t = 0.75; t < g.length() - 1; t += 1.5) {
            P3 c = g.at(t).plus(f[1].times(uc));
            for (int sgn = -1; sgn <= 1; sgn += 2) {
                boxS(c.plus(f[1].times(sgn * 0.6)), f[0], f[1], 0.06, 0.06, 0.95, 0, T_METAL, frameC, false, 50);   // 支腿
            }
            boxS(c, f[0], f[1], 0.06, 1.26, 0.06, 0.88, T_METAL, frameC, false, 50);                               // 横梁
            // 槽形托辊：中辊水平，两侧辊上倾 35°
            P3 base = c.plus(new P3(0, 0.98, 0));
            cylS(base.plus(f[1].times(-0.19)), base.plus(f[1].times(0.19)), 0.054, 0.054, 6, NONE, roller, false, 35);
            for (int sgn = -1; sgn <= 1; sgn += 2) {
                P3 s0 = base.plus(f[1].times(sgn * 0.2));
                P3 s1 = s0.plus(f[1].times(sgn * 0.38 * Math.cos(side))).plus(new P3(0, 0.38 * Math.sin(side), 0));
                cylS(s0, s1, 0.054, 0.054, 6, NONE, roller, false, 35);
            }
            cylS(c.plus(f[1].times(-0.55)).plus(new P3(0, 0.3, 0)), c.plus(f[1].times(0.55)).plus(new P3(0, 0.3, 0)), 0.054, 0.054, 6, NONE, roller,
                    false, 30);                                                                                                   // 下托辊
        }
        for (double t = 0; t < g.length() - 1.5; t += 3) {
            double l = Math.min(3, g.length() - 1 - t);
            P3 c0 = g.at(t).plus(f[1].times(uc));
            P3 c1 = c0.plus(f[0].times(l));
            for (int sgn = -1; sgn <= 1; sgn += 2) {
                P3 s = f[1].times(sgn * 0.6).plus(new P3(0, 0.92, 0));
                cylS(c0.plus(s), c1.plus(s), 0.04, 0.04, 4, T_METAL, frameC, false, 60);                              // 纵梁
            }
            // 上输送带：中间平段与两侧槽形段
            double y = 1.04;
            P3 m = new P3(0, y, 0);
            P3 e = f[1].times(0.21);
            P3 wing = f[1].times(0.3 * Math.cos(side)).plus(new P3(0, 0.3 * Math.sin(side), 0));
            quad(c0.plus(m).minus(e), c0.plus(m).plus(e), c1.plus(m).plus(e), c1.plus(m).minus(e), null, NONE, belt, false, VIEW_RANGE, true);
            quad(c0.plus(m).plus(e), c0.plus(m).plus(e).plus(wing), c1.plus(m).plus(e).plus(wing), c1.plus(m).plus(e), null, NONE, belt, false,
                    VIEW_RANGE, true);
            P3 wingL = f[1].times(-0.3 * Math.cos(side)).plus(new P3(0, 0.3 * Math.sin(side), 0));
            quad(c0.plus(m).minus(e), c0.plus(m).minus(e).plus(wingL), c1.plus(m).minus(e).plus(wingL), c1.plus(m).minus(e), null, NONE, belt,
                    false, VIEW_RANGE, true);
            P3 low = new P3(0, 0.36, 0);
            P3 half = f[1].times(0.5);
            quad(c0.plus(low).minus(half), c0.plus(low).plus(half), c1.plus(low).plus(half), c1.plus(low).minus(half), null, NONE, belt, false, 60,
                    true);
        }
    }

    // ---------------------------------------------------------------- 几何工具

    private void quad(P3 a, P3 b, P3 c, P3 d, double[] uv, int texId, int tint, boolean glow, double range, boolean stat) {
        Poly p = new Poly(new double[]{a.x(), a.y(), a.z(), b.x(), b.y(), b.z(), c.x(), c.y(), c.z(), d.x(), d.y(), d.z()}, uv, texId, tint, glow,
                range);
        p.keep = keepMode;
        if (stat) {
            addStatic(p);
        } else {
            frameOut.add(p);
        }
    }

    private List<Poly> frameOut = new ArrayList<>();
    /** 为真时生成的面片在剖切鸟瞰中不被剖切（传感器、人员）。 */
    private boolean keepMode;

    private void boxS(P3 base, P3 t, P3 s, double len, double wid, double hei, double y0, int texId, int tint, boolean glow, double range) {
        box(base, t, s, len, wid, hei, y0, texId, tint, glow, range, true);
    }

    private void boxD(P3 base, P3 t, P3 s, double len, double wid, double hei, double y0, int texId, int tint, boolean glow) {
        box(base, t, s, len, wid, hei, y0, texId, tint, glow, VIEW_RANGE, false);
    }

    /** 定向长方体：底面中心 base（再抬高 y0），沿 t 长 len、沿 s 宽 wid、高 hei；不画底面。 */
    private void box(P3 base, P3 t, P3 s, double len, double wid, double hei, double y0, int texId, int tint, boolean glow, double range,
                     boolean stat) {
        P3 b = base.plus(new P3(0, y0, 0));
        P3 tl = t.times(len / 2);
        P3 sw = s.times(wid / 2);
        P3 hh = new P3(0, hei, 0);
        P3 p000 = b.minus(tl).minus(sw);
        P3 p100 = b.plus(tl).minus(sw);
        P3 p110 = b.plus(tl).plus(sw);
        P3 p010 = b.minus(tl).plus(sw);
        quad(p000.plus(hh), p100.plus(hh), p110.plus(hh), p010.plus(hh), new double[]{0, 0, len, 0, len, wid, 0, wid}, texId, tint, glow, range, stat);
        quad(p000, p100, p100.plus(hh), p000.plus(hh), new double[]{0, 0, len, 0, len, hei, 0, hei}, texId, tint, glow, range, stat);
        quad(p010, p110, p110.plus(hh), p010.plus(hh), new double[]{0, 0, len, 0, len, hei, 0, hei}, texId, tint, glow, range, stat);
        quad(p000, p010, p010.plus(hh), p000.plus(hh), new double[]{0, 0, wid, 0, wid, hei, 0, hei}, texId, tint, glow, range, stat);
        quad(p100, p110, p110.plus(hh), p100.plus(hh), new double[]{0, 0, wid, 0, wid, hei, 0, hei}, texId, tint, glow, range, stat);
    }

    private void cylS(P3 a, P3 b, double r0, double r1, int sides, int texId, int tint, boolean glow, double range) {
        cyl(a, b, r0, r1, sides, texId, tint, glow, range, true, false);
    }

    private void cylD(P3 a, P3 b, double r0, double r1, int sides, int texId, int tint, boolean glow, boolean caps) {
        cyl(a, b, r0, r1, sides, texId, tint, glow, VIEW_RANGE, false, caps);
    }

    /** 圆柱或圆台：轴线 a→b，两端半径 r0、r1，sides 条侧棱。 */
    private void cyl(P3 a, P3 b, double r0, double r1, int sides, int texId, int tint, boolean glow, double range, boolean stat, boolean caps) {
        P3 ax = b.minus(a);
        double len = ax.len();
        if (len < 1e-6) {
            return;
        }
        P3 d = ax.times(1 / len);
        P3 ref = Math.abs(d.y()) < 0.9 ? new P3(0, 1, 0) : new P3(1, 0, 0);
        P3 e1 = cross(d, ref).unit();
        P3 e2 = cross(d, e1).unit();
        double circ = 2 * Math.PI * Math.max(r0, r1);
        for (int k = 0; k < sides; k++) {
            double t0 = 2 * Math.PI * k / sides;
            double t1 = 2 * Math.PI * (k + 1) / sides;
            P3 o0 = e1.times(Math.cos(t0)).plus(e2.times(Math.sin(t0)));
            P3 o1 = e1.times(Math.cos(t1)).plus(e2.times(Math.sin(t1)));
            double u0 = circ * k / sides;
            double u1 = circ * (k + 1) / sides;
            quad(a.plus(o0.times(r0)), a.plus(o1.times(r0)), b.plus(o1.times(r1)), b.plus(o0.times(r1)), new double[]{u0, 0, u1, 0, u1, len, u0, len},
                    texId, tint, glow, range, stat);
        }
        if (caps) {
            for (P3[] end : new P3[][]{{a, new P3(r0, 0, 0)}, {b, new P3(r1, 0, 0)}}) {
                double r = end[1].x();
                double[] xyz = new double[sides * 3];
                for (int k = 0; k < sides; k++) {
                    double t = 2 * Math.PI * k / sides;
                    P3 p = end[0].plus(e1.times(Math.cos(t) * r)).plus(e2.times(Math.sin(t) * r));
                    xyz[k * 3] = p.x();
                    xyz[k * 3 + 1] = p.y();
                    xyz[k * 3 + 2] = p.z();
                }
                Poly p = new Poly(xyz, null, NONE, tint, glow, range);
                p.keep = keepMode;
                if (stat) {
                    addStatic(p);
                } else {
                    frameOut.add(p);
                }
            }
        }
    }

    /** 低多边形球（经纬划分），用于人员头部、手。 */
    private void sphereD(P3 c, double r, double yScale, int tint, boolean upperOnly) {
        int rings = 6;
        int segs = 10;
        for (int i = upperOnly ? rings / 2 : 0; i < rings; i++) {
            double a0 = -Math.PI / 2 + Math.PI * i / rings;
            double a1 = -Math.PI / 2 + Math.PI * (i + 1) / rings;
            for (int k = 0; k < segs; k++) {
                double b0 = 2 * Math.PI * k / segs;
                double b1 = 2 * Math.PI * (k + 1) / segs;
                quad(sp(c, r, yScale, a0, b0), sp(c, r, yScale, a0, b1), sp(c, r, yScale, a1, b1), sp(c, r, yScale, a1, b0), null, NONE, tint, false,
                        VIEW_RANGE, false);
            }
        }
    }

    private static P3 sp(P3 c, double r, double ys, double lat, double lon) {
        return c.plus(new P3(r * Math.cos(lat) * Math.cos(lon), r * ys * Math.sin(lat), r * Math.cos(lat) * Math.sin(lon)));
    }

    // ------------------------------------------------------------------ 动态物体（每帧）

    private List<Poly> dynamic() {
        frameOut = new ArrayList<>();
        boolean k1 = power("K1");
        boolean k2 = power("K2");
        int off = rgb("#4A4A4A");
        // 综采工作面：液压支架（底座、双立柱、顶梁、掩护梁）、刮板输送机、采煤机（机身、摇臂、滚筒）
        Roadway face = lay.roadways().get("face");
        P3[] ff = frame(face.line().get(0), face.line().get(1));
        double fh = face.height();
        double sh = shearer * MineLayout3D.FACE_LENGTH;
        for (double t = 0.9; t < face.length(); t += 1.75) {
            P3 c = face.at(t);
            if (pos.minus(c).len() > 55) {
                continue;
            }
            boolean mv = Math.abs(t - (sh - 8)) < 5;                                   // 跟机移架区（推算）
            int paint = mv ? rgb("#C9A23A") : rgb("#5E7183");
            boxD(c.plus(ff[1].times(-1.55)), ff[0], ff[1], 1.45, 2.5, 0.32, 0, T_METAL, darker(paint, 0.75), false);    // 底座
            boxD(c.plus(ff[1].times(-0.8)), ff[0], ff[1], 1.45, 4.3, 0.24, fh - 0.3, T_METAL, paint, false);          // 顶梁
            for (double u : new double[]{-1.85, -0.95}) {
                for (double dz : new double[]{-0.4, 0.4}) {
                    P3 base = c.plus(ff[1].times(u)).plus(ff[0].times(dz));
                    cylD(base.plus(new P3(0, 0.3, 0)), base.plus(new P3(0, 1.4, 0)), 0.13, 0.13, 8, T_METAL, darker(paint, 0.9), false, false);
                    cylD(base.plus(new P3(0, 1.4, 0)), base.plus(new P3(0, fh - 0.3, 0)), 0.09, 0.09, 8, T_METAL, rgb("#C8CFD6"), false, false); // 活柱
                }
            }
            P3 s0 = c.plus(ff[1].times(-2.75)).plus(new P3(0, 0.35, 0));
            P3 s1 = c.plus(ff[1].times(-2.2)).plus(new P3(0, fh - 0.3, 0));
            P3 half = ff[0].times(0.72);
            quad(s0.minus(half), s0.plus(half), s1.plus(half), s1.minus(half), new double[]{0, 0, 1.45, 0, 1.45, 2.8, 0, 2.8}, T_METAL, darker(paint, 0.85),
                    false, VIEW_RANGE, false);                                                                       // 掩护梁
        }
        int conv = k1 ? rgb("#59636D") : off;
        for (double t = 0; t < face.length(); t += 1.5) {
            if (pos.minus(face.at(t)).len() < 70) {
                boxD(face.at(t + 0.75).plus(ff[1].times(1.1)), ff[0], ff[1], 1.48, 0.95, 0.4, 0, T_METAL, conv, false);   // 中部槽
                boxD(face.at(t + 0.75).plus(ff[1].times(0.55)), ff[0], ff[1], 1.48, 0.12, 0.62, 0, T_METAL, darker(conv, 0.8), false); // 挡煤板
            }
        }
        int shc = k1 ? rgb("#D19A1E") : off;
        if (pos.minus(face.at(sh)).len() < 80) {
            boxD(face.at(sh).plus(ff[1].times(1.25)), ff[0], ff[1], 8, 1.1, 0.95, 0.42, T_METAL, shc, false);
            for (int end = -1; end <= 1; end += 2) {
                double drumH = end > 0 ? fh - 0.95 : 0.95;                                    // 前滚筒割顶煤、后滚筒割底煤
                P3 arm0 = face.at(sh + end * 3.8).plus(ff[1].times(1.6)).plus(new P3(0, 1.0, 0));
                P3 arm1 = face.at(sh + end * 6.2).plus(ff[1].times(1.6)).plus(new P3(0, drumH, 0));
                cylD(arm0, arm1, 0.26, 0.22, 6, T_METAL, darker(shc, 0.85), false, false);
                P3 d0 = face.at(sh + end * 6.6).plus(ff[1].times(face.width() / 2 - 0.8)).plus(new P3(0, drumH, 0));
                P3 d1 = d0.plus(ff[1].times(0.78));
                cylD(d0, d1, 0.9, 0.9, 14, T_METAL, k1 ? rgb("#8E949A") : off, false, true);                      // 滚筒 Φ1800、截深 800
            }
        }
        // 掘进机：履带、机身、截割臂与截割头
        Roadway hd = lay.roadways().get("heading");
        P3[] hf = frame(hd.line().get(0), hd.line().get(1));
        if (pos.minus(hd.at(6)).len() < 80) {
            int rh = k2 ? rgb("#D19A1E") : off;
            boxD(hd.at(6.5), hf[0], hf[1], 7.5, 1.8, 1.3, 0.45, T_METAL, rh, false);
            for (int sgn = -1; sgn <= 1; sgn += 2) {
                boxD(hd.at(6.5).plus(hf[1].times(sgn * 1.0)), hf[0], hf[1], 7.8, 0.55, 0.5, 0, T_METAL, rgb("#2B2B2B"), false);
            }
            P3 b0 = hd.at(3.2).plus(new P3(0, 1.4, 0));
            P3 b1 = hd.at(1.3).plus(new P3(0, 1.9, 0));
            cylD(b0, b1, 0.38, 0.3, 8, T_METAL, darker(rh, 0.85), false, false);
            cylD(b1, hd.at(0.3).plus(new P3(0, 2.0, 0)), 0.5, 0.32, 12, T_METAL, k2 ? rgb("#9AA0A6") : off, false, true);
        }
        // 局部通风机、分站、断电器
        Roadway main = lay.roadways().get("main");
        P3[] mf = frame(main.line().get(0), main.line().get(1));
        P3 fan = lay.position("JF1");
        P3 fb = new P3(fan.x(), 0, fan.z());
        if (pos.minus(fb).len() < 70) {
            boxD(fb, mf[0], mf[1], 2.4, 0.7, 0.3, 0, T_METAL, rgb("#3A3A3A"), false);
            cylD(fb.minus(mf[0].times(1.4)).plus(new P3(0, 0.75, 0)), fb.plus(mf[0].times(1.4)).plus(new P3(0, 0.75, 0)), 0.36, 0.36, 12, T_METAL,
                    fanRunning() ? rgb("#3D7A4E") : off, false, true);
        }
        boolean blink = ((int) (phase * 3)) % 2 == 0;
        for (String id : List.of("ST18", "ST19", "ST20")) {
            P3 p = lay.position(id);
            P3 b = new P3(p.x(), 0, p.z());
            if (pos.minus(b).len() > 70) {
                continue;
            }
            Roadway rw = lay.roadways().get(lay.anchors().get(id).roadway());
            P3[] f = frame(rw.at(Math.max(0, lay.anchors().get(id).along() - 1)), rw.at(Math.min(rw.length(), lay.anchors().get(id).along() + 1)));
            boolean on = online.getOrDefault(lay.anchors().get(id).region(), true);
            boxD(b, f[0], f[1], 0.6, 0.4, 0.9, 0.2, T_METAL, rgb("#24407A"), false);
            boxD(b.minus(f[1].times(0.205)), f[0], f[1], 0.3, 0.01, 0.16, 0.82, NONE, on ? rgb("#9BE7C4") : (blink ? rgb("#F87171") : rgb("#4A1C1C")), true);
        }
        for (String id : List.of("K1", "K2", "K3", "K4")) {
            P3 p = lay.position(id);
            P3 b = new P3(p.x(), 0, p.z());
            if (pos.minus(b).len() > 70) {
                continue;
            }
            Roadway rw = lay.roadways().get(lay.anchors().get(id).roadway());
            P3[] f = frame(rw.at(Math.max(0, lay.anchors().get(id).along() - 1)), rw.at(Math.min(rw.length(), lay.anchors().get(id).along() + 1)));
            boxD(b, f[0], f[1], 0.5, 0.36, 0.7, 0.2, T_METAL, rgb("#46505A"), false);
            boxD(b.minus(f[1].times(0.185)), f[0], f[1], 0.12, 0.01, 0.12, 0.72, NONE, power(id) ? rgb("#34D399") : rgb("#F87171"), true);
        }
        // 传感器：吊挂在顶板下，带数码管与状态灯
        keepMode = true;
        for (String id : List.of("T0", "T1", "T2", "FS1", "WD1", "CO1", "T3", "T4", "T5", "FS2")) {
            P3 p = lay.position(id);
            if (p == null || (!orbit && pos.minus(p).len() > 60)) {
                continue;
            }
            Roadway rw = lay.roadways().get(lay.anchors().get(id).roadway());
            P3 top = new P3(p.x(), rw.height() - 0.02, p.z());
            P3 body = p.minus(new P3(0, 0.36, 0));
            boxD(top.minus(new P3(0, top.y() - p.y(), 0)), new P3(1, 0, 0), new P3(0, 0, 1), 0.01, 0.01, top.y() - p.y(), 0, NONE, rgb("#555555"), false);
            boxD(body, new P3(1, 0, 0), new P3(0, 0, 1), 0.14, 0.11, 0.34, 0, NONE, rgb("#E6E8EA"), false);
            boxD(body, new P3(1, 0, 0), new P3(0, 0, 1), 0.145, 0.115, 0.05, 0.22, NONE, sensorRgb(id), true);
        }
        if (!firstPerson || orbit) {
            worker();
        }
        keepMode = false;
        return frameOut;
    }

    private static int darker(int c, double k) {
        int r = (int) (((c >> 16) & 255) * k);
        int g = (int) (((c >> 8) & 255) * k);
        int b = (int) ((c & 255) * k);
        return r << 16 | g << 8 | b;
    }

    /** 巡检人员（第三人称）：反光条工作服、安全帽与矿灯、腰间自救器和矿灯电池，行走时摆腿摆臂。 */
    private void worker() {
        P3 t = new P3(Math.sin(yaw), 0, Math.cos(yaw));
        P3 s = new P3(Math.cos(yaw), 0, -Math.sin(yaw));
        int suit = rgb("#E5562E");
        int strip = rgb("#E8ECEF");
        int pants = rgb("#26354D");
        double swing = moving ? Math.sin(walkPhase) * 0.24 : 0;
        for (int side = -1; side <= 1; side += 2) {
            P3 hip = pos.plus(s.times(side * 0.1)).plus(new P3(0, 0.92, 0));
            P3 foot = pos.plus(s.times(side * 0.11)).plus(t.times(side * swing)).plus(new P3(0, 0.1, 0));
            cylD(hip, foot, 0.085, 0.07, 8, NONE, pants, false, false);
            boxD(foot.minus(new P3(0, 0.1, 0)).plus(t.times(0.05)), t, s, 0.28, 0.12, 0.12, 0, NONE, rgb("#151515"), false);  // 胶靴
            P3 sh = pos.plus(s.times(side * 0.25)).plus(new P3(0, 1.42, 0));
            P3 hand = pos.plus(s.times(side * 0.29)).plus(t.times(-side * swing * 0.8)).plus(new P3(0, 0.88, 0));
            cylD(sh, hand, 0.065, 0.055, 8, NONE, suit, false, false);
            sphereD(hand, 0.05, 1, rgb("#C29A7A"), false);
        }
        cylD(pos.plus(new P3(0, 0.88, 0)), pos.plus(new P3(0, 1.47, 0)), 0.19, 0.21, 10, NONE, suit, false, true);          // 躯干
        cylD(pos.plus(new P3(0, 0.98, 0)), pos.plus(new P3(0, 1.03, 0)), 0.197, 0.199, 10, NONE, strip, false, false);       // 腰部反光条
        cylD(pos.plus(new P3(0, 1.24, 0)), pos.plus(new P3(0, 1.29, 0)), 0.206, 0.207, 10, NONE, strip, false, false);       // 胸部反光条
        boxD(pos.minus(t.times(0.2)), t, s, 0.07, 0.16, 0.12, 0.86, NONE, rgb("#1E1E1E"), false);                            // 矿灯电池
        boxD(pos.plus(s.times(0.2)).minus(t.times(0.05)), t, s, 0.12, 0.08, 0.16, 0.8, NONE, rgb("#7A7F85"), false);         // 自救器
        cylD(pos.plus(new P3(0, 1.47, 0)), pos.plus(new P3(0, 1.55, 0)), 0.06, 0.06, 8, NONE, rgb("#B88E70"), false, false);
        sphereD(pos.plus(new P3(0, 1.64, 0)), 0.11, 1.15, rgb("#C29A7A"), false);                                           // 头部
        sphereD(pos.plus(new P3(0, 1.68, 0)), 0.135, 0.95, rgb("#F0C238"), true);                                           // 安全帽
        cylD(pos.plus(new P3(0, 1.675, 0)), pos.plus(new P3(0, 1.69, 0)), 0.165, 0.165, 12, NONE, rgb("#E0B22C"), false, true); // 帽檐
        cylD(pos.plus(t.times(0.12)).plus(new P3(0, 1.74, 0)), pos.plus(t.times(0.16)).plus(new P3(0, 1.74, 0)), 0.035, 0.035, 8, NONE,
                rgb("#FFF8DC"), true, true);                                                                                 // 矿灯
    }

    private int sensorRgb(String id) {
        JsonNode p = points.get(id);
        if (p == null) {
            return rgb("#94A3B8");
        }
        boolean blink = ((int) (phase * 3)) % 2 == 0;
        for (FaultDetector.Hit h : hits) {
            if (h.target().equals(id)) {
                if (h.fault().id().equals("F08")) {
                    return rgb("#4B5563");
                }
                return h.fault().level().equals("critical") ? (blink ? rgb("#F87171") : rgb("#7F1D1D")) : (blink ? rgb("#FBBF24") : rgb("#78350F"));
            }
        }
        return rgb("#34D399");
    }

    // ------------------------------------------------------------------ 相机与投影

    private void camera(double w, double h) {
        P3 dir = new P3(Math.sin(yaw) * Math.cos(pitch), Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch));
        if (orbit) {
            double cp = Math.cos(oPitch);
            eye = oTarget.plus(new P3(Math.sin(oYaw) * cp, Math.sin(oPitch), Math.cos(oYaw) * cp).times(oDist));
            dir = oTarget.minus(eye).unit();
        } else if (firstPerson) {
            eye = pos.plus(new P3(0, 1.62, 0));
        } else {
            P3 flat = new P3(Math.sin(yaw), 0, Math.cos(yaw));
            double d = follow;
            P3 cand = pos.minus(flat.times(d)).plus(new P3(0, 2.1, 0));
            while (d > 1.2 && !inside(new P3(cand.x(), 0, cand.z()), 0.25)) {     // 身后贴近巷帮时拉近相机
                d -= 0.3;
                cand = pos.minus(flat.times(d)).plus(new P3(0, 2.1, 0));
            }
            eye = cand;
        }
        fw = dir.unit();
        rt = cross(new P3(0, 1, 0), fw).unit();
        up = cross(fw, rt);
        focal = w * 0.62;
        cx = w / 2;
        cy = h * 0.5;
    }

    private static P3 cross(P3 a, P3 b) {
        return new P3(a.y() * b.z() - a.z() * b.y(), a.z() * b.x() - a.x() * b.z(), a.x() * b.y() - a.y() * b.x());
    }

    private static double dot(P3 a, P3 b) {
        return a.x() * b.x() + a.y() * b.y() + a.z() * b.z();
    }

    /** 相机空间坐标 {x 右, y 上, z 前}。 */
    private double[] cam(P3 p) {
        P3 d = p.minus(eye);
        return new double[]{dot(d, rt), dot(d, up), dot(d, fw)};
    }

    /** 投影：返回屏幕坐标与深度；在近平面后方返回 null。 */
    private double[] proj(P3 p) {
        double[] c = cam(p);
        if (c[2] < NEAR) {
            return null;
        }
        return new double[]{cx + c[0] * focal / c[2], cy - c[1] * focal / c[2], c[2]};
    }

    // ------------------------------------------------------------------ 光照与绘制

    private final SoftRaster raster = new SoftRaster(NEAR);
    private double[] nearLamps = new double[0];
    private P3 lampPos;

    /**
     * 顶点光照：矿灯为聚光（锥角约 ±35°，随距离平方衰减），巷道灯为点光源，另加来自观察者方向的弱补光与环境光；
     * 漫反射取法向与光线夹角余弦的绝对值（墙面两面可见）。
     */
    private double light(double x, double y, double z, double nx, double ny, double nz) {
        if (orbit) {
            // 鸟瞰：斜上方平行光＋环境光，巷道灯照亮附近
            double sun = Math.abs(nx * 0.35 + ny * 0.86 + nz * 0.37);
            double l = 0.42 + 0.7 * sun;
            for (int i = 0; i < nearLamps.length; i += 3) {
                double lx = nearLamps[i] - x;
                double ly = nearLamps[i + 1] - y;
                double lz = nearLamps[i + 2] - z;
                double dl = lx * lx + ly * ly + lz * lz;
                if (dl < 100) {
                    l += 0.35 / (1 + dl / 9);
                }
            }
            return Math.min(1.5, l);
        }
        double l = 0.07;
        double dx = x - lampPos.x();
        double dy = y - lampPos.y();
        double dz = z - lampPos.z();
        double d = Math.sqrt(dx * dx + dy * dy + dz * dz) + 1e-6;
        double cosA = (dx * fw.x() + dy * fw.y() + dz * fw.z()) / d;
        double spot = clamp((cosA - 0.78) / 0.18, 0, 1);
        double lam = Math.abs(nx * dx + ny * dy + nz * dz) / d;
        l += 1.7 * (0.18 + 0.82 * spot * spot) * (0.3 + 0.7 * lam) / (1 + (d / 7.5) * (d / 7.5));
        double ex = x - eye.x();
        double ey = y - eye.y();
        double ez = z - eye.z();
        double de = Math.sqrt(ex * ex + ey * ey + ez * ez) + 1e-6;
        l += 0.3 * (0.4 + 0.6 * Math.abs(nx * ex + ny * ey + nz * ez) / de) / (1 + (de / 6) * (de / 6));
        for (int i = 0; i < nearLamps.length; i += 3) {
            double lx = nearLamps[i] - x;
            double ly = nearLamps[i + 1] - y;
            double lz = nearLamps[i + 2] - z;
            double dl = lx * lx + ly * ly + lz * lz;
            if (dl > 225) {
                continue;
            }
            double ds = Math.sqrt(dl) + 1e-6;
            l += 0.95 * (0.25 + 0.75 * Math.abs(nx * lx + ny * ly + nz * lz) / ds) / (1 + dl / 11);
        }
        return Math.min(1.9, l);
    }

    private double fogAt(double x, double y, double z) {
        if (orbit) {
            double d = Math.hypot(x - oTarget.x(), z - oTarget.z());
            double f = clamp((d - oDist * 1.2) / (oDist * 1.5 + 60), 0, 1);
            return 0.9 * f;
        }
        double d = Math.sqrt((x - eye.x()) * (x - eye.x()) + (y - eye.y()) * (y - eye.y()) + (z - eye.z()) * (z - eye.z()));
        double f = clamp((d - 14) / 62, 0, 1);
        return 0.97 * f * f * (3 - 2 * f);
    }

    private void draw() {
        double w = canvas.getWidth();
        double h = canvas.getHeight();
        camera(w, h);
        int rw = (int) Math.round(w);
        int rh = (int) Math.round(h);
        raster.resize(rw, rh);
        raster.camera(eye.x(), eye.y(), eye.z(), new double[]{rt.x(), rt.y(), rt.z()}, new double[]{up.x(), up.y(), up.z()},
                new double[]{fw.x(), fw.y(), fw.z()}, focal, cx, cy);
        raster.clear(orbit ? 0x1C1F23 : FOG_RGB);
        lampPos = firstPerson ? eye.plus(new P3(0, 0.1, 0)) : pos.plus(new P3(0, 1.74, 0)).plus(new P3(Math.sin(yaw), 0, Math.cos(yaw)).times(0.18));
        List<Double> nl = new ArrayList<>();
        for (P3 l : lamps) {
            P3 c0 = orbit ? oTarget : pos;
            if (Math.abs(l.x() - c0.x()) < VIEW_RANGE * 2 && Math.abs(l.z() - c0.z()) < VIEW_RANGE * 2) {
                nl.add(l.x());
                nl.add(l.y());
                nl.add(l.z());
            }
        }
        nearLamps = nl.stream().mapToDouble(Double::doubleValue).toArray();
        List<Poly> all = new ArrayList<>();
        double reach = orbit ? oDist * 2.2 + 60 : VIEW_RANGE;
        P3 centre = orbit ? oTarget : pos;
        int r = (int) Math.ceil(reach / CELL);
        long cxCell = (long) Math.floor(centre.x() / CELL);
        long czCell = (long) Math.floor(centre.z() / CELL);
        for (long i = -r; i <= r; i++) {
            for (long j = -r; j <= r; j++) {
                List<Poly> c = cells.get(((cxCell + i) << 32) ^ ((czCell + j) & 0xffffffffL));
                if (c == null) {
                    continue;
                }
                for (Poly p : c) {
                    if (orbit) {
                        double dx = p.cx - centre.x();
                        double dz = p.cz - centre.z();
                        double lim = p.range >= VIEW_RANGE ? reach : p.range * 0.8;
                        if (dx * dx + dz * dz < lim * lim) {
                            all.add(p);
                        }
                        continue;
                    }
                    double dx = p.cx - eye.x();
                    double dz = p.cz - eye.z();
                    if (dx * dx + dz * dz < p.range * p.range) {
                        all.add(p);
                    }
                }
            }
        }
        all.addAll(dynamic());
        for (Poly p0 : all) {
            Poly p = orbit && !p0.keep ? cut(p0) : p0;
            if (p == null) {
                continue;
            }
            int n = p.xyz.length / 3;
            double[] li = new double[n];
            double[] fo = new double[n];
            for (int i = 0; i < n; i++) {
                double x = p.xyz[i * 3];
                double y = p.xyz[i * 3 + 1];
                double z = p.xyz[i * 3 + 2];
                li[i] = p.glow ? 1 : light(x, y, z, p.nx, p.ny, p.nz);
                fo[i] = p.glow ? fogAt(x, y, z) * 0.6 : fogAt(x, y, z);
            }
            raster.polygon(p.xyz, p.tex == NONE ? null : p.uv, li, fo, p.tex == NONE ? null : tex[p.tex], p.tint, p.tex == T_MESH);
        }
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.drawImage(raster.image(), 0, 0, w, h);
        if (orbit) {
            gas(g);
            orbitHud(g, w, h);
            return;
        }
        lampGlow(g);
        gas(g);
        hud(g, w, h);
    }

    /** 剖切：保留 y ≤ CUT_H 的部分（多边形与水平面求交，纹理坐标同步插值）；完全在上方的返回 null。 */
    private static Poly cut(Poly p) {
        int n = p.xyz.length / 3;
        boolean allBelow = true;
        boolean allAbove = true;
        for (int i = 0; i < n; i++) {
            double y = p.xyz[i * 3 + 1];
            allBelow &= y <= CUT_H;
            allAbove &= y > CUT_H;
        }
        if (allBelow) {
            return p;
        }
        if (allAbove) {
            return null;
        }
        List<double[]> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            double[] a = {p.xyz[i * 3], p.xyz[i * 3 + 1], p.xyz[i * 3 + 2], p.uv == null ? 0 : p.uv[i * 2], p.uv == null ? 0 : p.uv[i * 2 + 1]};
            double[] b = {p.xyz[j * 3], p.xyz[j * 3 + 1], p.xyz[j * 3 + 2], p.uv == null ? 0 : p.uv[j * 2], p.uv == null ? 0 : p.uv[j * 2 + 1]};
            boolean ain = a[1] <= CUT_H;
            boolean bin = b[1] <= CUT_H;
            if (ain) {
                out.add(a);
            }
            if (ain != bin) {
                double t = (CUT_H - a[1]) / (b[1] - a[1]);
                double[] m = new double[5];
                for (int k = 0; k < 5; k++) {
                    m[k] = a[k] + (b[k] - a[k]) * t;
                }
                out.add(m);
            }
        }
        if (out.size() < 3) {
            return null;
        }
        double[] xyz = new double[out.size() * 3];
        double[] uv = p.uv == null ? null : new double[out.size() * 2];
        for (int i = 0; i < out.size(); i++) {
            double[] q = out.get(i);
            xyz[i * 3] = q[0];
            xyz[i * 3 + 1] = q[1];
            xyz[i * 3 + 2] = q[2];
            if (uv != null) {
                uv[i * 2] = q[3];
                uv[i * 2 + 1] = q[4];
            }
        }
        return new Poly(xyz, uv, p.tex, p.tint, p.glow, p.range);
    }

    /** 鸟瞰时的标注：测点读数、分站与断电器状态、巷道名称；被遮挡的不画。 */
    private void orbitHud(GraphicsContext g, double w, double h) {
        for (Roadway r : lay.roadways().values()) {
            if (r.id().startsWith("shaft") || r.id().equals("link")) {
                continue;
            }
            double[] q = proj(r.at(r.length() / 2).plus(new P3(0, 0.05, 0)));
            if (q != null && q[0] > 0 && q[0] < w && q[1] > 0 && q[1] < h) {
                tag(g, q[0], q[1] + 14, r.name(), Color.web("#E2E8F0"), Color.web("#0B1220", 0.7));
            }
        }
        for (Anchor a : lay.anchors().values()) {
            P3 p = lay.position(a.id());
            if (p == null) {
                continue;
            }
            double[] q = proj(p);
            if (q == null || q[0] < 0 || q[0] > w || q[1] < 0 || q[1] > h || !visible(q)) {
                continue;
            }
            String label;
            Color c;
            if (a.id().startsWith("ST")) {
                boolean on = online.getOrDefault(a.region(), true);
                label = a.id() + (on ? " 在线" : " 中断");
                c = on ? OK : BAD;
            } else if (a.id().startsWith("K")) {
                label = a.id() + (power(a.id()) ? " 供电" : " 断电");
                c = power(a.id()) ? OK : BAD;
            } else {
                JsonNode pt = points.get(a.id());
                if (pt == null) {
                    continue;
                }
                label = a.id() + " " + valueText(pt);
                int col = sensorRgb(a.id());
                c = Color.rgb((col >> 16) & 255, (col >> 8) & 255, col & 255);
            }
            g.setStroke(c);
            g.setLineWidth(1.2);
            g.strokeLine(q[0], q[1], q[0], q[1] - 16);
            tag(g, q[0], q[1] - 24, label, c, Color.web("#0B1220", 0.8));
        }
        minimap(g, 14, 14, 210, 150);
        compass(g, 262, 52);
        String[][] help = {{"B", "返回漫游"}, {"拖动", "旋转"}, {"滚轮", "缩放"}, {"Esc", "退出"}};
        double y = h - 18 - (help.length - 1) * 24;
        for (String[] k : help) {
            text(g, k[1], w - 66, y, INK, 12, false, TextAlignment.RIGHT);
            g.setFill(Color.web("#FFFFFF", 0.9));
            g.fillRoundRect(w - 58, y - 9, 44, 18, 4, 4);
            text(g, k[0], w - 36, y, Color.web("#111827"), 10.5, true, TextAlignment.CENTER);
            y += 24;
        }
        String note = "剖切鸟瞰：离底板 " + CUT_H + " m 水平剖切，顶板与上部构件不显示；示意场景，非实景扫描";
        g.setFill(Color.web("#0B1220", 0.6));
        g.fillRoundRect(10, h - 26, width(note, 10.5, false) + 12, 20, 6, 6);
        text(g, note, 16, h - 16, Color.web("#CBD5E1"), 10.5, false, TextAlignment.LEFT);
    }

    private static void tag(GraphicsContext g, double x, double y, String s, Color fg, Color bg) {
        double tw = width(s, 11, true) + 12;
        g.setFill(bg);
        g.fillRoundRect(x - tw / 2, y - 9, tw, 18, 6, 6);
        g.setStroke(fg.deriveColor(0, 1, 1, 0.8));
        g.setLineWidth(1);
        g.strokeRoundRect(x - tw / 2, y - 9, tw, 18, 6, 6);
        text(g, s, x, y, fg, 11, true, TextAlignment.CENTER);
    }

    /** 屏幕点是否可见（深度缓冲中该处没有更近的物体）。 */
    private boolean visible(double[] q) {
        float d = raster.depthAt((int) q[0], (int) q[1]);
        return d <= 1 / q[2] * 1.03;
    }

    private void lampGlow(GraphicsContext g) {
        for (P3 l : lamps) {
            double[] q = proj(l.minus(new P3(0, 0.09, 0)));
            if (q == null || q[2] > 70 || !visible(q)) {
                continue;
            }
            double r = Math.max(5, 1.4 * focal / q[2]);
            double a = 0.42 * (1 - q[2] / 70);
            g.setFill(new RadialGradient(0, 0, q[0], q[1], r, false, CycleMethod.NO_CYCLE,
                    new Stop(0, Color.web("#FFF4C2", a)), new Stop(1, Color.web("#FFF4C2", 0))));
            g.fillOval(q[0] - r, q[1] - r, r * 2, r * 2);
        }
    }

    /** 甲烷或一氧化碳超限处的半透明气团（报警琥珀、断电红），随风流飘向下游；被遮挡的不画。 */
    private void gas(GraphicsContext g) {
        for (FaultDetector.Hit h : hits) {
            if (!h.fault().id().equals("F01") && !h.fault().id().equals("F03")) {
                continue;
            }
            Anchor a = lay.anchors().get(h.target());
            if (a == null) {
                continue;
            }
            Roadway r = lay.roadways().get(a.roadway());
            JsonNode p = points.get(h.target());
            boolean cut = p != null && p.path("cut").isNumber() && p.path("value").asDouble() >= p.path("cut").asDouble();
            Color c = h.fault().id().equals("F03") ? Color.web("#9CA3AF") : cut ? BAD : WARN;
            for (int k = 0; k < 10; k++) {
                double d = a.along() - 3 + k * 2.2 + Math.sin(phase * 1.3 + k) * 0.8;
                P3 at = d > r.length() && a.roadway().equals("face") ? lay.roadways().get("tail").at(d - r.length()) : r.at(Math.min(d, r.length()));
                double[] q = proj(at.plus(new P3(0, r.height() - 0.7, 0)));
                if (q == null || q[2] < 2.5 || !visible(q)) {
                    continue;
                }
                double rad = Math.min(1.6 * focal / q[2], canvas.getWidth() * 0.25);
                g.setFill(new RadialGradient(0, 0, q[0], q[1], rad, false, CycleMethod.NO_CYCLE,
                        new Stop(0, c.deriveColor(0, 1, 1, 0.26)), new Stop(1, c.deriveColor(0, 1, 1, 0))));
                g.fillOval(q[0] - rad, q[1] - rad * 0.6, rad * 2, rad * 1.2);
            }
        }
    }

    // ------------------------------------------------------------------ 界面叠加

    private void hud(GraphicsContext g, double w, double h) {
        minimap(g, 14, 14, 210, 150);
        compass(g, 262, 52);
        Object[] wh = where();
        Roadway r = (Roadway) wh[0];
        String loc = "当前位置：" + (r == null ? "—" : r.name() + " · 距起点 " + Math.round((double) wh[1]) + " m");
        String xyz = String.format("矿井局部坐标 X %.1f m　Z %.1f m（示意布置）", pos.x(), pos.z());
        g.setFill(Color.web("#0B1220", 0.72));
        g.fillRoundRect(14, 170, Math.max(width(loc, 12.5, true), width(xyz, 11, false)) + 20, 42, 8, 8);
        text(g, loc, 24, 182, INK, 12.5, true, TextAlignment.LEFT);
        text(g, xyz, 24, 200, Color.web("#CBD5E1"), 11, false, TextAlignment.LEFT);
        // 准心与对准目标
        g.setStroke(Color.web("#FFFFFF", 0.85));
        g.setLineWidth(1.4);
        g.strokeOval(cx - 7, cy - 7, 14, 14);
        String info = target(w, h);
        boolean roomRight = w - 314 >= 330;
        double left = roomRight ? 304 : 14;
        double top = roomRight ? 14 : 222;
        double maxW = roomRight ? w - 318 : Math.min(w - 28, 560);
        if (info == null) {
            String tip = "将准心对准测点或设备查看详情";
            double tw = width(tip, 13, false) + 30;
            pill(g, roomRight ? left + maxW / 2 : left + tw / 2, top + 14, tip);
        } else {
            card(g, left, top, maxW, info);
        }
        String[][] help = {{"Esc", "退出"}, {"W/S", "前进/后退"}, {"A/D", "平移"}, {"拖动", "转向"}, {"Shift", "奔跑"}, {"V", firstPerson ? "第三人称" : "第一人称"}};
        double y = h - 18 - (help.length - 1) * 24;
        for (String[] k : help) {
            text(g, k[1], w - 66, y, INK, 12, false, TextAlignment.RIGHT);
            g.setFill(Color.web("#FFFFFF", 0.9));
            g.fillRoundRect(w - 58, y - 9, 44, 18, 4, 4);
            text(g, k[0], w - 36, y, Color.web("#111827"), 10.5, true, TextAlignment.CENTER);
            y += 24;
        }
        String note = "示意场景：按中心线、断面与设计参数生成，非实景扫描";
        g.setFill(Color.web("#0B1220", 0.6));
        g.fillRoundRect(10, h - 26, width(note, 10.5, false) + 12, 20, 6, 6);
        text(g, note, 16, h - 16, Color.web("#CBD5E1"), 10.5, false, TextAlignment.LEFT);
    }

    /** 屏幕中心附近 40 m 内最近的测点、分站或断电器。 */
    private String target(double w, double h) {
        String best = null;
        double bestD = 70;
        for (Anchor a : lay.anchors().values()) {
            P3 p = lay.position(a.id());
            if (p == null) {
                continue;
            }
            P3 at = a.id().startsWith("ST") || a.id().startsWith("K") ? new P3(p.x(), 0.8, p.z()) : p.minus(new P3(0, 0.25, 0));
            double[] q = proj(at);
            if (q == null || q[2] > 40) {
                continue;
            }
            double d = Math.hypot(q[0] - cx, q[1] - cy);
            if (d < bestD) {
                bestD = d;
                best = a.id();
            }
        }
        if (best == null) {
            return null;
        }
        Anchor a = lay.anchors().get(best);
        StringBuilder sb = new StringBuilder();
        if (best.startsWith("ST")) {
            boolean on = online.getOrDefault(a.region(), true);
            sb.append("分站（区域").append(a.region()).append("）　").append(on ? "通信正常" : "通信中断");
        } else if (best.startsWith("K")) {
            JsonNode k = relays.get(best);
            sb.append(k == null ? best : k.path("name").asText()).append("　").append(power(best) ? "供电" : "断电").append("，馈电")
                    .append(k != null && k.path("feed").asBoolean() ? "有电" : "无电");
        } else {
            JsonNode p = points.get(best);
            if (p != null) {
                sb.append(p.path("name").asText()).append("（").append(best).append("）　").append(valueText(p)).append("　")
                        .append(p.path("statusText").asText());
                if (p.path("alarm").isNumber()) {
                    sb.append("\n报警 ").append(p.path("alarm").asDouble()).append("　断电 ").append(p.path("cut").asDouble()).append("　复电 ")
                            .append(p.path("restore").asDouble());
                }
            } else {
                sb.append(best);
            }
        }
        sb.append("\n").append(a.basis());
        for (FaultDetector.Hit hh : hits) {
            if (hh.target().equals(best)) {
                sb.append("\n").append(hh.fault().id()).append(" ").append(hh.fault().name()).append("：").append(hh.evidence());
            }
        }
        return sb.toString();
    }

    private void minimap(GraphicsContext g, double x, double y, double w, double h) {
        g.setFill(Color.web("#0B1220", 0.78));
        g.fillRoundRect(x, y, w, h, 10, 10);
        g.setStroke(Color.web("#334155"));
        g.strokeRoundRect(x, y, w, h, 10, 10);
        double minX = -70;
        double maxX = 310;
        double minZ = -50;
        double maxZ = 170;
        double sc = Math.min((w - 16) / (maxX - minX), (h - 16) / (maxZ - minZ));
        DoubleUnaryOperator mx = v -> x + 8 + (v - minX) * sc;
        DoubleUnaryOperator mz = v -> y + h - 8 - (v - minZ) * sc;
        for (Roadway r : lay.roadways().values()) {
            if (r.id().startsWith("shaft")) {
                P3 p = r.line().get(r.line().size() - 1);
                g.setFill(Color.web("#94A3B8"));
                g.fillOval(mx.applyAsDouble(p.x()) - 3, mz.applyAsDouble(p.z()) - 3, 6, 6);
                continue;
            }
            Color c = switch (r.air()) {
                case INTAKE -> Color.web("#38BDF8");
                case RETURN -> Color.web("#FB923C");
                default -> Color.web("#CBD5E1");
            };
            g.setStroke(c);
            g.setLineWidth(Math.max(2, r.width() * sc));
            for (int i = 1; i < r.line().size(); i++) {
                P3 a = r.line().get(i - 1);
                P3 b = r.line().get(i);
                g.strokeLine(mx.applyAsDouble(a.x()), mz.applyAsDouble(a.z()), mx.applyAsDouble(b.x()), mz.applyAsDouble(b.z()));
            }
        }
        for (FaultDetector.Hit hh : hits) {
            P3 p = lay.position(hh.target());
            if (p != null && hh.fault().level().equals("critical")) {
                g.setFill(BAD);
                g.fillOval(mx.applyAsDouble(p.x()) - 3, mz.applyAsDouble(p.z()) - 3, 6, 6);
            }
        }
        double px = mx.applyAsDouble(pos.x());
        double pz = mz.applyAsDouble(pos.z());
        double hx = Math.sin(yaw);
        double hz = -Math.cos(yaw);
        g.setFill(Color.web("#FACC15", 0.35));
        g.fillPolygon(new double[]{px, px + 22 * (hx * Math.cos(0.5) - hz * Math.sin(0.5)), px + 22 * (hx * Math.cos(-0.5) - hz * Math.sin(-0.5))},
                new double[]{pz, pz + 22 * (hx * Math.sin(0.5) + hz * Math.cos(0.5)), pz + 22 * (hx * Math.sin(-0.5) + hz * Math.cos(-0.5))}, 3);
        g.setFill(Color.web("#FACC15"));
        g.fillOval(px - 4, pz - 4, 8, 8);
        text(g, "北↑", x + w - 22, y + 14, MUTED, 10.5, false, TextAlignment.CENTER);
    }

    private void compass(GraphicsContext g, double x, double y) {
        double deg = Math.toDegrees(Math.atan2(fw.x(), fw.z())) % 360;
        if (deg < 0) {
            deg += 360;
        }
        String[] names = {"北", "东北", "东", "东南", "南", "西南", "西", "西北"};
        String name = names[(int) Math.round(deg / 45) % 8];
        g.setFill(Color.web("#0B1220", 0.6));
        g.fillOval(x - 30, y - 30, 60, 60);
        g.setStroke(Color.web("#E2E8F0", 0.8));
        g.setLineWidth(2);
        g.strokeOval(x - 30, y - 30, 60, 60);
        text(g, name, x, y, INK, name.length() > 1 ? 15 : 20, true, TextAlignment.CENTER);
    }

    private static void pill(GraphicsContext g, double x, double y, String s) {
        Font f = Font.font(null, FontWeight.NORMAL, 13);
        Text m = new Text(s);
        m.setFont(f);
        double w = m.getLayoutBounds().getWidth() + 30;
        g.setFill(Color.web("#111827", 0.62));
        g.fillRoundRect(x - w / 2, y - 14, w, 28, 28, 28);
        g.setStroke(Color.web("#FFFFFF", 0.5));
        g.strokeRoundRect(x - w / 2, y - 14, w, 28, 28, 28);
        text(g, s, x, y, INK, 13, false, TextAlignment.CENTER);
    }

    private static double width(String s, double size, boolean bold) {
        Text m = new Text(s);
        m.setFont(Font.font(null, bold ? FontWeight.BOLD : FontWeight.NORMAL, size));
        return m.getLayoutBounds().getWidth();
    }

    /** 准心详情卡：首行为名称与读数，其后为阈值、安设依据与命中的故障；超宽的行按字符折行。 */
    private static void card(GraphicsContext g, double x, double y, double maxW, String s) {
        List<String> rows = new ArrayList<>();
        List<Boolean> head = new ArrayList<>();
        String[] src = s.split("\n");
        for (int i = 0; i < src.length; i++) {
            double size = i == 0 ? 12.5 : 11.5;
            String rest = src[i];
            while (!rest.isEmpty()) {
                int n = rest.length();
                while (n > 1 && width(rest.substring(0, n), size, i == 0) > maxW - 28) {
                    n--;
                }
                rows.add(rest.substring(0, n));
                head.add(i == 0);
                rest = rest.substring(n);
            }
        }
        double w = 0;
        for (int i = 0; i < rows.size(); i++) {
            w = Math.max(w, width(rows.get(i), head.get(i) ? 12.5 : 11.5, head.get(i)));
        }
        w = Math.min(w + 28, maxW);
        double h = rows.size() * 18 + 14;
        g.setFill(Color.web("#0B1220", 0.84));
        g.fillRoundRect(x, y, w, h, 10, 10);
        g.setStroke(Color.web("#FACC15", 0.9));
        g.setLineWidth(1.2);
        g.strokeRoundRect(x, y, w, h, 10, 10);
        for (int i = 0; i < rows.size(); i++) {
            text(g, rows.get(i), x + 14, y + 16 + i * 18, head.get(i) ? INK : Color.web("#CBD5E1"), head.get(i) ? 12.5 : 11.5, head.get(i),
                    TextAlignment.LEFT);
        }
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

    private static void text(GraphicsContext g, String s, double x, double y, Color c, double size, boolean bold, TextAlignment a) {
        g.setFill(c);
        g.setFont(Font.font(null, bold ? FontWeight.BOLD : FontWeight.NORMAL, size));
        g.setTextAlign(a);
        g.setTextBaseline(VPos.CENTER);
        g.fillText(s, x, y);
    }

    @Override
    protected void layoutChildren() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
    }
}
