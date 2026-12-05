package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.eval.twin.HeadingRig;

import java.util.List;
import java.util.Random;

/**
 * 12302 掘进工作面设备详图（场景原点 X0）。坐标：x 沿掘进方向（0 为巷道口），z 为巷道宽度方向（0～4.5 m），y 向上。
 * <p>
 * 场景分两段：巷道口段（0～20 m，含进风大巷中的局部通风机、开关与回风流甲烷 T4）和迎头段（显示为 22～58 m，代表距巷道口 84～120 m），
 * 中间以断线符号省略。设备与布置依据：
 * <ul>
 *   <li>悬臂式掘进机按 EBZ160 公开参数：机长 10.1 m、履带宽 2.4 m、铲板宽 3.0 m、机身高 1.6 m、截割伸缩 550 mm、截割头 46 r/min；
 *       部件为截割部（截割电机、伸缩截割臂、锥形截割头与螺旋布置截齿）、铲板与星轮、第一运输机、履带行走部、回转台、液压系统、电气控制箱、
 *       司机座椅与操作台、前照明灯与尾灯、非操作侧紧急停止按钮（规程第 142 条）、内外喷雾、机载甲烷断电仪（AQ 1029 第 6.3.4 条）；</li>
 *   <li>桥式转载机搭接在带式输送机机尾上方；带式输送机为槽形托辊；</li>
 *   <li>压入式对旋局部通风机（FBD No6.3/2×15）装在进风大巷，距巷道口 12 m（规程第 183 条要求不小于 10 m），两端带消声器，机壳上装开停传感器；</li>
 *   <li>风筒 Φ800 沿巷帮吊挂至迎头，末端装风筒传感器（AQ 1029 第 7.11 条）；迎头甲烷 T3 距迎头 4 m、回风流甲烷 T4 距巷道口 12 m（AQ 1029 图 3）；</li>
 *   <li>掘进工作面动力开关 K2 与局扇开关 K3 在大巷内，负荷侧装馈电传感器（AQ 1029 第 7.12 条）。</li>
 * </ul>
 */
final class HeadingScene {
    /** 场景向视图登记部件与测点位置。 */
    interface Registrar {
        int part(String key, String name, double x, double y, double z);

        void spot(String key, String reading, double x, double y, double z);
    }

    static final double X0 = 200;
    static final double W = 4.5;
    static final double H = 3.2;
    static final double FACE = 58;

    private final List<double[]> out;
    private final Registrar reg;
    private int pid;

    HeadingScene(List<double[]> out, Registrar reg) {
        this.out = out;
        this.reg = reg;
    }

    // ------------------------------------------------------------------ 构建

    private boolean showFace = true;

    /** 相机在迎头外侧时不画迎头煤壁（剖切显示），以便从前方观察掘进机。 */
    HeadingScene showFace(boolean v) {
        showFace = v;
        return this;
    }

    void build(HeadingRig rig, double phase, boolean k2, boolean k3, boolean fanOn, boolean ductAir) {
        pid = 0;
        roadway();
        fan(fanOn, phase);
        switches(k2, k3);
        duct(ductAir);
        belt(rig.running(), phase);
        bridge(rig.running(), phase);
        roadheader(rig, phase, k2);
        sensors();
    }

    private void roadway() {
        int floor = 0xC4C8CE;
        // 进风大巷（沿 z）与掘进巷道两段
        box(-5.2, -0.3, -18, 5.2, 0.3, 26.5, floor);
        box(0, -0.3, 0, 20, 0.3, W, floor);
        box(22, -0.3, 0, FACE - 22 + 0.6, 0.3, W, floor);
        // 断线符号
        for (int k = 0; k < 6; k++) {
            double z0 = k * W / 6;
            tri(new double[]{20, 0.01, z0}, new double[]{20.6, 0.01, z0 + W / 12}, new double[]{20, 0.01, z0 + W / 6}, 0x8A9099);
            tri(new double[]{22, 0.01, z0}, new double[]{21.4, 0.01, z0 + W / 12}, new double[]{22, 0.01, z0 + W / 6}, 0x8A9099);
        }
        // 底板人行道标线与轨道（迎头段）
        box(22, 0.005, 3.6, FACE - 22.5, 0.01, 0.06, 0xF5F5F5);
        rock(0, 20, 7);
        rock(22, FACE - 22, 11);
        rockMain();
        if (showFace) {
            face();
        }
    }

    /** 远侧巷帮：低多边形围岩、锚杆托盘，顶部收口。 */
    private void rock(double x0, double len, int seed) {
        Random r = new Random(seed);
        int nx = (int) Math.ceil(len / 1.0);
        int ny = 4;
        double[][] off = new double[nx + 1][ny + 1];
        for (int i = 0; i <= nx; i++) {
            for (int j = 0; j <= ny; j++) {
                off[i][j] = r.nextDouble() * 0.3;
            }
        }
        for (int i = 0; i < nx; i++) {
            for (int j = 0; j < ny; j++) {
                double[] a = wv(x0, len, nx, ny, i, j, off);
                double[] b = wv(x0, len, nx, ny, i + 1, j, off);
                double[] c = wv(x0, len, nx, ny, i + 1, j + 1, off);
                double[] d = wv(x0, len, nx, ny, i, j + 1, off);
                int g = 0x8F969E + (r.nextInt(3) - 1) * 0x070707;
                tri(a, b, c, g);
                tri(a, c, d, g + 0x050505);
            }
        }
        for (double x = x0 + 0.45; x < x0 + len; x += 0.9) {
            for (double y = 0.8; y < H; y += 0.9) {
                box(x - 0.08, y - 0.08, W - 0.06, 0.16, 0.16, 0.03, 0x6E655A);
            }
        }
        box(x0, H - 0.08, W - 0.3, len, 0.08, 0.3, 0x7C838B);
        // 菱形金属网（参照井下照片，网格约 0.25 m）
        for (double d = -H; d < len; d += 0.25) {
            double xa = x0 + Math.max(0, d);
            double ya = Math.max(0, -d);
            double xb = x0 + Math.min(len, d + H);
            double yb = ya + (xb - xa);
            mesh(xa, ya, xb, yb);
            double xc = x0 + Math.max(0, d);
            double yc = Math.min(H, H + d) ;
            double xd = x0 + Math.min(len, d + H);
            double yd = yc - (xd - xc);
            mesh(xc, yc, xd, yd);
        }
    }

    private void mesh(double xa, double ya, double xb, double yb) {
        if (xb - xa < 0.05) {
            return;
        }
        double z = W - 0.025;
        double t = 0.012;
        emit(new double[]{xa, ya - t, z, xb, yb - t, z, xb, yb + t, z, xa, ya + t, z}, 0x4A4D52, false);
    }

    private static double[] wv(double x0, double len, int nx, int ny, int i, int j, double[][] off) {
        return new double[]{x0 + len * i / nx, H * j / ny, W + off[i][j]};
    }

    private void rockMain() {
        Random r = new Random(5);
        for (int i = 0; i < 26; i++) {
            for (int j = 0; j < 4; j++) {
                double z0 = -18 + i;
                double y0 = j * 0.85;
                double e1 = r.nextDouble() * 0.3;
                double e2 = r.nextDouble() * 0.3;
                tri(new double[]{-5.2 - e1, y0, z0}, new double[]{-5.2, y0, z0 + 1}, new double[]{-5.2 - e2, y0 + 0.85, z0 + 1}, 0x959CA4);
                tri(new double[]{-5.2 - e1, y0, z0}, new double[]{-5.2 - e2, y0 + 0.85, z0 + 1}, new double[]{-5.2, y0 + 0.85, z0}, 0x8C939B);
            }
        }
    }

    /** 迎头煤壁：低多边形，带截割头留下的弧形截槽。 */
    private void face() {
        Random r = new Random(3);
        int nz = 9;
        int ny = 6;
        for (int i = 0; i < nz; i++) {
            for (int j = 0; j < ny; j++) {
                double z0 = W * i / nz;
                double z1 = W * (i + 1) / nz;
                double y0 = H * j / ny;
                double y1 = H * (j + 1) / ny;
                double d = r.nextDouble() * 0.15;
                int g = 0x26282B + (r.nextInt(3)) * 0x060606;
                tri(new double[]{FACE + d, y0, z0}, new double[]{FACE, y0, z1}, new double[]{FACE + 0.08, y1, z1}, g);
                tri(new double[]{FACE + d, y0, z0}, new double[]{FACE + 0.08, y1, z1}, new double[]{FACE, y1, z0}, g + 0x040404);
            }
        }
        for (int k = 0; k < 5; k++) {
            box(FACE - 0.01, 0.4 + k * 0.55, 0.5, 0.01, 0.03, W - 1, 0x3E4145);
        }
    }

    // ------------------------------------------------------------------ 局部通风机与开关

    /** 局扇：参照实物照片——圆筒机壳带法兰、顶部两只竖立的圆柱形接线盒、进风口为喇叭口（集流器）与护网、两只支脚，机壳上装开停传感器。 */
    private void fan(boolean on, double phase) {
        pid = reg.part("FAN", "压入式对旋局部通风机 FBD No6.3/2×15", -2.5, 2.0, -12);
        int body = on ? 0x1F9C8A : 0x6C7A77;
        double y = 0.95;
        for (double z : new double[]{-13.6, -10.6}) {
            box(-3.0, 0, z, 1.0, 0.52, 0.18, mix(body, 0x000000, 0.2));               // 支脚
        }
        cylZ(-2.5, y, -14.6, -14.2, 0.53, 0xC62828, 18);                            // 进风喇叭口（集流器）
        cylAxis(-2.5, y, -14.2, -2.5, y, -13.9, 0.53, 0.39, 18, 0xB71C1C);
        for (int k = 0; k < 8; k++) {                                              // 进风口护网
            double an = k * Math.PI / 8;
            cylAxis(-2.5 - Math.cos(an) * 0.51, y - Math.sin(an) * 0.51, -14.62, -2.5 + Math.cos(an) * 0.51, y + Math.sin(an) * 0.51, -14.62, 0.012, 0.012, 4, 0x3A1010);
        }
        cylZ(-2.5, y, -13.9, -12.1, 0.39, body, 18);                                // 一级机壳
        cylZ(-2.5, y, -12.1, -11.98, 0.44, mix(body, 0x000000, 0.25), 18);         // 中间法兰
        cylZ(-2.5, y, -11.98, -10.2, 0.39, mix(body, 0xFFFFFF, 0.06), 18);         // 二级机壳
        cylZ(-2.5, y, -10.2, -10.08, 0.44, mix(body, 0x000000, 0.25), 18);
        cylZ(-2.5, y, -13.95, -13.83, 0.44, mix(body, 0x000000, 0.25), 18);
        for (double zc : new double[]{-13.0, -11.1}) {                             // 竖立的圆柱形接线盒
            cylY(-2.5, y + 0.36, zc, 0.13, 0.32, body);
            cylY(-2.5, y + 0.68, zc, 0.16, 0.06, mix(body, 0x000000, 0.2));
            cylAxis(-2.38, y + 0.5, zc, -2.2, y + 0.5, zc, 0.04, 0.04, 8, 0x2D3138);  // 电缆引入嘴
        }
        reg.spot("FAN", "一级绕组温度", -2.5, y + 0.75, -13.0);
        reg.spot("FAN", "二级绕组温度", -2.5, y + 0.75, -11.1);
        reg.spot("FAN", "轴承振动速度", -2.5, y - 0.4, -12.05);
        reg.spot("FAN", "风量", -2.5, y + 0.45, -10.0);
        pid = reg.part("H-JF1", "局部通风机开停传感器 JF1", -2.05, 1.6, -12.5);
        box(-2.13, 1.05, -12.65, 0.08, 0.3, 0.26, 0xE7E9EC);
        quad(-2.135, 1.2, -12.6, -2.135, 1.28, -12.45, on ? 0x22C55E : 0x6B7280, true);
        pid = 0;
    }

    private void switches(boolean k2, boolean k3) {
        pid = reg.part("H-K3", "局扇开关（K3）及馈电传感器", -3.9, 1.6, -6.5);
        exBox(-4.6, 0, -7.2, 1.2, 1.1, 0.8, k3 ? 0x5D6B79 : 0x8E2C2C, k3);
        box(-4.4, 0, -6.2, 0.35, 0.4, 0.3, 0xEEF0F2);
        pid = reg.part("H-K2", "掘进工作面动力开关（K2）及馈电传感器", -3.9, 1.6, 6.0);
        exBox(-4.6, 0, 5.2, 1.2, 1.1, 0.8, k2 ? 0x5D6B79 : 0x8E2C2C, k2);
        box(-4.4, 0, 6.2, 0.35, 0.4, 0.3, 0xEEF0F2);
        pid = 0;
        // 动力电缆（沿大巷帮挂至巷道口，再沿掘进巷道巷帮）
        box(-5.0, 2.3, -7, 0.05, 0.05, 11, 0x1F2328);
        box(-5.0, 2.3, 4.0, 5.0, 0.05, 0.05, 0x1F2328);
        box(0, 2.3, 4.35, 20, 0.05, 0.05, 0x1F2328);
        box(22, 2.3, 4.35, FACE - 24, 0.05, 0.05, 0x1F2328);
    }

    private void exBox(double x, double y, double z, double w, double h, double d, int color, boolean on) {
        box(x, y, z, w, h, d, color);
        box(x + w, y + 0.1, z + 0.08, 0.03, h - 0.2, d - 0.16, mix(color, 0x000000, 0.15));
        quad(x + w + 0.035, y + h * 0.55, z + d * 0.3, x + w + 0.035, y + h * 0.8, z + d * 0.7, on ? 0x34D399 : 0xF87171, true);
        for (double zz = z + 0.12; zz < z + d - 0.05; zz += 0.2) {
            cylY(x + w * 0.5, y - 0.12, zz, 0.04, 0.12, 0x2D3138);
        }
    }

    /** 风筒：参照井下照片——黑色抗静电阻燃柔性风筒贴近顶板一角，沿钢丝绳吊挂，每 2 m 一道环箍。 */
    private void duct(boolean air) {
        pid = reg.part("DUCT", "风筒 Φ800 与风筒传感器", 40, 3.1, 3.9);
        int c = 0x2A2D31;
        int ring = 0x8A9099;
        double yy = 2.72;
        double zz = 3.95;
        for (double z = -10.0; z < 3.2; z += 2) {
            double ya = Math.min(yy, 0.95 + (z + 10.0) * 0.35);
            double yb = Math.min(yy, 0.95 + (Math.min(3.2, z + 2) + 10.0) * 0.35);
            cylAxis(-2.5, ya, z, -2.5, yb, Math.min(3.2, z + 2), 0.4, 0.4, 14, c);
            cylAxis(-2.5, yb, Math.min(3.2, z + 2) - 0.04, -2.5, yb, Math.min(3.2, z + 2) + 0.02, 0.415, 0.415, 14, ring);
        }
        cylAxis(-2.5, yy, 3.2, 0, yy, zz, 0.4, 0.4, 14, c);
        for (double[] seg : new double[][]{{0, 20}, {22, FACE - 5}}) {
            for (double x = seg[0]; x < seg[1]; x += 2) {
                double e = Math.min(seg[1], x + 2);
                cylX(x, e, yy, zz, 0.4, c, 14);
                if (e < seg[1]) {
                    cylX(e - 0.04, e + 0.02, yy, zz, 0.415, ring, 14);
                }
                box(x + 1, yy + 0.4, zz - 0.01, 0.02, H - yy - 0.42, 0.02, 0x5B6168);     // 吊钩
            }
            box(seg[0], H - 0.04, zz - 0.01, seg[1] - seg[0], 0.015, 0.015, 0x5B6168);     // 吊挂钢丝绳
        }
        box(FACE - 5.3, yy - 0.12, zz - 0.62, 0.25, 0.2, 0.22, 0xE7E9EC);                  // 风筒传感器（末端）
        quad(FACE - 5.31, yy - 0.06, zz - 0.6, FACE - 5.31, yy + 0.02, zz - 0.45, air ? 0x22C55E : 0xEF4444, true);
        reg.spot("DUCT", "风筒末端风量", FACE - 5.2, yy + 0.3, zz - 0.5);
        reg.spot("DUCT", "掘进巷道平均风速", FACE - 8, 1.6, 2.5);
        pid = 0;
    }

    // ------------------------------------------------------------------ 带式输送机与桥式转载机

    private void belt(boolean run, double phase) {
        pid = reg.part("BELT", "带式输送机（机尾段，B=800）", 30, 1.5, 2.25);
        double zc = 2.25;
        int frame = 0x3B4046;
        for (double[] seg : new double[][]{{0.5, 20}, {22.5, 40}}) {
            for (double x = seg[0]; x < seg[1]; x += 1.5) {
                box(x, 0, zc - 0.55, 0.05, 0.7, 0.05, frame);
                box(x, 0, zc + 0.5, 0.05, 0.7, 0.05, frame);
                cylZ(x + 0.02, 0.72, zc - 0.2, zc + 0.2, 0.054, 0x9AA0A6, 8);
                double ang = Math.toRadians(35);
                cylAxis(x + 0.02, 0.72, zc + 0.2, x + 0.02, 0.72 + 0.3 * Math.sin(ang), zc + 0.2 + 0.3 * Math.cos(ang), 0.054, 0.054, 8, 0x9AA0A6);
                cylAxis(x + 0.02, 0.72, zc - 0.2, x + 0.02, 0.72 + 0.3 * Math.sin(ang), zc - 0.2 - 0.3 * Math.cos(ang), 0.054, 0.054, 8, 0x9AA0A6);
                cylZ(x + 0.02, 0.22, zc - 0.45, zc + 0.45, 0.054, 0x9AA0A6, 8);
            }
            box(seg[0], 0.62, zc - 0.58, seg[1] - seg[0], 0.06, 0.06, frame);
            box(seg[0], 0.62, zc + 0.52, seg[1] - seg[0], 0.06, 0.06, frame);
            box(seg[0], 0.78, zc - 0.22, seg[1] - seg[0], 0.015, 0.44, 0x1B1B1B);
            box(seg[0], 0.3, zc - 0.4, seg[1] - seg[0], 0.012, 0.8, 0x1B1B1B);
            for (int s = -1; s <= 1; s += 2) {
                double[] a = {seg[0], 0.78, zc + s * 0.22};
                double[] b = {seg[1], 0.78, zc + s * 0.22};
                double[] c = {seg[1], 0.96, zc + s * 0.38};
                double[] d = {seg[0], 0.96, zc + s * 0.38};
                quad4(a, b, c, d, 0x1E1E1E);
            }
        }
        cylZ(40.2, 0.62, zc - 0.5, zc + 0.5, 0.25, 0x6B7280, 14);                  // 机尾滚筒
        box(39.9, 0, zc - 0.65, 0.7, 0.7, 0.1, frame);
        box(39.9, 0, zc + 0.55, 0.7, 0.7, 0.1, frame);
        pid = 0;
    }

    private void bridge(boolean run, double phase) {
        pid = reg.part("BRIDGE", "桥式转载机", 43.5, 2.3, 2.25);
        double zc = 2.25;
        double x0 = 38.6;
        double y0 = 1.65;
        double x1 = 47.1;
        double y1 = 1.2;
        int c = 0xC9951F;
        for (int s = -1; s <= 1; s += 2) {
            obox(new double[]{(x0 + x1) / 2, (y0 + y1) / 2 + 0.15, zc + s * 0.36}, x1 - x0, 0.3, 0.06, Math.atan2(y1 - y0, x1 - x0), c);
        }
        obox(new double[]{(x0 + x1) / 2, (y0 + y1) / 2, zc}, x1 - x0, 0.06, 0.66, Math.atan2(y1 - y0, x1 - x0), 0x55595F);
        double sp = run ? (phase * 0.9) % 0.6 : 0;
        for (double s = sp; s < x1 - x0; s += 0.6) {
            double x = x0 + s;
            double y = y0 + (y1 - y0) * s / (x1 - x0);
            box(x, y + 0.04, zc - 0.3, 0.05, 0.04, 0.6, 0x2B2D30);                // 刮板
        }
        for (int s = -1; s <= 1; s += 2) {
            cylZ(x0 + 0.3, 1.15, zc + s * 0.5, zc + s * 0.62, 0.12, 0x2B2D30, 10);  // 行走轮（骑在输送机机架上）
            box(x0 + 0.25, 1.15, zc + s * 0.52 - 0.04, 0.1, 0.5, 0.08, c);
        }
        reg.spot("BRIDGE", "", 43.5, 1.8, 2.25);
        pid = 0;
    }

    // ------------------------------------------------------------------ 掘进机（参照 EBZ160 实物照片）

    private void roadheader(HeadingRig rig, double phase, boolean powered) {
        double zc = 2.25;
        boolean run = rig.running();
        int yel = 0xE1A81E;
        int yelD = 0xB9871A;
        double ch = 0.38;                                   // 中部运输机通道半宽
        // 行走部：两条履带（宽 0.6 m，外缘宽 2.4 m），链轨节、驱动轮、导向轮、托链轮
        pid = reg.part("RH-TRACK", "行走部（履带）", 52, 1.0, zc - 1.25);
        for (int s = -1; s <= 1; s += 2) {
            double z = zc + s * 0.9 - 0.3;
            box(49.7, 0.12, z, 4.8, 0.5, 0.6, 0x3A3E43);
            for (double x = 49.5; x < 54.8; x += 0.2) {
                box(x, 0, z - 0.01, 0.15, 0.1, 0.62, 0x26292D);
                box(x, 0.62, z - 0.01, 0.15, 0.07, 0.62, 0x26292D);
            }
            cylZ(49.65, 0.36, z - 0.02, z + 0.62, 0.34, 0x4A4F55, 16);
            cylZ(54.55, 0.36, z - 0.02, z + 0.62, 0.34, 0x4A4F55, 16);
            for (double x = 50.8; x < 54; x += 1.1) {
                cylZ(x, 0.2, z + 0.05, z + 0.55, 0.12, 0x55595F, 10);
            }
        }
        // 本体：左右两半，中间为第一运输机通道
        pid = reg.part("RH", "悬臂式掘进机 EBZ160（本体）", 51.5, 2.5, zc);
        box(49.2, 0.55, zc - 1.05, 6.2, 0.7, 1.05 - ch, yel);
        box(49.2, 0.55, zc + ch, 6.2, 0.7, 1.05 - ch, yel);
        box(49.2, 0.55, zc - ch, 6.2, 0.15, 2 * ch, yelD);
        cylY(54.3, 1.25, zc, 0.75, 0.4, yelD);                                      // 回转台
        box(53.9, 1.25, zc - 0.55, 0.8, 0.55, 1.1, yel);                              // 回转台上的铰座
        for (int s = -1; s <= 1; s += 2) {                                           // 回转油缸
            cylAxis(52.6, 1.05, zc + s * 0.95, 54.0, 1.4, zc + s * 0.62, 0.08, 0.08, 8, 0xD0D5DA);
        }
        // 司机位置（左侧，z 小的一侧为操作侧）：座椅、操纵台、护栏
        box(51.6, 1.25, zc - 1.25, 0.5, 0.4, 0.5, 0x1E2124);
        box(51.6, 1.65, zc - 1.25, 0.08, 0.5, 0.5, 0x1E2124);
        box(52.2, 1.25, zc - 1.25, 0.5, 0.72, 0.45, 0x5F6670);
        for (int k = 0; k < 5; k++) {
            cylY(52.3 + k * 0.08, 1.97, zc - 1.05, 0.014, 0.16, 0x111111);
            box(52.28 + k * 0.08, 2.12, zc - 1.07, 0.04, 0.04, 0.04, k % 2 == 0 ? 0xC0392B : 0x1F2937);
        }
        box(51.5, 1.25, zc - 1.32, 1.4, 0.75, 0.04, yelD);
        // 前照明灯（回转台两侧）、尾灯、非操作侧紧急停止按钮
        for (int s = -1; s <= 1; s += 2) {
            box(55.25, 1.15, zc + s * 0.85 - 0.1, 0.16, 0.16, 0.2, 0x2F3338);
            quad(55.42, 1.18, zc + s * 0.85 - 0.08, 55.42, 1.28, zc + s * 0.85 + 0.08, 0xFFF7D6, true);
        }
        box(47.45, 1.4, zc - 0.95, 0.1, 0.12, 0.2, 0x8B1A1A);
        quad(47.44, 1.42, zc - 0.93, 47.44, 1.5, zc - 0.77, 0xFF4D4D, true);
        box(52.0, 1.0, zc + 1.06, 0.18, 0.18, 0.06, 0xF2C200);
        cylAxis(52.09, 1.09, zc + 1.12, 52.09, 1.09, zc + 1.18, 0.065, 0.065, 12, 0xD62828);
        reg.spot("RH", "总功率", 50.2, 2.15, zc);
        reg.spot("RH", "截割臂摆角", 54.3, 2.0, zc);
        // 后部箱体：左为电气控制箱，右为泵站与油箱，中间为运输机通道
        pid = reg.part("RH-ELEC", "电气控制箱（隔爆兼本安）", 48.8, 2.4, zc - 0.7);
        box(47.6, 1.25, zc - 1.1, 2.6, 0.72, 1.1 - ch - 0.02, 0x9BA5B0);
        for (double x = 47.8; x < 50.1; x += 0.5) {
            box(x, 1.97, zc - 1.05, 0.03, 0.01, 0.6, 0x7D8792);
        }
        quad(48.4, 1.5, zc - 1.105, 49.0, 1.75, zc - 1.105, powered ? 0x22D3EE : 0x334155, true);
        for (double x = 47.8; x < 50.2; x += 0.3) {
            cylY(x, 1.12, zc - 1.0, 0.04, 0.13, 0x2D3138);
        }
        pid = reg.part("RH-PUMP", "液压系统（油泵电机 90 kW、油箱）", 49.0, 2.6, zc + 0.75);
        box(47.6, 1.25, zc + ch + 0.02, 2.6, 0.62, 1.1 - ch - 0.02, yelD);             // 油箱
        cylX(47.8, 49.3, 2.12, zc + 0.75, 0.24, 0x4A5866, 16);                        // 油泵电机
        for (double x = 47.95; x < 49.2; x += 0.18) {
            cylX(x, x + 0.04, 2.12, zc + 0.75, 0.26, 0x3B4652, 16);                   // 电机散热筋
        }
        cylX(49.3, 49.75, 2.12, zc + 0.75, 0.17, 0x6B7682, 12);                       // 油泵
        box(49.9, 1.87, zc + 0.5, 0.4, 0.18, 0.5, 0x7C858F);                          // 阀组
        reg.spot("RH-PUMP", "液压油温", 48.4, 1.6, zc + 1.12);
        reg.spot("RH-PUMP", "绕组温度", 48.5, 2.4, zc + 0.75);
        reg.spot("RH-PUMP", "泵组振动速度", 49.55, 2.32, zc + 0.75);
        // 铲板：宽 3.0 m，前缘贴地，两侧挡板；左右蟹爪式装载臂（爪尖红色）
        pid = reg.part("RH-SHOVEL", "铲板部（蟹爪装载）", 56.4, 1.0, zc);
        quad4(new double[]{55.3, 0.55, zc - 1.3}, new double[]{57.35, 0.03, zc - 1.5}, new double[]{57.35, 0.03, zc + 1.5},
                new double[]{55.3, 0.55, zc + 1.3}, yel);
        for (int s = -1; s <= 1; s += 2) {
            quad4(new double[]{55.3, 0.55, zc + s * 1.3}, new double[]{57.35, 0.03, zc + s * 1.5}, new double[]{57.2, 0.32, zc + s * 1.52},
                    new double[]{55.3, 0.85, zc + s * 1.32}, yelD);
        }
        box(55.1, 0.1, zc - 1.3, 0.3, 0.5, 2.6, yelD);
        for (int s = -1; s <= 1; s += 2) {
            double dx = 56.35;
            double dz = zc + s * 0.75;
            cylY(dx, 0.33, dz, 0.3, 0.06, 0x5A4410);
            for (int k = 0; k < 2; k++) {
                double crank = (run ? phase * 2.4 : 0) + k * Math.PI;
                double ox = Math.cos(crank) * 0.18;
                double oz = Math.sin(crank) * 0.18 * s;
                double[] p0 = {dx + ox, 0.42, dz + oz};
                double[] p1 = {dx + 0.55 + ox * 0.5, 0.4, dz - s * 0.2 + oz * 0.5};
                double[] p2 = {dx + 0.85, 0.36, dz - s * 0.55 + oz * 0.3};
                cylAxis(p0[0], p0[1], p0[2], p1[0], p1[1], p1[2], 0.07, 0.065, 6, 0x3F4246);
                cylAxis(p1[0], p1[1], p1[2], p2[0], p2[1], p2[2], 0.065, 0.05, 6, 0x3F4246);
                box(p2[0] - 0.06, p2[1] - 0.05, p2[2] - 0.06, 0.12, 0.1, 0.12, 0xD32F2F);   // 爪尖
            }
        }
        // 第一运输机：铲板前缘—本体中部通道—伸出机尾并上翘
        pid = reg.part("RH-CONV", "第一运输机（刮板）", 50.5, 2.0, zc);
        double[][] path = {{57.0, 0.1}, {55.2, 0.62}, {49.4, 0.78}, {46.7, 1.6}};
        for (int i = 0; i + 1 < path.length; i++) {
            double x0 = path[i][0];
            double y0 = path[i][1];
            double x1 = path[i + 1][0];
            double y1 = path[i + 1][1];
            double tilt = Math.atan2(y1 - y0, x1 - x0);
            double len = Math.hypot(x1 - x0, y1 - y0);
            double[] c = {(x0 + x1) / 2, (y0 + y1) / 2, zc};
            obox(c, len, 0.05, 2 * ch - 0.06, tilt, 0x52575E);
            for (int s = -1; s <= 1; s += 2) {
                obox(new double[]{c[0], c[1] + 0.12, zc + s * (ch - 0.03)}, len, 0.28, 0.04, tilt, 0x6B7280);
            }
            double sp = run ? (phase * 1.1) % 0.45 : 0;
            for (double d = sp; d < len; d += 0.45) {
                double f = d / len;
                box(x0 + (x1 - x0) * f - 0.025, y0 + (y1 - y0) * f + 0.03, zc - ch + 0.06, 0.05, 0.04, 2 * ch - 0.12, 0x2B2D30);
            }
        }
        cylZ(46.75, 1.6, zc - ch, zc + ch, 0.14, 0x55595F, 12);                       // 机尾链轮
        // 截割部：截割电机（带散热筋）、悬臂、伸缩内筒、截割头；升降油缸
        pid = reg.part("RH-CUT", "截割部（截割电机 160 kW、截割头）", 56.0, 2.8, zc);
        double yaw = rig.boomYaw();
        double pitch = -0.17 + (rig.boomPitch() + 0.12) / 0.5 * 0.39;                // 按 3.2 m 巷高限定截割头上下极限
        double[] dir = {Math.cos(pitch) * Math.cos(yaw), Math.sin(pitch), Math.cos(pitch) * Math.sin(yaw)};
        double[] piv = {54.2, 1.75, zc};
        double[] mA = add(piv, dir, 0.3);
        double[] mB = add(piv, dir, 1.6);
        cylAxis(piv[0], piv[1], piv[2], mA[0], mA[1], mA[2], 0.38, 0.45, 16, yelD);
        cylAxis(mA[0], mA[1], mA[2], mB[0], mB[1], mB[2], 0.45, 0.45, 16, yel);
        for (double s = 0.4; s < 1.55; s += 0.14) {
            double[] q0 = add(piv, dir, s);
            double[] q1 = add(piv, dir, s + 0.05);
            cylAxis(q0[0], q0[1], q0[2], q1[0], q1[1], q1[2], 0.48, 0.48, 16, yelD);
        }
        double[] bB = add(piv, dir, 2.5);
        cylAxis(mB[0], mB[1], mB[2], bB[0], bB[1], bB[2], 0.36, 0.32, 12, yel);
        double[] tE = add(piv, dir, 2.5 + rig.telescope());
        cylAxis(bB[0], bB[1], bB[2], tE[0], tE[1], tE[2], 0.27, 0.27, 12, 0xBFC5CB);
        head(tE, dir, rig.cutAngle());
        for (int s = -1; s <= 1; s += 2) {                                          // 升降油缸
            double[] a = {54.95, 1.05, zc + s * 0.38};
            double[] b = add(piv, dir, 1.25);
            cylAxis(a[0], a[1], a[2], b[0], b[1] - 0.36, b[2] + s * 0.28, 0.085, 0.085, 10, 0xD0D5DA);
        }
        double[] spM = add(piv, dir, 0.95);
        reg.spot("RH-CUT", "绕组温度", spM[0], spM[1] + 0.5, spM[2]);
        reg.spot("RH-CUT", "机壳表面温度", spM[0], spM[1] - 0.35, spM[2] - 0.45);
        double[] spB = add(piv, dir, 2.4);
        reg.spot("RH-CUT", "前轴承振动速度", spB[0], spB[1] + 0.38, spB[2]);
        reg.spot("RH-CUT", "截割电机电流", 54.0, 1.6, zc - 0.8);
        double[] hE = add(tE, dir, 1.27);
        reg.spot("RH-CUT", "截割头转速", hE[0], hE[1] + 0.55, hE[2]);
        // 喷雾：悬臂前端外喷雾喷嘴环、沿悬臂的供水管
        pid = reg.part("RH-SPRAY", "内外喷雾", bB[0], bB[1] + 0.6, bB[2]);
        double[] e1 = perp(dir);
        double[] e2 = cross(dir, e1);
        double[] ring = add(piv, dir, 2.45);
        for (int k = 0; k < 10; k++) {
            double an = k * Math.PI / 5;
            double[] p = {ring[0] + (e1[0] * Math.cos(an) + e2[0] * Math.sin(an)) * 0.37, ring[1] + (e1[1] * Math.cos(an) + e2[1] * Math.sin(an)) * 0.37,
                    ring[2] + (e1[2] * Math.cos(an) + e2[2] * Math.sin(an)) * 0.37};
            box(p[0] - 0.03, p[1] - 0.03, p[2] - 0.03, 0.06, 0.06, 0.06, 0x2563EB);
        }
        double[] h0 = add(piv, dir, 0.4);
        cylAxis(49.2, 1.3, zc + 1.05, h0[0], h0[1] + 0.48, h0[2] + 0.2, 0.03, 0.03, 6, 0x1D4ED8);
        cylAxis(h0[0], h0[1] + 0.48, h0[2] + 0.2, ring[0], ring[1] + 0.38, ring[2] + 0.1, 0.03, 0.03, 6, 0x1D4ED8);
        reg.spot("RH-SPRAY", "外喷雾压力", ring[0], ring[1] + 0.5, ring[2]);
        reg.spot("RH-SPRAY", "内喷雾压力", 49.3, 1.6, zc + 1.05);
        // 机载甲烷断电仪（悬臂上方）
        double[] s0 = add(piv, dir, 2.0);
        pid = reg.part("RH-CH4", "机载甲烷断电仪", s0[0], s0[1] + 0.7, s0[2]);
        box(s0[0] - 0.12, s0[1] + 0.36, s0[2] - 0.08, 0.24, 0.2, 0.16, 0xBAC1C9);
        quad(s0[0] - 0.13, s0[1] + 0.42, s0[2] - 0.081, s0[0] + 0.0, s0[1] + 0.5, s0[2] - 0.081, 0xFF3B30, true);
        reg.spot("RH-CH4", "截割头附近甲烷", s0[0], s0[1] + 0.65, s0[2]);
        pid = 0;
    }

    /** 截割头：参照实物为粗大的柱锥形（底部直径约 1.06 m）带球冠形端部，4 头螺旋布置截齿，每个截齿下有齿座。 */
    private void head(double[] base, double[] dir, double angle) {
        double[][] prof = {{0, 0.52}, {0.18, 0.62}, {0.72, 0.56}, {1.05, 0.38}, {1.18, 0.22}, {1.27, 0.05}};
        int body = 0x3E4247;
        for (int i = 0; i + 1 < prof.length; i++) {
            double[] a = add(base, dir, prof[i][0]);
            double[] b = add(base, dir, prof[i + 1][0]);
            cylAxis(a[0], a[1], a[2], b[0], b[1], b[2], prof[i][1], prof[i + 1][1], 20, body);
        }
        double[] e1 = perp(dir);
        double[] e2 = cross(dir, e1);
        for (int st = 0; st < 4; st++) {
            for (int k = 0; k < 12; k++) {
                double s = 0.06 + k * 0.095;
                double r = radius(prof, s);
                double an = angle + st * Math.PI / 2 + k * 0.5;
                double[] rad = {e1[0] * Math.cos(an) + e2[0] * Math.sin(an), e1[1] * Math.cos(an) + e2[1] * Math.sin(an),
                        e1[2] * Math.cos(an) + e2[2] * Math.sin(an)};
                double[] c = add(base, dir, s);
                double[] p0 = {c[0] + rad[0] * r, c[1] + rad[1] * r, c[2] + rad[2] * r};
                double[] p1 = {p0[0] + rad[0] * 0.06, p0[1] + rad[1] * 0.06, p0[2] + rad[2] * 0.06};
                cylAxis(p0[0], p0[1], p0[2], p1[0], p1[1], p1[2], 0.045, 0.04, 6, 0x2A2D31);          // 齿座
                double fwd = 0.25 + 0.6 * s;
                double[] p2 = {p1[0] + (rad[0] + dir[0] * fwd) * 0.1, p1[1] + (rad[1] + dir[1] * fwd) * 0.1, p1[2] + (rad[2] + dir[2] * fwd) * 0.1};
                cylAxis(p1[0], p1[1], p1[2], p2[0], p2[1], p2[2], 0.03, 0.008, 6, 0xA9AFB5);           // 截齿（硬质合金头）
            }
        }
    }

    private static double radius(double[][] prof, double s) {
        for (int i = 0; i + 1 < prof.length; i++) {
            if (s <= prof[i + 1][0]) {
                double f = (s - prof[i][0]) / (prof[i + 1][0] - prof[i][0]);
                return prof[i][1] + (prof[i + 1][1] - prof[i][1]) * f;
            }
        }
        return prof[prof.length - 1][1];
    }

    // ------------------------------------------------------------------ 传感器

    private void sensors() {
        pid = reg.part("H-T3", "迎头甲烷传感器 T3（距迎头 4 m）", FACE - 4, 3.05, 0.9);
        sensorBox(FACE - 4, 2.35, 0.9);
        pid = reg.part("H-T4", "回风流甲烷传感器 T4（距巷道口 12 m）", 12, 3.05, 0.9);
        sensorBox(12, 2.35, 0.9);
        pid = 0;
    }

    private void sensorBox(double x, double y, double z) {
        box(x - 0.005, y + 0.36, z - 0.005, 0.01, H - y - 0.36, 0.01, 0x374151);
        box(x - 0.12, y, z - 0.07, 0.24, 0.36, 0.14, 0xBAC1C9);
        box(x - 0.06, y + 0.36, z - 0.03, 0.12, 0.05, 0.06, 0x374151);
        quad(x - 0.09, y + 0.19, z - 0.075, x + 0.09, y + 0.27, z - 0.075, 0xFF3B30, true);
        cylY(x, y - 0.1, z, 0.04, 0.1, 0x6B7280);
    }

    // ------------------------------------------------------------------ 几何工具

    private void emit(double[] xyz, int color, boolean glow) {
        double[] p = new double[xyz.length + 3];
        System.arraycopy(xyz, 0, p, 0, xyz.length);
        for (int i = 0; i < xyz.length; i += 3) {
            p[i] += X0;
        }
        p[xyz.length] = color;
        p[xyz.length + 1] = glow ? 1 : 0;
        p[xyz.length + 2] = pid;
        out.add(p);
    }

    private void tri(double[] a, double[] b, double[] c, int color) {
        emit(new double[]{a[0], a[1], a[2], b[0], b[1], b[2], c[0], c[1], c[2]}, color, false);
    }

    private void quad4(double[] a, double[] b, double[] c, double[] d, int color) {
        emit(new double[]{a[0], a[1], a[2], b[0], b[1], b[2], c[0], c[1], c[2], d[0], d[1], d[2]}, color, false);
    }

    /** 竖直平面内的矩形（x 或 z 为常数），用于发光面。 */
    private void quad(double x0, double y0, double z0, double x1, double y1, double z1, int color, boolean glow) {
        if (Math.abs(x1 - x0) < 1e-9) {
            emit(new double[]{x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0}, color, glow);
        } else {
            emit(new double[]{x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0}, color, glow);
        }
    }

    private void box(double x, double y, double z, double w, double h, double d, int color) {
        double x1 = x + w;
        double y1 = y + h;
        double z1 = z + d;
        emit(new double[]{x, y1, z, x1, y1, z, x1, y1, z1, x, y1, z1}, color, false);
        emit(new double[]{x, y, z, x1, y, z, x1, y1, z, x, y1, z}, color, false);
        emit(new double[]{x, y, z1, x1, y, z1, x1, y1, z1, x, y1, z1}, color, false);
        emit(new double[]{x, y, z, x, y, z1, x, y1, z1, x, y1, z}, color, false);
        emit(new double[]{x1, y, z, x1, y, z1, x1, y1, z1, x1, y1, z}, color, false);
    }

    /** 定向长方体：中心 c，沿 xy 平面内倾角 tilt 的方向长 len，高 h，宽 w（沿 z），绕竖轴再转 yaw。 */
    private void obox(double[] c, double len, double h, double w, double tilt, int color) {
        obox(c, len, h, w, tilt, color, 0);
    }

    private void obox(double[] c, double len, double h, double w, double tilt, int color, double yaw) {
        double[] u = {Math.cos(tilt) * Math.cos(yaw), Math.sin(tilt), Math.cos(tilt) * Math.sin(yaw)};
        double[] v = {-Math.sin(tilt) * Math.cos(yaw), Math.cos(tilt), -Math.sin(tilt) * Math.sin(yaw)};
        double[] n = {-Math.sin(yaw), 0, Math.cos(yaw)};
        double[][] p = new double[8][];
        int i = 0;
        for (int a = -1; a <= 1; a += 2) {
            for (int b = -1; b <= 1; b += 2) {
                for (int cc = -1; cc <= 1; cc += 2) {
                    p[i++] = new double[]{c[0] + u[0] * a * len / 2 + v[0] * b * h / 2 + n[0] * cc * w / 2,
                            c[1] + u[1] * a * len / 2 + v[1] * b * h / 2 + n[1] * cc * w / 2, c[2] + u[2] * a * len / 2 + v[2] * b * h / 2 + n[2] * cc * w / 2};
                }
            }
        }
        int[][] f = {{0, 1, 3, 2}, {4, 5, 7, 6}, {0, 1, 5, 4}, {2, 3, 7, 6}, {0, 2, 6, 4}, {1, 3, 7, 5}};
        for (int[] q : f) {
            quad4(p[q[0]], p[q[1]], p[q[2]], p[q[3]], color);
        }
    }

    private void cylY(double x, double y, double z, double r, double h, int color) {
        cylAxis(x, y, z, x, y + h, z, r, r, 12, color);
    }

    private void cylZ(double x, double y, double z0, double z1, double r, int color, int n) {
        cylAxis(x, y, z0, x, y, z1, r, r, n, color);
    }

    private void cylX(double x0, double x1, double y, double z, double r, int color, int n) {
        cylAxis(x0, y, z, x1, y, z, r, r, n, color);
    }

    /** 任意轴向的圆柱/圆台（含两端面）。 */
    private void cylAxis(double ax, double ay, double az, double bx, double by, double bz, double r0, double r1, int n, int color) {
        double[] d = {bx - ax, by - ay, bz - az};
        double len = Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]);
        if (len < 1e-6) {
            return;
        }
        d = new double[]{d[0] / len, d[1] / len, d[2] / len};
        double[] e1 = perp(d);
        double[] e2 = cross(d, e1);
        double[] capA = new double[n * 3];
        double[] capB = new double[n * 3];
        for (int k = 0; k < n; k++) {
            double t0 = 2 * Math.PI * k / n;
            double t1 = 2 * Math.PI * (k + 1) / n;
            double c0 = Math.cos(t0);
            double s0 = Math.sin(t0);
            double c1 = Math.cos(t1);
            double s1 = Math.sin(t1);
            double[] o0 = {e1[0] * c0 + e2[0] * s0, e1[1] * c0 + e2[1] * s0, e1[2] * c0 + e2[2] * s0};
            double[] o1 = {e1[0] * c1 + e2[0] * s1, e1[1] * c1 + e2[1] * s1, e1[2] * c1 + e2[2] * s1};
            emit(new double[]{ax + o0[0] * r0, ay + o0[1] * r0, az + o0[2] * r0, ax + o1[0] * r0, ay + o1[1] * r0, az + o1[2] * r0,
                    bx + o1[0] * r1, by + o1[1] * r1, bz + o1[2] * r1, bx + o0[0] * r1, by + o0[1] * r1, bz + o0[2] * r1}, color, false);
            capA[k * 3] = ax + o0[0] * r0;
            capA[k * 3 + 1] = ay + o0[1] * r0;
            capA[k * 3 + 2] = az + o0[2] * r0;
            capB[k * 3] = bx + o0[0] * r1;
            capB[k * 3 + 1] = by + o0[1] * r1;
            capB[k * 3 + 2] = bz + o0[2] * r1;
        }
        emit(capA, mix(color, 0x000000, 0.15), false);
        emit(capB, mix(color, 0x000000, 0.1), false);
    }

    private static double[] perp(double[] d) {
        double[] ref = Math.abs(d[1]) < 0.9 ? new double[]{0, 1, 0} : new double[]{1, 0, 0};
        double[] e = cross(d, ref);
        double l = Math.sqrt(e[0] * e[0] + e[1] * e[1] + e[2] * e[2]);
        return new double[]{e[0] / l, e[1] / l, e[2] / l};
    }

    private static double[] cross(double[] a, double[] b) {
        return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }

    private static double[] add(double[] p, double[] d, double s) {
        return new double[]{p[0] + d[0] * s, p[1] + d[1] * s, p[2] + d[2] * s};
    }

    static int mix(int a, int b, double t) {
        int r = (int) (((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
        int g = (int) (((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
        int bl = (int) ((a & 255) * (1 - t) + (b & 255) * t);
        return r << 16 | g << 8 | bl;
    }
}
