package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.eval.twin.FaultDetector;
import cn.edu.cumt.kjeval.eval.twin.HeadingRig;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.RelayConfig;
import com.fasterxml.jackson.databind.JsonNode;
import javafx.animation.AnimationTimer;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.scene.text.TextAlignment;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;

/**
 * 监控设备三维孪生：地面监控中心（调度大厅、机房）与各井下区域监控设备硐室的等轴测场景。
 * <p>
 * 设备外形参照矿用产品实物：甲烷传感器为不锈钢壳体、红色数码管、顶部声光报警灯；监控分站、本安电源为橙色隔爆兼本安箱体；
 * 环网交换机为红色箱体；断电器为蓝色箱体并配馈电传感器；机房为成排机柜、UPS 与精密空调，顶部黄色桥架。
 * 每台设备是一个部件（编号写入光栅化器的编号缓冲区，可点选），颜色与标签随实时数据、链路状态、设备台账和故障判定变化。
 * 场景为按配置生成的示意布置，设备尺寸取常见外形，不代表具体厂家型号。
 */
public final class DeviceTwinView extends Region {
    /** 部件：编号、名称、所在场景、标签锚点（世界坐标）。 */
    public record Part(int id, String key, String name, String scene, double[] anchor) {
    }

    /** 标签内容与色调。 */
    private record Tag(String text, int tone) {
    }

    private static final int OK = 0;
    private static final int WARN = 1;
    private static final int BAD = 2;
    private static final int IDLE = 3;
    private static final int INFO = 4;
    private static final double SS = 2;               // 超采样倍数（抗锯齿）

    private final MineConfig mine;
    private final Canvas canvas = new Canvas();
    private final SoftRaster raster = new SoftRaster(0.2);
    private final Map<String, Part> parts = new LinkedHashMap<>();
    private final Map<Integer, Part> byId = new HashMap<>();
    private final List<double[]> polys = new ArrayList<>();          // 每个：xyz…，最后 3 个为 颜色、发光、部件编号
    private boolean dirty = true;
    private long lastDraw;
    private double phase;

    // 数据
    private final Map<String, JsonNode> points = new HashMap<>();
    private final Map<String, JsonNode> relays = new HashMap<>();
    private final Map<Integer, Boolean> online = new HashMap<>();
    private final Map<Integer, JsonNode> links = new HashMap<>();
    private final Map<Integer, JsonNode> stationStat = new HashMap<>();
    private final Map<String, JsonNode> ledger = new HashMap<>();
    private List<FaultDetector.Hit> hits = List.of();
    private JsonNode hostA;
    private JsonNode hostB;
    private String overlay = "state";
    private String selected;
    private Consumer<String> onSelect = k -> { };
    private final HeadingRig rig = new HeadingRig();
    /** 掘进工作面详图中各部件的测点位置（读数名 → 世界坐标）。 */
    private final Map<String, List<Object[]>> spots = new HashMap<>();
    private boolean xray = true;
    private long lastStep;

    // 相机
    private double yaw = 2.45;
    private double pitch = 0.62;
    private double dist = 34;
    private double[] target = {13, 0.8, 7};
    private double tYaw = yaw;
    private double tPitch = pitch;
    private double tDist = dist;
    private double[] tTarget = target.clone();
    private double[] eye;
    private double[] fw;
    private double[] rt;
    private double[] up;
    private double focal;
    private double cx;
    private double cy;
    private double dragX;
    private double dragY;
    private boolean dragged;

    public DeviceTwinView(MineConfig mine) {
        this.mine = mine;
        getChildren().add(canvas);
        setMinSize(300, 300);
        canvas.setOnMousePressed(e -> {
            dragX = e.getX();
            dragY = e.getY();
            dragged = false;
        });
        canvas.setOnMouseDragged(e -> {
            double dx = e.getX() - dragX;
            double dy = e.getY() - dragY;
            if (Math.abs(dx) + Math.abs(dy) > 2) {
                dragged = true;
            }
            if (e.getButton() == MouseButton.SECONDARY || e.isShiftDown()) {
                double k = dist / focal;
                for (int i = 0; i < 3; i++) {
                    tTarget[i] -= (rt[i] * dx - flat(up)[i] * dy) * k;
                }
                tTarget[1] = target[1];
            } else {
                tYaw += dx * 0.006;
                tPitch = clamp(tPitch + dy * 0.004, 0.2, 1.45);
            }
            dragX = e.getX();
            dragY = e.getY();
        });
        canvas.setOnMouseReleased(e -> {
            if (!dragged && e.getButton() == MouseButton.PRIMARY) {
                Part p = byId.get(raster.idAt((int) (e.getX() * SS), (int) (e.getY() * SS)));
                select(p == null ? null : p.key());
                onSelect.accept(selected);
            }
        });
        canvas.setOnScroll(e -> tDist = clamp(tDist * Math.pow(0.998, e.getDeltaY()), 6, 90));
        new AnimationTimer() {
            @Override
            public void handle(long now) {
                double k = 0.18;
                boolean moving = Math.abs(tYaw - yaw) + Math.abs(tPitch - pitch) + Math.abs(tDist - dist) / 10 > 1e-3
                        || Math.abs(tTarget[0] - target[0]) + Math.abs(tTarget[2] - target[2]) > 1e-3;
                yaw += (tYaw - yaw) * k;
                pitch += (tPitch - pitch) * k;
                dist += (tDist - dist) * k;
                for (int i = 0; i < 3; i++) {
                    target[i] += (tTarget[i] - target[i]) * k;
                }
                phase = now / 1e9;
                double dt = lastStep == 0 ? 0 : Math.min(0.5, (now - lastStep) / 1e9);
                lastStep = now;
                JsonNode t3 = points.get("T3");
                rig.step(dt, relayPower("K2"), fanColor() == 0x2F855A, t3 == null ? 0.3 : t3.path("value").asDouble(0.3));
                if (rig.running() && parts.containsKey("RH") && now - lastDraw > 120_000_000L) {
                    dirty = true;                                   // 截割头、星轮、刮板随时间运动
                }
                boolean blinkTick = now - lastDraw > 500_000_000L;
                if ((moving || dirty || blinkTick) && getWidth() > 50 && Ui.showing(DeviceTwinView.this)) {
                    lastDraw = now;
                    draw();
                }
            }
        }.start();
    }

    private static double clamp(double v, double a, double b) {
        return Math.max(a, Math.min(b, v));
    }

    private static double[] flat(double[] v) {
        return new double[]{v[0], 0, v[2]};
    }

    // ------------------------------------------------------------------ 外部接口

    public void setOnSelect(Consumer<String> c) {
        onSelect = c;
    }

    public Map<String, Part> parts() {
        if (parts.isEmpty()) {
            build();
        }
        return parts;
    }

    public String selected() {
        return selected;
    }

    public void select(String key) {
        selected = key;
        dirty = true;
    }

    /** 选中并把镜头移到该设备。 */
    public void focus(String key) {
        select(key);
        Part p = parts().get(key);
        if (p != null && p.scene().equals("heading")) {
            boolean mouth = p.anchor()[0] < HeadingScene.X0 + 21;
            tTarget = new double[]{p.anchor()[0], Math.max(0.8, p.anchor()[1] - 0.9), p.anchor()[2]};
            tDist = key.startsWith("H-T") || key.equals("RH-CH4") || key.equals("H-JF1") ? 5 : key.equals("BELT") || key.equals("DUCT") ? 13 : 8.5;
            tPitch = 0.42;
            tYaw = mouth ? 2.35 : 2.25;
        } else if (p != null) {
            boolean small = key.startsWith("SEN");
            tTarget = new double[]{p.anchor()[0], Math.max(0.6, p.anchor()[1] - (small ? 1.0 : 0.7)), p.anchor()[2] - (small ? 0 : 0.3)};
            tDist = small ? 4.5 : p.scene().equals("center") ? 8 : 7;
            tPitch = small ? 0.28 : 0.45;
            tYaw = p.scene().equals("center") ? 2.7 : 2.75;
        }
    }

    /** 预设视角：center 监控中心全景、hall 调度大厅、room 机房、region18…区域硐室。 */
    public void view(String name) {
        switch (name) {
            case "hall" -> set(2.6, 0.55, 13, 7, 1, 9.5);
            case "room" -> set(2.3, 0.55, 10, 21, 1.1, 10);
            case "center" -> set(2.45, 0.6, 24, 13, 0.8, 7.5);
            case "heading" -> set(2.2, 0.48, 17, HeadingScene.X0 + 51.5, 1.1, 2.2);
            case "heading-mouth" -> set(2.35, 0.62, 19, HeadingScene.X0 - 1, 1.0, -3);
            default -> {
                if (name.startsWith("region")) {
                    double ox = regionOrigin(Integer.parseInt(name.substring(6)));
                    set(2.55, 0.52, 13.5, ox + 7.8, 1.3, 6.6);
                }
            }
        }
    }

    private void set(double y, double p, double d, double x, double yy, double z) {
        tYaw = y;
        tPitch = p;
        tDist = d;
        tTarget = new double[]{x, yy, z};
    }

    public void setOverlay(String o) {
        overlay = o;
        dirty = true;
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
        dirty = true;
    }

    public void setHosts(JsonNode a, JsonNode b) {
        hostA = a;
        hostB = b;
        JsonNode act = a != null && a.path("active").asBoolean() ? a : b;
        if (act != null) {
            act.path("stations").forEach(s -> stationStat.put(s.path("region").asInt(), s));
        }
        dirty = true;
    }

    public void setLinks(JsonNode l) {
        if (l != null) {
            l.forEach(x -> links.put(x.path("region").asInt(), x));
            dirty = true;
        }
    }

    public void setLedger(JsonNode items) {
        if (items != null) {
            ledger.clear();
            items.forEach(x -> {
                String t = x.path("target").asText("");
                if (!t.isEmpty() && !t.equals("null")) {
                    ledger.put(t, x);
                }
                ledger.put(x.path("id").asText(), x);
            });
            dirty = true;
        }
    }

    public void setHits(List<FaultDetector.Hit> h) {
        hits = h;
        dirty = true;
    }

    public void resetData() {
        points.clear();
        relays.clear();
        online.clear();
        links.clear();
        dirty = true;
    }

    JsonNode point(String id) {
        return points.get(id);
    }

    JsonNode relay(String id) {
        return relays.get(id);
    }

    JsonNode ledgerOf(String keyOrTarget) {
        return ledger.get(keyOrTarget);
    }

    JsonNode link(int region) {
        return links.get(region);
    }

    JsonNode stationStat(int region) {
        return stationStat.get(region);
    }

    boolean regionOnline(int region) {
        return online.getOrDefault(region, true);
    }

    JsonNode host(char role) {
        return role == 'A' ? hostA : hostB;
    }

    List<FaultDetector.Hit> hitsOf(String target) {
        List<FaultDetector.Hit> out = new ArrayList<>();
        for (FaultDetector.Hit h : hits) {
            if (h.target().equals(target) || ("ST".equals(h.target()) && target.equals("ST" + h.region()))
                    || ("LINK".equals(h.target()) && target.equals("SW" + h.region()))) {
                out.add(h);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ 场景

    static double regionOrigin(int region) {
        return 60 + (region - 18) * 34;
    }

    private Part part(String key, String name, String scene, double x, double y, double z) {
        Part p = parts.get(key);
        if (p == null) {
            p = new Part(parts.size() + 1, key, name, scene, new double[]{x, y, z});
            parts.put(key, p);
            byId.put(p.id(), p);
        }
        return p;
    }

    private int curPart;

    private void build() {
        polys.clear();
        buildCenter();
        for (RegionConfig r : mine.regions()) {
            buildRegion(r);
        }
        spots.clear();
        JsonNode jf = points.get("JF1");
        boolean fanOn = jf == null || jf.path("value").asDouble(1) >= 0.5;
        boolean faceVisible = eye == null || eye[0] < HeadingScene.X0 + HeadingScene.FACE;
        new HeadingScene(polys, new HeadingScene.Registrar() {
            @Override
            public int part(String key, String name, double x, double y, double z) {
                return DeviceTwinView.this.part(key, name, "heading", x + HeadingScene.X0, y, z).id();
            }

            @Override
            public void spot(String key, String reading, double x, double y, double z) {
                spots.computeIfAbsent(key, k -> new ArrayList<>()).add(new Object[]{reading, new double[]{x + HeadingScene.X0, y, z}});
            }
        }).showFace(faceVisible).build(rig, phase, relayPower("K2"), relayPower("K3"), fanOn, fanOn);
        dirty = false;
    }

    // ---------------- 地面监控中心

    private void buildCenter() {
        curPart = 0;
        box(-0.3, -0.35, -0.3, 26.6, 0.35, 14.6, 0xD7DCE3);                     // 地坪
        box(0, -0.02, 0, 15, 0.02, 14, 0xEEF0F3);                               // 大厅地面
        for (int i = 0; i < 17; i++) {                                         // 机房防静电架空地板
            for (int j = 0; j < 23; j++) {
                double x = 15.2 + i * 0.6;
                double z = 0.2 + j * 0.6;
                if (x + 0.6 > 26.1 || z + 0.6 > 14) {
                    continue;
                }
                quadY(x + 0.02, z + 0.02, x + 0.58, z + 0.58, 0.01, (i + j) % 2 == 0 ? 0xF3F5F8 : 0xE4E8EE);
            }
        }
        box(-0.2, 0, 13.8, 26.4, 3.4, 0.2, 0xF5F6F8);                           // 后墙
        box(-0.2, 0, 0, 0.2, 3.4, 13.8, 0xF0F2F5);                              // 左墙
        box(26, 0, 9.5, 0.2, 3.4, 4.3, 0xF0F2F5);
        // 玻璃隔断（框架）
        for (double z = 0.4; z < 13.8; z += 1.2) {
            if (z > 2.0 && z < 3.6) {
                continue;                                                      // 门洞
            }
            box(15, 0, z, 0.06, 2.9, 0.06, 0x8B949E);
        }
        box(15, 2.85, 0.4, 0.08, 0.1, 13.4, 0x8B949E);
        box(15, 0, 0.4, 0.08, 0.08, 13.4, 0x8B949E);

        // 调度大厅：弧形拼接大屏
        curPart = part("WALL", "拼接大屏", "center", 7.5, 3.3, 13.4).id();
        box(1.2, 0.6, 13.45, 12.6, 2.6, 0.3, 0x1F2933);
        int cols = 6;
        int rows = 3;
        for (int c = 0; c < cols; c++) {
            for (int rr = 0; rr < rows; rr++) {
                double x0 = 1.35 + c * 2.07;
                double y0 = 0.75 + rr * 0.8;
                quadZ(x0, y0, x0 + 2.0, y0 + 0.74, 13.44, 0x0F2A4A, true);
                screenContent(c, rr, x0, y0);
            }
        }
        // 操作台
        String[] deskKeys = {"DESK1", "DESK2", "DESK3", "CONSOLE"};
        String[] deskNames = {"调度台 1", "调度台 2", "安全监控值班台", "测评控制台（172.22.17.20）"};
        double[][] deskPos = {{2.0, 8.6}, {5.6, 8.6}, {9.2, 8.6}, {5.6, 5.2}};
        for (int i = 0; i < 4; i++) {
            double dx = deskPos[i][0];
            double dz = deskPos[i][1];
            curPart = part(deskKeys[i], deskNames[i], "center", dx + 1.5, 1.6, dz + 0.4).id();
            box(dx, 0, dz, 3.0, 0.72, 0.8, 0xF7F8FA);
            box(dx, 0.72, dz, 3.0, 0.04, 0.85, 0xD9DEE5);
            box(dx + 0.1, 0.05, dz + 0.78, 2.8, 0.6, 0.04, 0xB8C2CF);
            for (int m = 0; m < 3; m++) {
                double mx = dx + 0.3 + m * 0.85;
                box(mx + 0.3, 0.76, dz + 0.45, 0.06, 0.18, 0.06, 0x3A3F45);
                box(mx, 0.92, dz + 0.42, 0.66, 0.42, 0.04, 0x22262B);
                quadZ(mx + 0.03, 0.95, mx + 0.63, 1.31, dz + 0.415, i == 3 ? 0x1D4ED8 : (m == 1 ? 0x0E7490 : 0x1E3A8A), true);
            }
            for (int s = 0; s < 2; s++) {
                double sx = dx + 0.8 + s * 1.4;
                cyl(sx, 0.0, dz - 0.55, 0.04, 0.42, 0x2F3338);
                box(sx - 0.25, 0.42, dz - 0.8, 0.5, 0.08, 0.5, 0x2B2F35);
                box(sx - 0.25, 0.5, dz - 0.82, 0.5, 0.5, 0.06, 0x2B2F35);
            }
        }

        // 机房：机柜
        String[] rackKeys = {"HOST-A", "HOST-B", "SW-CORE", "LINK-SVC", "GW-MODBUS", "ODF"};
        String[] rackNames = {"中心站主机 A（172.22.17.10）", "中心站主机 B（172.22.17.11）", "核心交换机", "链路故障服务（172.22.17.31）",
                "Modbus TCP 网关（172.22.17.33）", "光纤配线架"};
        for (int i = 0; i < rackKeys.length; i++) {
            double x = 16.0 + i * 0.66;
            curPart = part(rackKeys[i], rackNames[i], "center", x + 0.3, 2.45, 11.5).id();
            box(x, 0.02, 11.0, 0.6, 2.1, 1.0, 0x23272D);
            box(x + 0.04, 0.1, 10.98, 0.52, 1.9, 0.02, 0x30363D);
            for (int k = 0; k < 9; k++) {                                       // 前门网孔
                quadZ(x + 0.07, 0.25 + k * 0.2, x + 0.53, 0.33 + k * 0.2, 10.965, 0x3B424B, false);
            }
            for (int k = 0; k < 6; k++) {
                quadZ(x + 0.42, 0.4 + k * 0.28, x + 0.47, 0.44 + k * 0.28, 10.955, ledFor(rackKeys[i], k), true);
            }
        }
        curPart = part("UPS", "UPS 不间断电源", "center", 21.1, 2.2, 11.5).id();
        for (int i = 0; i < 2; i++) {
            box(20.2 + i * 0.66, 0.02, 11.0, 0.6, 1.9, 0.9, 0xD5D9DF);
            quadZ(20.3 + i * 0.66, 1.4, 20.7 + i * 0.66, 1.65, 10.995, 0x16A34A, true);
            for (int k = 0; k < 5; k++) {
                quadZ(20.28 + i * 0.66, 0.3 + k * 0.18, 20.72 + i * 0.66, 0.36 + k * 0.18, 10.995, 0xB3B9C2, false);
            }
        }
        curPart = part("AC", "精密空调", "center", 23.6, 2.4, 11.5).id();
        box(23.0, 0.02, 11.0, 1.2, 2.1, 0.9, 0xF3F4F6);
        for (int k = 0; k < 10; k++) {
            quadZ(23.1, 0.25 + k * 0.17, 24.1, 0.31 + k * 0.17, 10.995, 0xC9CED6, false);
        }
        quadZ(23.4, 1.85, 23.8, 1.98, 10.995, 0x38BDF8, true);
        curPart = 0;
        // 顶部黄色桥架与竖向引下
        box(15.8, 2.45, 11.2, 8.6, 0.08, 0.5, 0xF2B705);
        box(15.8, 2.45, 11.2, 8.6, 0.18, 0.03, 0xE0A800);
        box(15.8, 2.45, 11.67, 8.6, 0.18, 0.03, 0xE0A800);
        box(24.3, 2.45, 2.0, 0.5, 0.08, 9.7, 0xF2B705);
        box(24.3, 0.02, 1.6, 0.5, 2.5, 0.5, 0xF2B705);
        curPart = part("FIBER", "至主井井下环网的光缆", "center", 24.55, 0.9, 1.0).id();
        box(24.25, -0.3, 1.0, 0.6, 0.33, 0.6, 0x6B7280);                         // 地面电缆井口
        curPart = 0;
        cyl(25.4, 0.02, 3.6, 0.09, 0.55, 0xDC2626);                              // 灭火器
        box(25.36, 0.55, 3.56, 0.08, 0.06, 0.08, 0x1F2937);
    }

    private void screenContent(int c, int r, double x0, double y0) {
        double z = 13.43;
        if (r == 2 && c < 3) {
            // 上排：三个井下区域状态
            int region = 18 + c;
            int col = regionColor(region);
            quadZ(x0 + 0.1, y0 + 0.1, x0 + 1.9, y0 + 0.64, z, col, true);
            quadZ(x0 + 0.2, y0 + 0.2, x0 + 0.9, y0 + 0.54, z - 0.001, 0x0B1E36, true);
            return;
        }
        Random rnd = new Random(c * 31 + r);
        if ((c + r) % 3 == 0) {
            for (int k = 0; k < 7; k++) {
                double h = 0.1 + rnd.nextDouble() * 0.45;
                quadZ(x0 + 0.15 + k * 0.25, y0 + 0.1, x0 + 0.3 + k * 0.25, y0 + 0.1 + h, z, k % 2 == 0 ? 0x38BDF8 : 0x22C55E, true);
            }
        } else if ((c + r) % 3 == 1) {
            quadZ(x0 + 0.1, y0 + 0.1, x0 + 1.9, y0 + 0.64, z, 0x123B63, true);
            for (int k = 0; k < 4; k++) {
                quadZ(x0 + 0.2 + k * 0.42, y0 + 0.2 + (k % 2) * 0.18, x0 + 0.5 + k * 0.42, y0 + 0.26 + (k % 2) * 0.18, z - 0.001, 0xFBBF24, true);
            }
        } else {
            quadZ(x0 + 0.15, y0 + 0.12, x0 + 1.0, y0 + 0.62, z, 0x1D4ED8, true);
            quadZ(x0 + 1.1, y0 + 0.12, x0 + 1.85, y0 + 0.36, z, 0x0E7490, true);
            quadZ(x0 + 1.1, y0 + 0.4, x0 + 1.85, y0 + 0.62, z, 0x155E75, true);
        }
    }

    private int ledFor(String key, int k) {
        int state = hostState(key);
        boolean blink = ((int) (phase * 2 + k)) % 2 == 0;
        if (state == BAD) {
            return k == 0 ? (blink ? 0xEF4444 : 0x5B1616) : 0x3A1515;
        }
        if (state == IDLE) {
            return k < 2 ? 0xF59E0B : 0x1F3A2A;
        }
        return k == 0 ? 0x22C55E : (blink && k % 2 == 1 ? 0x4ADE80 : 0x166534);
    }

    private int hostState(String key) {
        if (key.equals("HOST-A") || key.equals("HOST-B")) {
            JsonNode h = key.equals("HOST-A") ? hostA : hostB;
            if (h == null) {
                return BAD;
            }
            return h.path("active").asBoolean() ? OK : IDLE;
        }
        if (key.equals("LINK-SVC")) {
            return links.isEmpty() ? IDLE : OK;
        }
        return OK;
    }

    private int regionColor(int region) {
        int worst = OK;
        for (FaultDetector.Hit h : hits) {
            if (h.region() == region) {
                worst = Math.max(worst, h.fault().level().equals("critical") ? BAD : WARN);
            }
        }
        if (!online.getOrDefault(region, true)) {
            worst = BAD;
        }
        return worst == BAD ? 0xB91C1C : worst == WARN ? 0xB45309 : 0x15803D;
    }

    // ---------------- 井下区域硐室

    private void buildRegion(RegionConfig r) {
        double ox = regionOrigin(r.id());
        String sc = "region" + r.id();
        curPart = 0;
        double len = 22;
        box(ox - 0.3, -0.4, -0.3, len + 0.6, 0.4, 9.6, 0xBFC4CB);                 // 混凝土底板
        quadY(ox, 2.6, ox + len, 3.4, 0.005, 0xA8AEB6);                          // 轨道道床
        for (double x = ox + 0.3; x < ox + len; x += 0.7) {
            box(x, 0, 2.55, 0.18, 0.06, 0.9, 0x7C6A55);                          // 轨枕
        }
        box(ox, 0.06, 2.7, len, 0.07, 0.05, 0x5B6470);
        box(ox, 0.06, 3.25, len, 0.07, 0.05, 0x5B6470);
        rockWall(ox, len, r.id());
        // 喷浆设备硐室（后墙内凹，墙面刷白）
        box(ox + 3.0, 0, 8.4, 9.0, 3.2, 0.12, 0xE9ECEF);
        box(ox + 2.9, 0, 6.2, 0.12, 3.2, 2.3, 0xE2E6EA);
        box(ox + 12.0, 0, 6.2, 0.12, 3.2, 2.3, 0xE2E6EA);
        box(ox + 3.0, 0.002, 6.2, 9.0, 0.02, 2.2, 0xD5D9DE);
        // 设备架
        box(ox + 3.4, 0, 7.6, 8.2, 0.06, 0.6, 0x4B5563);
        for (double x = ox + 3.5; x < ox + 11.8; x += 1.35) {
            box(x, 0, 7.65, 0.06, 1.3, 0.06, 0x4B5563);
            box(x, 0, 8.15, 0.06, 1.3, 0.06, 0x4B5563);
        }
        box(ox + 3.4, 1.3, 7.6, 8.2, 0.06, 0.6, 0x4B5563);
        // 环网交换机（红）、本安电源（橙）、监控分站（橙，带显示窗与天线）
        curPart = part("SW" + r.id(), "区域 " + r.id() + " 环网交换机", sc, ox + 4.2, 2.1, 7.9).id();
        exBox(ox + 3.7, 1.36, 7.65, 1.0, 0.55, 0.5, commColor(r.id(), 0xD23B30), 0x7BD389);
        curPart = part("PS" + r.id(), "区域 " + r.id() + " 隔爆兼本安电源", sc, ox + 5.6, 2.1, 7.9).id();
        exBox(ox + 5.05, 1.36, 7.65, 1.1, 0.6, 0.5, 0xE87A2B, 0);
        RegionConfig rc = r;
        curPart = part("ST" + r.id(), "分站 " + rc.stationNo() + "（区域 " + r.id() + "）", sc, ox + 7.2, 2.45, 7.9).id();
        exBox(ox + 6.5, 1.36, 7.7, 1.4, 0.85, 0.32, stationColor(r.id()), regionOnline(r.id()) ? 0x22D3EE : 0x7F1D1D);
        cyl(ox + 7.75, 2.2, 7.85, 0.02, 0.45, 0x1F2937);                         // 天线
        // 断电器（蓝）与馈电传感器
        double rx = ox + 8.4;
        for (RelayConfig k : r.relays()) {
            curPart = part("REL" + k.id(), k.name() + "（" + k.id() + "）", sc, rx + 0.45, 2.1, 7.9).id();
            exBox(rx, 1.36, 7.7, 0.9, 0.55, 0.36, relayColor(k.id()), relayPower(k.id()) ? 0x34D399 : 0xF87171);
            box(rx + 0.25, 0.2, 7.75, 0.4, 0.45, 0.25, 0xF1F3F5);                // 馈电传感器
            quadZ(rx + 0.33, 0.45, rx + 0.57, 0.55, 7.745, relayFeed(k.id()) ? 0xEF4444 : 0x4B1C1C, true);
            rx += 1.05;
        }
        curPart = 0;
        // 线缆沿墙
        box(ox + 0.5, 2.6, 8.9, len - 1, 0.04, 0.04, 0x1F2937);
        box(ox + 0.5, 2.75, 8.9, len - 1, 0.03, 0.03, 0x1D4E89);
        // 传感器：吊挂在顶梁下
        double sx = ox + 1.6;
        int n = 0;
        List<PointConfig> sensors = r.points().stream().filter(DeviceTwinView::monitored).toList();
        for (PointConfig p : sensors) {
            String kind = p.kind().label();
            double x = sx + n * (len - 3) / Math.max(1, sensors.size() - 1);
            double z = 4.6 + (n % 2) * 1.1;
            curPart = 0;
            box(x - 0.05, 3.55, 0.3, 0.1, 0.1, 8.8, 0x6B7280);                     // 顶梁（工字钢）
            box(x - 0.05, 0, 0.3, 0.1, 3.6, 0.1, 0x6B7280);
            curPart = part("SEN" + p.id(), p.name() + "（" + p.id() + "）", sc, x, 3.25, z).id();
            box(x - 0.005, 2.55, z - 0.005, 0.01, 1.0, 0.01, 0x374151);              // 吊线
            sensor(x, 2.2, z, kind, p.id());
            n++;
        }
        // 局部通风机（有风电闭锁的区域）
        if (r.windLock() != null) {
            curPart = part("FAN" + r.id(), "局部通风机", sc, ox + 16.5, 1.7, 1.2).id();
            box(ox + 15.3, 0, 0.8, 2.6, 0.35, 0.7, 0x374151);
            cylX(ox + 15.2, 0.85, 1.15, 0.5, 2.8, fanColor());
            cylX(ox + 18.0, 0.85, 1.15, 0.42, 3.5, 0xE8B931);                       // 风筒
        }
        // 黄色护栏与警示牌
        curPart = 0;
        for (double x = ox + 2.9; x <= ox + 12.1; x += 0.92) {
            box(x, 0, 5.95, 0.05, 1.0, 0.05, 0xF5C518);
        }
        box(ox + 2.9, 0.95, 5.95, 9.2, 0.05, 0.05, 0xF5C518);
        box(ox + 2.9, 0.5, 5.95, 9.2, 0.04, 0.04, 0xF5C518);
        box(ox + 12.6, 0.9, 8.6, 1.4, 0.9, 0.04, 0xF8FAFC);
        quadZ(ox + 12.7, 1.5, ox + 13.9, 1.7, 8.59, 0x15803D, false);
        quadZ(ox + 12.7, 1.0, ox + 13.9, 1.4, 8.59, 0xE5E7EB, false);
        box(ox + 13.25, 0, 8.6, 0.05, 0.9, 0.05, 0x6B7280);
    }

    /** 安全监控传感器（甲烷、风速、温度、一氧化碳、局扇开停）；采煤机牵引等工况信号不单独建模。 */
    static boolean monitored(PointConfig p) {
        return switch (p.kind()) {
            case METHANE, WIND, TEMP, CO, FAN -> true;
            default -> false;
        };
    }

    /** 低多边形岩壁：后墙与左端墙，随机外凸并按面法向明暗，参照矿井巷道围岩。 */
    private void rockWall(double ox, double len, int seed) {
        Random rnd = new Random(seed * 7919L);
        int nx = (int) (len / 1.1);
        int ny = 5;
        double[][] zOff = new double[nx + 1][ny + 1];
        for (int i = 0; i <= nx; i++) {
            for (int j = 0; j <= ny; j++) {
                zOff[i][j] = rnd.nextDouble() * 0.55;
            }
        }
        for (int i = 0; i < nx; i++) {
            for (int j = 0; j < ny; j++) {
                double[] a = rv(ox, len, nx, ny, i, j, zOff);
                double[] b = rv(ox, len, nx, ny, i + 1, j, zOff);
                double[] c = rv(ox, len, nx, ny, i + 1, j + 1, zOff);
                double[] d = rv(ox, len, nx, ny, i, j + 1, zOff);
                int g1 = 0x9FA6AF + (rnd.nextInt(3) - 1) * 0x060606;
                int g2 = 0xA9B0B8 + (rnd.nextInt(3) - 1) * 0x050505;
                tri(a, b, c, g1);
                tri(a, c, d, g2);
            }
        }
        // 左端墙
        for (int k = 0; k < 8; k++) {
            for (int j = 0; j < ny; j++) {
                double z0 = k * 1.15;
                double y0 = j * 0.8;
                double e1 = rnd.nextDouble() * 0.4;
                double e2 = rnd.nextDouble() * 0.4;
                tri(new double[]{ox - 0.1 - e1, y0, z0}, new double[]{ox - 0.1, y0, z0 + 1.15}, new double[]{ox - 0.1 - e2, y0 + 0.8, z0 + 1.15}, 0xA3AAB2);
                tri(new double[]{ox - 0.1 - e1, y0, z0}, new double[]{ox - 0.1 - e2, y0 + 0.8, z0 + 1.15}, new double[]{ox - 0.1, y0 + 0.8, z0}, 0x99A0A9);
            }
        }
    }

    private static double[] rv(double ox, double len, int nx, int ny, int i, int j, double[][] zOff) {
        double x = ox + len * i / nx;
        double y = 4.0 * j / ny;
        double lean = j == ny ? -0.8 : 0;                    // 顶部向内收，像拱肩
        return new double[]{x, y + (j == ny ? 0.3 : 0), 9.0 + zOff[i][j] + lean};
    }

    /** 隔爆箱体：箱体、前盖螺栓边、显示窗、接线嘴。 */
    private void exBox(double x, double y, double z, double w, double h, double d, int color, int window) {
        box(x, y, z, w, h, d, color);
        box(x + 0.04, y + 0.04, z - 0.02, w - 0.08, h - 0.08, 0.02, darker(color, 0.88));
        for (double bx = x + 0.08; bx < x + w - 0.04; bx += 0.18) {
            box(bx, y + h - 0.07, z - 0.035, 0.03, 0.03, 0.02, 0xC0C4CA);
            box(bx, y + 0.04, z - 0.035, 0.03, 0.03, 0.02, 0xC0C4CA);
        }
        if (window != 0) {
            quadZ(x + w * 0.3, y + h * 0.45, x + w * 0.7, y + h * 0.8, z - 0.04, 0x10151B, false);
            quadZ(x + w * 0.33, y + h * 0.5, x + w * 0.67, y + h * 0.75, z - 0.045, window, true);
        }
        quadZ(x + w * 0.1, y + h * 0.1, x + w * 0.3, y + h * 0.25, z - 0.03, 0xE5E7EB, false);  // 铭牌
        for (double gx = x + 0.12; gx < x + w - 0.08; gx += 0.2) {
            cyl(gx, y - 0.12, z + d / 2, 0.035, 0.12, 0x2D3138);                    // 接线嘴
        }
    }

    /** 矿用传感器：不锈钢壳体、红色数码管、顶部报警灯；风速为圆管探头，温度为细长探头。 */
    private void sensor(double x, double y, double z, String kind, String id) {
        int state = sensorState(id);
        boolean blink = ((int) (phase * 3)) % 2 == 0;
        int body = overlayColor("SEN" + id, kind.contains("风速") ? 0xE8EAED : 0xBAC1C9);
        if (kind.contains("风速")) {
            box(x - 0.11, y, z - 0.08, 0.22, 0.32, 0.16, body);
            cylX(x - 0.35, y - 0.12, z, 0.07, 0.7, 0x9CA3AF);
        } else {
            box(x - 0.12, y, z - 0.07, 0.24, 0.36, 0.14, body);
            box(x - 0.06, y + 0.36, z - 0.03, 0.12, 0.05, 0.06, 0x374151);          // 提手
            cyl(x, y - 0.1, z, 0.04, 0.1, 0x6B7280);                               // 探头
        }
        quadZ(x - 0.09, y + 0.18, x + 0.09, y + 0.28, z - 0.075, 0x1A0A0A, false);
        quadZ(x - 0.08, y + 0.19, x + 0.08, y + 0.27, z - 0.077, state == IDLE ? 0x3A3A3A : 0xFF3B30, true);  // 数码管
        int lamp = state == BAD ? (blink ? 0xFF2D2D : 0x5A1010) : state == WARN ? (blink ? 0xFFB020 : 0x5A3A10) : 0x6B1D1D;
        cyl(x, y + 0.36, z + 0.03, 0.035, 0.06, lamp, state == BAD || state == WARN);
    }

    private int sensorState(String id) {
        JsonNode p = points.get(id);
        if (p == null) {
            return IDLE;
        }
        int worst = OK;
        for (FaultDetector.Hit h : hits) {
            if (h.target().equals(id)) {
                if (h.fault().id().equals("F08")) {
                    return IDLE;
                }
                worst = Math.max(worst, h.fault().level().equals("critical") ? BAD : WARN);
            }
        }
        return worst;
    }

    private boolean relayPower(String id) {
        JsonNode k = relays.get(id);
        return k == null || k.path("power").asBoolean(true);
    }

    private boolean relayFeed(String id) {
        JsonNode k = relays.get(id);
        return k == null || k.path("feed").asBoolean(true);
    }

    private int relayColor(String id) {
        return overlayColor("REL" + id, relayPower(id) ? 0x2A64B8 : 0x8E2323);
    }

    private int stationColor(int region) {
        return overlayColor("ST" + region, regionOnline(region) ? 0xE97B2C : 0x9B3A1E);
    }

    private int commColor(int region, int base) {
        if (!overlay.equals("comm")) {
            return overlayColor("SW" + region, base);
        }
        JsonNode l = links.get(region);
        if (l == null) {
            return 0x9CA3AF;
        }
        if (l.path("down").asBoolean() || l.path("frozen").asBoolean()) {
            return 0xDC2626;
        }
        return l.path("latencyMs").asInt() > 0 || l.path("bandwidthBps").asLong() > 0 || l.path("pendingFaults").asInt() > 0 ? 0xF59E0B : 0x16A34A;
    }

    private int fanColor() {
        JsonNode f = points.get("JF1");
        boolean run = f == null || f.path("value").asDouble(1) >= 0.5;
        return run ? 0x2F855A : 0x6B7280;
    }

    /** “调校到期”叠加：按台账到期级别着色；无台账记录的设备保持原色。 */
    private int overlayColor(String key, int base) {
        if (!overlay.equals("ledger")) {
            return base;
        }
        String target = key.startsWith("SEN") ? key.substring(3) : key.startsWith("REL") ? key.substring(3) : null;
        JsonNode l = target == null ? null : ledger.get(target);
        if (l == null && key.startsWith("ST")) {
            String no = mine.region(Integer.parseInt(key.substring(2))).stationNo();
            l = ledger.get("ST-" + no);
        }
        if (l == null) {
            return 0xCBD5E1;
        }
        String lv = l.path("level").asText();
        return lv.contains("超期") || lv.contains("8h") ? 0xDC2626 : lv.contains("即将") || lv.contains("无调校") ? 0xF59E0B : 0x16A34A;
    }

    // ---------------- 几何工具（坐标为米；polys 每项 = xyz… + 颜色 + 发光 + 部件）

    private void add(double[] xyz, int color, boolean glow) {
        double[] p = new double[xyz.length + 3];
        System.arraycopy(xyz, 0, p, 0, xyz.length);
        p[xyz.length] = color;
        p[xyz.length + 1] = glow ? 1 : 0;
        p[xyz.length + 2] = curPart;
        polys.add(p);
    }

    private void tri(double[] a, double[] b, double[] c, int color) {
        add(new double[]{a[0], a[1], a[2], b[0], b[1], b[2], c[0], c[1], c[2]}, color, false);
    }

    private void box(double x, double y, double z, double w, double h, double d, int color) {
        double x1 = x + w;
        double y1 = y + h;
        double z1 = z + d;
        add(new double[]{x, y1, z, x1, y1, z, x1, y1, z1, x, y1, z1}, color, false);
        add(new double[]{x, y, z, x1, y, z, x1, y1, z, x, y1, z}, color, false);
        add(new double[]{x, y, z1, x1, y, z1, x1, y1, z1, x, y1, z1}, color, false);
        add(new double[]{x, y, z, x, y, z1, x, y1, z1, x, y1, z}, color, false);
        add(new double[]{x1, y, z, x1, y, z1, x1, y1, z1, x1, y1, z}, color, false);
    }

    private void quadY(double x0, double z0, double x1, double z1, double y, int color) {
        add(new double[]{x0, y, z0, x1, y, z0, x1, y, z1, x0, y, z1}, color, false);
    }

    private void quadZ(double x0, double y0, double x1, double y1, double z, int color, boolean glow) {
        add(new double[]{x0, y0, z, x1, y0, z, x1, y1, z, x0, y1, z}, color, glow);
    }

    private void cyl(double x, double y, double z, double r, double h, int color) {
        cyl(x, y, z, r, h, color, false);
    }

    /** 竖直圆柱（10 棱），含顶面。 */
    private void cyl(double x, double y, double z, double r, double h, int color, boolean glow) {
        int n = 10;
        double[] top = new double[n * 3];
        for (int k = 0; k < n; k++) {
            double a0 = 2 * Math.PI * k / n;
            double a1 = 2 * Math.PI * (k + 1) / n;
            add(new double[]{x + r * Math.cos(a0), y, z + r * Math.sin(a0), x + r * Math.cos(a1), y, z + r * Math.sin(a1),
                    x + r * Math.cos(a1), y + h, z + r * Math.sin(a1), x + r * Math.cos(a0), y + h, z + r * Math.sin(a0)}, color, glow);
            top[k * 3] = x + r * Math.cos(a0);
            top[k * 3 + 1] = y + h;
            top[k * 3 + 2] = z + r * Math.sin(a0);
        }
        add(top, color, glow);
    }

    /** 沿 x 方向的圆柱（局扇、风筒、风速探头），含两端面。 */
    private void cylX(double x, double y, double z, double r, double len, int color) {
        int n = 14;
        double[] e0 = new double[n * 3];
        double[] e1 = new double[n * 3];
        for (int k = 0; k < n; k++) {
            double a0 = 2 * Math.PI * k / n;
            double a1 = 2 * Math.PI * (k + 1) / n;
            add(new double[]{x, y + r * Math.cos(a0), z + r * Math.sin(a0), x + len, y + r * Math.cos(a0), z + r * Math.sin(a0),
                    x + len, y + r * Math.cos(a1), z + r * Math.sin(a1), x, y + r * Math.cos(a1), z + r * Math.sin(a1)}, color, false);
            e0[k * 3] = x;
            e0[k * 3 + 1] = y + r * Math.cos(a0);
            e0[k * 3 + 2] = z + r * Math.sin(a0);
            e1[k * 3] = x + len;
            e1[k * 3 + 1] = y + r * Math.cos(a0);
            e1[k * 3 + 2] = z + r * Math.sin(a0);
        }
        add(e0, darker(color, 0.8), false);
        add(e1, darker(color, 0.8), false);
    }

    private static int darker(int c, double k) {
        return (int) (((c >> 16) & 255) * k) << 16 | (int) (((c >> 8) & 255) * k) << 8 | (int) ((c & 255) * k);
    }

    // ------------------------------------------------------------------ 绘制

    private void camera(double w, double h) {
        double cp = Math.cos(pitch);
        eye = new double[]{target[0] + Math.sin(yaw) * cp * dist, target[1] + Math.sin(pitch) * dist, target[2] + Math.cos(yaw) * cp * dist};
        fw = norm(new double[]{target[0] - eye[0], target[1] - eye[1], target[2] - eye[2]});
        rt = norm(cross(new double[]{0, 1, 0}, fw));
        up = cross(fw, rt);
        focal = w * 1.3;
        cx = w / 2;
        cy = h / 2;
    }

    private static double[] cross(double[] a, double[] b) {
        return new double[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }

    private static double[] norm(double[] v) {
        double l = Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
        return new double[]{v[0] / l, v[1] / l, v[2] / l};
    }

    private double[] proj(double x, double y, double z) {
        double dx = x - eye[0];
        double dy = y - eye[1];
        double dz = z - eye[2];
        double zc = dx * fw[0] + dy * fw[1] + dz * fw[2];
        if (zc < 0.2) {
            return null;
        }
        return new double[]{cx + (dx * rt[0] + dy * rt[1] + dz * rt[2]) * focal / zc, cy - (dx * up[0] + dy * up[1] + dz * up[2]) * focal / zc, zc};
    }

    private void draw() {
        double w = canvas.getWidth();
        double h = canvas.getHeight();
        polys.clear();
        build();
        camera(w * SS, h * SS);
        raster.resize((int) (w * SS), (int) (h * SS));
        raster.camera(eye[0], eye[1], eye[2], rt, up, fw, focal, cx, cy);
        raster.clear(0xEEF1F5);
        double[] sun = norm(new double[]{-0.35, 0.85, -0.4});
        Part sel = selected == null ? null : parts.get(selected);
        boolean xr = xray && sel != null && sel.scene().equals("heading");
        List<double[]> ghosts = new ArrayList<>();
        for (double[] p : polys) {
            int n = (p.length - 3) / 3;
            double[] xyz = new double[n * 3];
            System.arraycopy(p, 0, xyz, 0, n * 3);
            int color = (int) p[n * 3];
            boolean glow = p[n * 3 + 1] > 0;
            int pid = (int) p[n * 3 + 2];
            double[] li = new double[n];
            double[] fo = new double[n];
            double l = 1;
            if (!glow) {
                double ax = xyz[3] - xyz[0];
                double ay = xyz[4] - xyz[1];
                double az = xyz[5] - xyz[2];
                double bx = xyz[n * 3 - 3] - xyz[0];
                double by = xyz[n * 3 - 2] - xyz[1];
                double bz = xyz[n * 3 - 1] - xyz[2];
                double[] nn = norm(new double[]{ay * bz - az * by, az * bx - ax * bz, ax * by - ay * bx});
                double ndl = Math.abs(nn[0] * sun[0] + nn[1] * sun[1] + nn[2] * sun[2]);
                double ndv = Math.abs(nn[0] * fw[0] + nn[1] * fw[1] + nn[2] * fw[2]);
                l = 0.58 + 0.34 * ndl + 0.12 * ndv;
            }
            if (xr && pid != sel.id() && !(pid == 0 && floor(xyz))) {
                ghosts.add(p);                                     // 透视：其余部件半透明，稍后由远到近混合
                continue;
            }
            if (xr) {
                // 选中部件与底板正常绘制
            } else if (sel != null && pid != sel.id() && pid != 0) {
                color = mix(color, 0xE5E9EF, 0.55);                // 选中某设备时其余设备淡化
            } else if (sel != null && pid == 0) {
                color = mix(color, 0xEEF1F5, 0.35);
            }
            for (int i = 0; i < n; i++) {
                li[i] = l;
                fo[i] = 0;
            }
            raster.polygon(xyz, null, li, fo, null, color, false, pid);
        }
        if (xr) {
            ghosts.sort((a, b) -> Double.compare(depthOf(b), depthOf(a)));
            for (double[] p : ghosts) {
                int n = (p.length - 3) / 3;
                double[] xyz = new double[n * 3];
                System.arraycopy(p, 0, xyz, 0, n * 3);
                int pid = (int) p[n * 3 + 2];
                double[] li = new double[n];
                double[] fo = new double[n];
                Arrays.fill(li, 1.0);
                int color = mix((int) p[n * 3], 0xD7DEE8, 0.45);
                raster.polygonAlpha(xyz, li, fo, color, pid == 0 ? 0.16 : 0.11);
            }
        }
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.setImageSmoothing(true);
        g.drawImage(raster.image(), 0, 0, w, h);
        camera(w, h);
        labels(g, w, h);
        dirty = false;
    }

    private static boolean floor(double[] xyz) {
        for (int i = 1; i < xyz.length; i += 3) {
            if (xyz[i] > 0.02) {
                return false;
            }
        }
        return true;
    }

    private double depthOf(double[] p) {
        int n = (p.length - 3) / 3;
        double sx = 0;
        double sy = 0;
        double sz = 0;
        for (int i = 0; i < n; i++) {
            sx += p[i * 3];
            sy += p[i * 3 + 1];
            sz += p[i * 3 + 2];
        }
        return (sx / n - eye[0]) * fw[0] + (sy / n - eye[1]) * fw[1] + (sz / n - eye[2]) * fw[2];
    }

    HeadingRig rig() {
        return rig;
    }

    public void setXray(boolean v) {
        xray = v;
        dirty = true;
    }

    private static int mix(int a, int b, double t) {
        int r = (int) (((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
        int g = (int) (((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
        int bl = (int) ((a & 255) * (1 - t) + (b & 255) * t);
        return r << 16 | g << 8 | bl;
    }

    // ------------------------------------------------------------------ 标签

    /** 每台设备的标签：名称 · 状态，按状态着色；与已画标签重叠时上移。 */
    private void labels(GraphicsContext g, double w, double h) {
        List<double[]> placed = new ArrayList<>();
        Part selPart = selected == null ? null : parts.get(selected);
        if (selPart != null && selPart.scene().equals("heading")) {
            spotLabels(g, w, h, selPart, placed);
        }
        boolean xrMode = xray && selPart != null && selPart.scene().equals("heading");
        for (Part p : parts.values()) {
            if (xrMode && p != selPart) {
                continue;                                         // 透视时只标注选中部件
            }
            Tag t = tag(p);
            if (t == null) {
                continue;
            }
            double[] q = proj(p.anchor()[0], p.anchor()[1], p.anchor()[2]);
            if (q == null || q[0] < -50 || q[0] > w + 50 || q[1] < 0 || q[1] > h || q[2] > 60) {
                continue;
            }
            boolean isSel = p.key().equals(selected);
            Font f = Font.font(null, FontWeight.BOLD, 11.5);
            double tw = textWidth(t.text(), f) + 18;
            double th = 22;
            double x = q[0] - tw / 2;
            double y = q[1] - th;
            for (int guard = 0; guard < 8; guard++) {
                boolean hit = false;
                for (double[] r : placed) {
                    if (x < r[0] + r[2] && x + tw > r[0] && y < r[1] + r[3] && y + th > r[1]) {
                        y = r[1] - th - 3;
                        hit = true;
                    }
                }
                if (!hit) {
                    break;
                }
            }
            placed.add(new double[]{x, y, tw, th});
            Color c = switch (t.tone()) {
                case BAD -> Color.web("#DC2626");
                case WARN -> Color.web("#D97706");
                case IDLE -> Color.web("#6B7280");
                case INFO -> Color.web("#2563EB");
                default -> Color.web("#15803D");
            };
            if (y + th < q[1] - 2) {
                g.setStroke(c.deriveColor(0, 1, 1, 0.7));
                g.setLineWidth(1);
                g.strokeLine(q[0], y + th, q[0], q[1]);
            }
            g.setFill(isSel ? c : Color.web("#FFFFFF", 0.93));
            g.fillRoundRect(x, y, tw, th, 8, 8);
            g.setStroke(c);
            g.setLineWidth(isSel ? 2 : 1.2);
            g.strokeRoundRect(x, y, tw, th, 8, 8);
            g.setFill(isSel ? Color.WHITE : c.darker());
            g.setFont(f);
            g.setTextAlign(TextAlignment.CENTER);
            g.setTextBaseline(VPos.CENTER);
            g.fillText(t.text(), x + tw / 2, y + th / 2);
        }
    }

    /** 透视状态下在选中部件的测点位置画标记与读数（工况仿真值，颜色按门限分区）。 */
    private void spotLabels(GraphicsContext g, double w, double h, Part p, List<double[]> placed) {
        String dev = rigDevice(p.key());
        List<Object[]> sp = spots.get(p.key());
        if (dev == null || sp == null) {
            return;
        }
        Map<String, HeadingRig.Reading> byName = new HashMap<>();
        for (HeadingRig.Reading x : rig.readings(dev)) {
            byName.put(x.name(), x);
        }
        int i = 0;
        for (Object[] o : sp) {
            HeadingRig.Reading x = byName.get((String) o[0]);
            double[] a = (double[]) o[1];
            double[] q = proj(a[0], a[1], a[2]);
            if (x == null || q == null) {
                continue;
            }
            Color c = x.zone() == 2 ? Color.web("#DC2626") : x.zone() == 1 ? Color.web("#D97706") : Color.web("#0EA5E9");
            g.setFill(c.deriveColor(0, 1, 1, 0.25));
            g.fillOval(q[0] - 9, q[1] - 9, 18, 18);
            g.setFill(c);
            g.fillOval(q[0] - 4, q[1] - 4, 8, 8);
            String txt = x.name() + "  " + fmt(x.value()) + " " + x.unit();
            Font f = Font.font(null, FontWeight.BOLD, 12);
            double tw = textWidth(txt, f) + 20;
            double th = 24;
            double lx = q[0] + (i % 2 == 0 ? 26 : -26 - tw);
            double ly = q[1] - 40 - (i / 2) * 6;
            for (double[] r0 : placed) {
                if (lx < r0[0] + r0[2] && lx + tw > r0[0] && ly < r0[1] + r0[3] && ly + th > r0[1]) {
                    ly = r0[1] - th - 4;
                }
            }
            placed.add(new double[]{lx, ly, tw, th});
            g.setStroke(c);
            g.setLineWidth(1.4);
            g.strokeLine(q[0], q[1], i % 2 == 0 ? lx : lx + tw, ly + th / 2);
            g.setFill(Color.web("#0F172A", 0.86));
            g.fillRoundRect(lx, ly, tw, th, 8, 8);
            g.setStroke(c);
            g.strokeRoundRect(lx, ly, tw, th, 8, 8);
            g.setFill(Color.WHITE);
            g.setFont(f);
            g.setTextAlign(TextAlignment.CENTER);
            g.setTextBaseline(VPos.CENTER);
            g.fillText(txt, lx + tw / 2, ly + th / 2);
            i++;
        }
    }

    static String fmt(double v) {
        return Math.abs(v) >= 100 ? String.format("%.0f", v) : Math.abs(v) >= 10 ? String.format("%.1f", v) : String.format("%.2f", v);
    }

    private static double textWidth(String s, Font f) {
        Text t = new Text(s);
        t.setFont(f);
        return t.getLayoutBounds().getWidth();
    }

    /** 掘进工作面详图部件 → 工况模型中的设备名。 */
    static String rigDevice(String key) {
        return switch (key) {
            case "RH", "RH-CUT", "RH-PUMP", "RH-SPRAY", "RH-CH4", "FAN", "DUCT" -> key;
            default -> null;
        };
    }

    private Tag headingTag(Part p) {
        String k = p.key();
        String dev = rigDevice(k);
        int worst = OK;
        if (dev != null) {
            for (HeadingRig.Reading x : rig.readings(dev)) {
                worst = Math.max(worst, x.zone() == 2 ? BAD : x.zone() == 1 ? WARN : OK);
            }
        }
        switch (k) {
            case "RH" -> {
                return new Tag("掘进机 · " + rig.phase(), rig.running() ? worst : BAD);
            }
            case "RH-CUT" -> {
                List<HeadingRig.Reading> rs = rig.readings(k);
                return new Tag(String.format("截割电机 %.0f kW · 绕组 %.0f ℃", rs.get(0).value(), rs.get(2).value()), rig.running() ? worst : IDLE);
            }
            case "RH-PUMP" -> {
                return new Tag(String.format("液压系统 · 油温 %.0f ℃", rig.readings(k).get(3).value()), rig.running() ? worst : IDLE);
            }
            case "RH-SPRAY" -> {
                List<HeadingRig.Reading> rs = rig.readings(k);
                return rig.running() ? new Tag(String.format("喷雾 内 %.1f / 外 %.1f MPa", rs.get(0).value(), rs.get(1).value()), worst)
                        : new Tag("喷雾 · 停止", IDLE);
            }
            case "RH-CH4" -> {
                return new Tag(String.format("机载断电仪 %.2f%%", rig.readings(k).get(0).value()), worst);
            }
            case "FAN" -> {
                return rig.airflow() > 0 ? new Tag(String.format("局扇 · %.0f m³/min", rig.airflow()), worst) : new Tag("局扇 · 停止", BAD);
            }
            case "DUCT" -> {
                return rig.airflow() > 0 ? new Tag("风筒传感器 · 有风", OK) : new Tag("风筒传感器 · 无风", BAD);
            }
            case "H-T3", "H-T4" -> {
                String id = k.substring(2);
                JsonNode pt = points.get(id);
                if (pt == null) {
                    return new Tag(id + " · 无数据", IDLE);
                }
                int st = sensorState(id);
                String sx = pt.path("statusText").asText("正常");
                return new Tag(id + " " + valueText(pt) + (sx.equals("正常") ? "" : " · " + sx), st);
            }
            case "H-K2", "H-K3" -> {
                String id = k.substring(2);
                JsonNode rr = relays.get(id);
                if (rr == null) {
                    return new Tag(id + " · 无数据", IDLE);
                }
                boolean pw = rr.path("power").asBoolean(true);
                boolean feed = rr.path("feed").asBoolean(true);
                return pw != feed ? new Tag(id + " · 馈电异常", BAD) : new Tag(id + (pw ? " · 供电" : " · 断电"), pw ? OK : BAD);
            }
            case "H-JF1" -> {
                return rig.airflow() > 0 ? new Tag("JF1 · 运行", OK) : new Tag("JF1 · 停止", BAD);
            }
            default -> {
                return dist < 12 || k.equals(selected) ? new Tag(p.name(), IDLE) : null;
            }
        }
    }

    private Tag tag(Part p) {
        String k = p.key();
        if (p.scene().equals("heading")) {
            return headingTag(p);
        }
        switch (k) {
            case "HOST-A", "HOST-B" -> {
                JsonNode hst = k.equals("HOST-A") ? hostA : hostB;
                String n = k.equals("HOST-A") ? "主机 A" : "主机 B";
                if (hst == null) {
                    return new Tag(n + " · 离线", BAD);
                }
                return new Tag(n + (hst.path("active").asBoolean() ? " · 工作" : " · 热备"), hst.path("active").asBoolean() ? OK : INFO);
            }
            case "LINK-SVC" -> {
                long faults = links.values().stream().filter(l -> l.path("down").asBoolean() || l.path("frozen").asBoolean()
                        || l.path("latencyMs").asInt() > 0 || l.path("bandwidthBps").asLong() > 0 || l.path("pendingFaults").asInt() > 0).count();
                return links.isEmpty() ? new Tag("链路故障服务 · 未连接", IDLE)
                        : new Tag("链路故障服务 · " + (faults == 0 ? "无注入" : faults + " 条链路注入中"), faults == 0 ? OK : WARN);
            }
            case "WALL" -> {
                return new Tag("拼接大屏 · 区域态势", INFO);
            }
            case "CONSOLE" -> {
                return new Tag("测评控制台 · 172.22.17.20", INFO);
            }
            case "UPS", "AC", "SW-CORE", "GW-MODBUS", "ODF", "DESK1", "DESK2", "DESK3", "FIBER" -> {
                return overlay.equals("ledger") || !isNear(p) ? null : new Tag(p.name(), IDLE);
            }
            default -> {
            }
        }
        if (k.startsWith("ST")) {
            int region = Integer.parseInt(k.substring(2));
            if (overlay.equals("ledger")) {
                return ledgerTag("分站 " + mine.region(region).stationNo(), ledger.get("ST-" + mine.region(region).stationNo()));
            }
            boolean on = regionOnline(region);
            return new Tag("分站 " + mine.region(region).stationNo() + (on ? " · 在线" : " · 通信中断"), on ? OK : BAD);
        }
        if (k.startsWith("SW")) {
            int region = Integer.parseInt(k.substring(2));
            JsonNode l = links.get(region);
            if (l == null) {
                return new Tag("环网 · 无数据", IDLE);
            }
            if (l.path("down").asBoolean()) {
                return new Tag("环网 · 链路断开", BAD);
            }
            if (l.path("frozen").asBoolean()) {
                return new Tag("环网 · 链路冻结", BAD);
            }
            if (l.path("latencyMs").asInt() > 0) {
                return new Tag("环网 · 时延 " + l.path("latencyMs").asInt() + " ms", WARN);
            }
            return new Tag("环网 · 正常", OK);
        }
        if (k.startsWith("PS")) {
            return isNear(p) ? new Tag("本安电源", IDLE) : null;
        }
        if (k.startsWith("REL")) {
            String id = k.substring(3);
            if (overlay.equals("ledger")) {
                return ledgerTag(id, ledger.get(id));
            }
            JsonNode r = relays.get(id);
            if (r == null) {
                return new Tag(id + " · 无数据", IDLE);
            }
            boolean pw = r.path("power").asBoolean(true);
            boolean feed = r.path("feed").asBoolean(true);
            if (pw != feed) {
                return new Tag(id + " · 馈电异常", BAD);
            }
            return new Tag(id + (pw ? " · 供电" : " · 断电"), pw ? OK : BAD);
        }
        if (k.startsWith("SEN")) {
            String id = k.substring(3);
            if (overlay.equals("ledger")) {
                return ledgerTag(id, ledger.get(id));
            }
            JsonNode pt = points.get(id);
            if (pt == null) {
                return new Tag(id + " · 无数据", IDLE);
            }
            int st = sensorState(id);
            String v = valueText(pt);
            String s = pt.path("statusText").asText("正常");
            return new Tag(id + " " + v + (s.equals("正常") ? "" : " · " + s), st == IDLE ? IDLE : st);
        }
        if (k.startsWith("FAN")) {
            return new Tag("局扇 · " + (fanColor() == 0x2F855A ? "运行" : "停止"), fanColor() == 0x2F855A ? OK : BAD);
        }
        return null;
    }

    private boolean isNear(Part p) {
        return dist < 16;
    }

    private Tag ledgerTag(String name, JsonNode l) {
        if (l == null) {
            return new Tag(name + " · 未建台账", IDLE);
        }
        String lv = l.path("level").asText();
        long hours = l.path("hoursLeft").asLong();
        String when = hours < 0 ? "超期 " + Math.round(-hours / 24.0) + " 天" : Math.round(hours / 24.0) + " 天后到期";
        if (lv.contains("8h")) {
            return new Tag(name + " · 对照超差，8 h 内须调校", BAD);
        }
        return new Tag(name + " · 调校" + when, lv.contains("超期") ? BAD : lv.contains("即将") || hours < 72 ? WARN : OK);
    }

    static String valueText(JsonNode p) {
        double v = p.path("value").asDouble(Double.NaN);
        if (Double.isNaN(v)) {
            return "—";
        }
        if ("局部通风机开停".equals(p.path("kind").asText())) {
            return v >= 0.5 ? "运行" : "停止";
        }
        String unit = p.path("unit").asText();
        return (Math.abs(v) >= 10 ? String.format("%.1f", v) : String.format("%.2f", v)) + (unit.isEmpty() ? "" : " " + unit);
    }

    @Override
    protected void layoutChildren() {
        canvas.setWidth(getWidth());
        canvas.setHeight(getHeight());
        dirty = true;
    }
}
