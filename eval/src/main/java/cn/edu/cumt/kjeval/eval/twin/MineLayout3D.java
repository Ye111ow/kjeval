package cn.edu.cumt.kjeval.eval.twin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 演示矿井的三维巷道布置（单位 m；x 向东、y 向上、z 向北；煤层按水平简化）。
 * <p>
 * 建模方法采用“中心线＋断面”：每条巷道给出中心线折点和断面（矩形或半圆拱），由界面沿中心线拉伸成实体，
 * 这是矿井巷道三维建模的常用做法。布置为一个 U 型通风的综采工作面（12301）、一个压入式通风的掘进工作面（12302）
 * 和一采区回风巷，对应配置中的区域 18、19、20。
 * <p>
 * 测点位置按 AQ 1029—2019：回风隅角 T0 距切顶线 ≤1 m，工作面 T1 距回风巷 ≤10 m，回风巷 T2 距工作面 10～15 m（第6.2.1条图1 a)）；
 * 掘进工作面甲烷传感器距工作面 ≤5 m、回风流传感器距回风口 10～15 m（第6.3.1条图3）；风速传感器设在前后 10 m 内无分支、无拐弯的地点（第7.2条）；
 * 一氧化碳、温度传感器距顶板 ≤300 mm、距巷壁 ≥200 mm（第7.1.1、7.7.1条）。
 * 局部通风机安装在进风巷道中，距掘进巷道回风口不小于 10 m（《煤矿安全规程》(2025)第183条（二））。
 * <p>
 * 巷道长度按比例缩短（顺槽实际常在千米以上），井筒深度只画 60 m，断面尺寸为常见取值的假设，界面中注明。
 */
public final class MineLayout3D {
    /** 断面形状。 */
    public enum Shape { RECT, ARCH }

    /** 巷道风流性质：进风、回风、工作面、掘进、井筒。 */
    public enum Air { INTAKE, RETURN, FACE, HEADING, SHAFT_IN, SHAFT_OUT }

    public record P3(double x, double y, double z) {
        public P3 plus(P3 o) {
            return new P3(x + o.x, y + o.y, z + o.z);
        }

        public P3 minus(P3 o) {
            return new P3(x - o.x, y - o.y, z - o.z);
        }

        public P3 times(double k) {
            return new P3(x * k, y * k, z * k);
        }

        public double len() {
            return Math.sqrt(x * x + y * y + z * z);
        }

        public P3 unit() {
            double l = len();
            return l == 0 ? this : times(1 / l);
        }
    }

    /** 一条巷道：中心线（底板中线）折点按风流方向排列。 */
    public record Roadway(String id, String name, int region, Air air, Shape shape, double width, double height, List<P3> line) {
        public double length() {
            double s = 0;
            for (int i = 1; i < line.size(); i++) {
                s += line.get(i).minus(line.get(i - 1)).len();
            }
            return s;
        }

        /** 沿风流方向距起点 d 米处的中心线点。 */
        public P3 at(double d) {
            double left = Math.max(0, d);
            for (int i = 1; i < line.size(); i++) {
                P3 a = line.get(i - 1);
                P3 seg = line.get(i).minus(a);
                double l = seg.len();
                if (left <= l || i == line.size() - 1) {
                    return a.plus(seg.unit().times(Math.min(left, l)));
                }
                left -= l;
            }
            return line.get(line.size() - 1);
        }
    }

    /** 一个测点或设备的安放位置：所在巷道、沿巷道的距离、离底板高度，以及安放依据。 */
    public record Anchor(String id, int region, String roadway, double along, double height, String basis) {
    }

    /**
     * 横截面（剖切位置）：在巷道 roadway 上距起点 along 米处剖切，看向风流方向。
     * contents 为该断面要画的设备（belt 带式输送机、support 液压支架、conveyor 刮板输送机、shearer 采煤机、duct 风筒、
     * roadheader 掘进机、cable 通信电缆）；断面附近 ±window 米内的测点投影到断面上。
     */
    public record Section(String id, String name, String roadway, double along, double window, List<String> contents) {
    }

    /** 风流路线：粒子沿这些巷道依次流动（id 序列），speedPoint 为决定流速的风速测点。 */
    public record FlowPath(String name, List<String> roadways, int region, String speedPoint) {
    }

    public static final double FACE_LENGTH = 200;
    public static final double CUTTING_HEIGHT = 3.2;

    private final Map<String, Roadway> roads = new LinkedHashMap<>();
    private final Map<String, Anchor> anchors = new LinkedHashMap<>();
    private final List<FlowPath> flows = new ArrayList<>();
    private final List<Section> sections = new ArrayList<>();

    private MineLayout3D() {
    }

    private static P3 p(double x, double y, double z) {
        return new P3(x, y, z);
    }

    private void road(Roadway r) {
        roads.put(r.id(), r);
    }

    private void anchor(String id, int region, String roadway, double along, double height, String basis) {
        anchors.put(id, new Anchor(id, region, roadway, along, height, basis));
    }

    /** 演示矿井的布置。 */
    public static MineLayout3D demo() {
        MineLayout3D m = new MineLayout3D();
        // 井筒与大巷
        m.road(new Roadway("shaftIn", "进风井", 0, Air.SHAFT_IN, Shape.ARCH, 6, 6, List.of(p(-60, 60, -40), p(-60, 0, -40))));
        m.road(new Roadway("main", "主要进风大巷", 0, Air.INTAKE, Shape.ARCH, 4.8, 4.0, List.of(p(-60, 0, -40), p(260, 0, -40))));
        // 12301 综采工作面（区域18）：运输巷进风 → 工作面 → 回风巷
        m.road(new Roadway("gate", "12301 运输巷", 18, Air.INTAKE, Shape.RECT, 5.0, 3.5, List.of(p(0, 0, -40), p(0, 0, 160))));
        m.road(new Roadway("face", "12301 综采工作面", 18, Air.FACE, Shape.RECT, 6.0, CUTTING_HEIGHT, List.of(p(0, 0, 160), p(FACE_LENGTH, 0, 160))));
        m.road(new Roadway("tail", "12301 回风巷", 18, Air.RETURN, Shape.RECT, 5.0, 3.5, List.of(p(200, 0, 160), p(200, 0, -10))));
        // 12302 掘进工作面（区域19）：独头巷道，压入式局部通风
        m.road(new Roadway("heading", "12302 掘进巷道", 19, Air.HEADING, Shape.RECT, 4.5, 3.2, List.of(p(120, 0, 80), p(120, 0, -40))));
        // 一采区回风巷（区域20）与回风井
        m.road(new Roadway("link", "回风联络巷（调节风窗）", 20, Air.RETURN, Shape.RECT, 4.0, 3.0, List.of(p(260, 0, -40), p(260, 0, -10))));
        m.road(new Roadway("ret", "一采区回风巷", 20, Air.RETURN, Shape.ARCH, 4.8, 4.0, List.of(p(200, 0, -10), p(300, 0, -10))));
        m.road(new Roadway("shaftOut", "回风井", 0, Air.SHAFT_OUT, Shape.ARCH, 6, 6, List.of(p(300, 0, -10), p(300, 60, -10))));

        String g61 = "AQ 1029—2019 第6.2.1条图1 a)";
        // 回风巷从工作面起算：T2 距工作面 12 m（10～15 m）；风速、温度、CO 在其下游的直巷段
        m.anchor("T0", 18, "face", FACE_LENGTH - 2.5, 2.9, g61 + "：回风隅角，距切顶线 ≤1 m");
        m.anchor("T1", 18, "face", FACE_LENGTH - 8, 2.9, g61 + "：工作面，距回风巷 ≤10 m");
        m.anchor("T2", 18, "tail", 12, 3.2, g61 + "：回风巷，距工作面 10～15 m");
        m.anchor("FS1", 18, "tail", 40, 2.4, "AQ 1029—2019 第7.2条：前后 10 m 无分支、无拐弯、断面无变化处");
        m.anchor("WD1", 18, "tail", 52, 3.2, "AQ 1029—2019 第7.7.1条：距顶板 ≤300 mm，距巷壁 ≥200 mm");
        m.anchor("CO1", 18, "tail", 60, 3.2, "AQ 1029—2019 第7.1.1条：距顶板 ≤300 mm，距巷壁 ≥200 mm");
        m.anchor("ST18", 18, "gate", 170, 0.8, "分站设在进风流中（运输巷）");
        m.anchor("K1", 18, "gate", 174, 0.8, "断电控制对象：工作面及其回风巷内全部非本质安全型电气设备");
        m.anchor("T3", 19, "heading", 4, 2.9, "AQ 1029—2019 第6.3.1条图3：掘进工作面，距工作面 ≤5 m");
        m.anchor("T4", 19, "heading", 108, 2.9, "AQ 1029—2019 第6.3.1条图3：掘进工作面回风流中，距回风口 10～15 m");
        m.anchor("JF1", 19, "main", 160, 1.2, "《煤矿安全规程》(2025)第183条（二）：局部通风机在进风巷道中，距回风口不小于 10 m");
        m.anchor("ST19", 19, "main", 150, 0.8, "分站设在进风流中（大巷）");
        m.anchor("K2", 19, "main", 154, 0.8, "断电控制对象：掘进巷道内全部非本质安全型电气设备");
        m.anchor("K3", 19, "main", 157, 0.8, "局部通风机控制");
        m.anchor("T5", 20, "ret", 82, 3.4, "AQ 1029—2019 第6.4.1条：采区回风巷测风站设置甲烷传感器");
        m.anchor("FS2", 20, "ret", 85, 2.6, "AQ 1029—2019 第7.2条：采区回风巷测风站");
        m.anchor("ST20", 20, "ret", 40, 0.8, "一采区变电所旁");
        m.anchor("K4", 20, "ret", 44, 0.8, "一采区变电所馈出开关（异地断电）");

        m.flows.add(new FlowPath("12301 风路", List.of("shaftIn", "main:0-60", "gate", "face", "tail", "ret", "shaftOut"), 18, "FS1"));
        m.flows.add(new FlowPath("大巷—回风联络", List.of("shaftIn", "main", "link", "ret:60-100", "shaftOut"), 20, "FS2"));
        m.flows.add(new FlowPath("12302 掘进回风", List.of("heading"), 19, "JF1"));
        m.sections.add(new Section("A", "12301 运输巷（进风）", "gate", 150, 30, List.of("belt", "cable")));
        m.sections.add(new Section("B", "12301 综采工作面（回风隅角附近）", "face", 192, 12, List.of("support", "conveyor", "shearer")));
        m.sections.add(new Section("C", "12301 回风巷", "tail", 40, 25, List.of("cable")));
        m.sections.add(new Section("D", "12302 掘进巷道", "heading", 20, 22, List.of("duct", "roadheader")));
        m.sections.add(new Section("E", "一采区回风巷（测风站）", "ret", 84, 6, List.of("cable")));
        return m;
    }

    public List<Section> sections() {
        return sections;
    }

    /** 锚点在断面上的横向偏移（m，正值为风流方向右帮）。 */
    public double lateral(String anchorId) {
        Anchor a = anchors.get(anchorId);
        Roadway r = roads.get(a.roadway());
        return r.width() * 0.3;              // 与 position() 一致：朝风流方向看，测点在右帮一侧
    }

    public Map<String, Roadway> roadways() {
        return roads;
    }

    public Map<String, Anchor> anchors() {
        return anchors;
    }

    public List<FlowPath> flows() {
        return flows;
    }

    /** 锚点的三维坐标：巷道中心线上距起点 along 米、离底板 height 米处（偏向一帮 0.3 倍宽度，避开中线设备）。 */
    public P3 position(String anchorId) {
        Anchor a = anchors.get(anchorId);
        if (a == null) {
            return null;
        }
        Roadway r = roads.get(a.roadway());
        P3 c = r.at(a.along());
        P3 dir = r.at(Math.min(r.length(), a.along() + 1)).minus(r.at(Math.max(0, a.along() - 1))).unit();
        P3 side = new P3(dir.z(), 0, -dir.x()).times(r.width() * 0.3);
        return c.plus(side).plus(new P3(0, a.height(), 0));
    }
}
