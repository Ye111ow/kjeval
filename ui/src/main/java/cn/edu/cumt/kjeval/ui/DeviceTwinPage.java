package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.eval.harness.ApiClient;
import cn.edu.cumt.kjeval.eval.twin.FaultCatalog;
import cn.edu.cumt.kjeval.eval.twin.FaultDetector;
import cn.edu.cumt.kjeval.eval.twin.HeadingRig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.RelayConfig;
import cn.edu.cumt.kjeval.kj.model.Thresholds;
import com.fasterxml.jackson.databind.JsonNode;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.TextField;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 设备三维孪生页：上方为运行指标卡，左侧为场景与设备树，中间为三维场景，右侧为所选设备的诊断与运维信息，下方可按检测报告回放工况。
 * 诊断信息只取自中心站实时数据、链路故障服务、设备台账与故障目录判定，不做推测。
 */
final class DeviceTwinPage implements Page {
    private final AppContext ctx;
    private final Supplier<Path> reportPath;
    private final DeviceTwinView view;
    private final FaultCatalog catalog = FaultCatalog.load();
    private final FaultDetector detector;

    private final Label kHost = new Label("—");
    private final Label kComm = new Label("—");
    private final Label kLedger = new Label("—");
    private final Label kFault = new Label("—");
    private final Label dTitle = Ui.label("未选择设备", "card-title");
    private final Label dSub = Ui.label("在左侧设备树或三维场景中点击设备", "card-sub");
    private final HBox dPills = new HBox(6);
    private final GridPane dGrid = new GridPane();
    private final TrendChart trend = new TrendChart();
    private final Label trendHead = Ui.label("", "card-sub");
    private final VBox dAdvice = new VBox(6);
    private final Map<String, TreeItem<String>> treeItems = new HashMap<>();
    private final Map<TreeItem<String>, String> keyOf = new HashMap<>();
    private TreeView<String> tree;
    private HBox overlaySeg;
    private final ComboBox<String> replayItem = new ComboBox<>();
    private final Label replayInfo = Ui.label("选择测评项并播放，场景按检测报告的测试记录逐步变化", "card-sub");
    private final Slider replaySlider = new Slider(0, 1, 0);
    private List<TestReplay.Step> replay;
    private int replayIndex = -1;
    private Timeline timer;

    private JsonNode regions;
    private JsonNode links;
    private JsonNode ledgerItems;
    private JsonNode statusA;
    private JsonNode statusB;
    private List<FaultDetector.Hit> hits = List.of();

    DeviceTwinPage(AppContext ctx, Supplier<Path> reportPath) {
        this.ctx = ctx;
        this.reportPath = reportPath;
        this.view = new DeviceTwinView(ctx.mine);
        this.detector = new FaultDetector(catalog, ctx.mine);
        view.setOnSelect(this::showDetail);
    }

    @Override
    public VBox view() {
        HBox kpis = new HBox(14,
                Ui.stat("fth-server", Ui.Tone.GREEN, kHost, ""),
                Ui.stat("fth-radio", Ui.Tone.BLUE, kComm, ""),
                Ui.stat("fth-clipboard", Ui.Tone.AMBER, kLedger, ""),
                Ui.stat("fth-alert-triangle", Ui.Tone.RED, kFault, ""));
        kpiSubs = new Label[4];
        for (int i = 0; i < 4; i++) {
            VBox texts = (VBox) ((HBox) kpis.getChildren().get(i)).getChildren().get(1);
            kpiSubs[i] = (Label) texts.getChildren().get(1);
        }
        kpiSubs[0].setText("中心站主机");
        kpiSubs[1].setText("分站在线");
        kpiSubs[2].setText("调校超期");
        kpiSubs[3].setText("当前故障");

        // 左：场景与设备树
        TreeItem<String> root = new TreeItem<>("全部设备");
        TreeItem<String> center = node(root, "地面监控中心", "@center");
        TreeItem<String> hall = node(center, "调度大厅", "@hall");
        node(hall, "拼接大屏", "WALL");
        node(hall, "调度台 1", "DESK1");
        node(hall, "调度台 2", "DESK2");
        node(hall, "安全监控值班台", "DESK3");
        node(hall, "测评控制台 172.22.17.20", "CONSOLE");
        TreeItem<String> room = node(center, "机房", "@room");
        node(room, "中心站主机 A 172.22.17.10", "HOST-A");
        node(room, "中心站主机 B 172.22.17.11", "HOST-B");
        node(room, "核心交换机", "SW-CORE");
        node(room, "链路故障服务 172.22.17.31", "LINK-SVC");
        node(room, "Modbus 网关 172.22.17.33", "GW-MODBUS");
        node(room, "光纤配线架", "ODF");
        node(room, "UPS 不间断电源", "UPS");
        node(room, "精密空调", "AC");
        TreeItem<String> hd = node(root, "12302 掘进工作面（设备详图）", "@heading");
        TreeItem<String> rh = node(hd, "悬臂式掘进机 EBZ160", "RH");
        node(rh, "截割部（截割电机 160 kW）", "RH-CUT");
        node(rh, "液压系统（油泵电机 90 kW）", "RH-PUMP");
        node(rh, "内外喷雾", "RH-SPRAY");
        node(rh, "机载甲烷断电仪", "RH-CH4");
        node(rh, "铲板部（星轮）", "RH-SHOVEL");
        node(rh, "第一运输机", "RH-CONV");
        node(rh, "行走部（履带）", "RH-TRACK");
        node(rh, "电气控制箱", "RH-ELEC");
        node(hd, "桥式转载机", "BRIDGE");
        node(hd, "带式输送机（机尾段）", "BELT");
        node(hd, "风筒与风筒传感器", "DUCT");
        node(hd, "迎头甲烷 T3", "H-T3");
        node(hd, "回风流甲烷 T4", "H-T4");
        TreeItem<String> mouth = node(hd, "巷道口与进风大巷", "@heading-mouth");
        node(mouth, "压入式对旋局部通风机 FBD No6.3/2×15", "FAN");
        node(mouth, "局扇开停传感器 JF1", "H-JF1");
        node(mouth, "掘进工作面动力开关 K2", "H-K2");
        node(mouth, "局扇开关 K3", "H-K3");
        hd.setExpanded(true);
        rh.setExpanded(true);
        for (RegionConfig r : ctx.mine.regions()) {
            TreeItem<String> reg = node(root, "区域 " + r.id() + " " + r.name(), "@region" + r.id());
            node(reg, "分站 " + r.stationNo(), "ST" + r.id());
            node(reg, "环网交换机", "SW" + r.id());
            node(reg, "隔爆兼本安电源", "PS" + r.id());
            for (RelayConfig k : r.relays()) {
                node(reg, k.id() + " " + k.name(), "REL" + k.id());
            }
            for (PointConfig p : r.points()) {
                if (DeviceTwinView.monitored(p)) {
                    node(reg, p.id() + " " + p.name(), "SEN" + p.id());
                }
            }
            if (r.windLock() != null) {
                node(reg, "局部通风机", "FAN" + r.id());
            }
        }
        root.setExpanded(true);
        center.setExpanded(true);
        tree = new TreeView<>(root);
        tree.setShowRoot(false);
        tree.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> {
            String k = b == null ? null : keyOf.get(b);
            if (k == null) {
                return;
            }
            if (k.startsWith("@")) {
                view.view(k.substring(1));
                view.select(null);
                showDetail(null);
            } else {
                Map<String, DeviceTwinView.Part> ps = view.parts();
                DeviceTwinView.Part p = ps.get(k);
                if (p != null) {
                    view.focus(k);
                    showDetail(k);
                }
            }
        });
        TextField search = new TextField();
        search.setPromptText("搜索设备或测点编号");
        search.setOnAction(e -> {
            String q = search.getText().trim();
            for (Map.Entry<String, TreeItem<String>> en : treeItems.entrySet()) {
                if (!q.isEmpty() && (en.getKey().contains(q) || en.getValue().getValue().contains(q))) {
                    TreeItem<String> t = en.getValue();
                    for (TreeItem<String> pa = t.getParent(); pa != null; pa = pa.getParent()) {
                        pa.setExpanded(true);
                    }
                    tree.getSelectionModel().select(t);
                    tree.scrollTo(tree.getRow(t));
                    return;
                }
            }
            ctx.toast.setText("没有找到：" + q);
        });
        VBox left = Ui.card(null, null, Ui.cardHead("场景与设备", "按位置分组，点击定位"), search, tree);
        VBox.setVgrow(tree, Priority.ALWAYS);
        left.setPrefWidth(240);
        left.setMinWidth(230);

        // 中：三维场景
        HBox views = new HBox(6);
        for (String[] v : new String[][]{{"heading", "掘进工作面"}, {"heading-mouth", "巷道口与局扇"}, {"center", "监控中心"}, {"room", "机房"}, {"region18", "区域 18"},
                {"region19", "区域 19"}, {"region20", "区域 20"}}) {
            Button b = new Button(v[1]);
            b.getStyleClass().add("btn-small");
            b.setMinWidth(Region.USE_PREF_SIZE);
            b.setOnAction(e -> {
                view.view(v[0]);
                view.select(null);
                showDetail(null);
            });
            views.getChildren().add(b);
        }
        overlaySeg = Ui.segmented(List.of("运行状态", "调校到期", "通信质量"), i -> view.setOverlay(i == 1 ? "ledger" : i == 2 ? "comm" : "state"));
        HBox tools = new HBox(10, views);
        tools.setAlignment(Pos.CENTER_LEFT);
        CheckBox xr = new CheckBox("选中设备时周围设备透明");
        xr.setSelected(true);
        xr.selectedProperty().addListener((o, a, b) -> view.setXray(b));
        HBox tools2 = new HBox(10, Ui.label("叠加显示", "hint"), overlaySeg, Ui.grow(), xr);
        tools2.setAlignment(Pos.CENTER_LEFT);
        Button play = new Button("播放工况");
        play.getStyleClass().add("btn-primary");
        play.setOnAction(e -> startReplay(replayItem.getValue()));
        Button stop = new Button("结束");
        stop.setOnAction(e -> stopReplay());
        replayItem.getItems().setAll("E1 甲烷超限就地断电", "E2 链路中断时就地断电", "E7 甲烷风电闭锁", "E8 传感器故障闭锁", "E9 馈电异常判定");
        replayItem.setValue("E2 链路中断时就地断电");
        replaySlider.setMajorTickUnit(1);
        replaySlider.setSnapToTicks(true);
        replaySlider.valueProperty().addListener((o, a, b) -> {
            if (replay != null && replaySlider.isValueChanging()) {
                stopTimer();
                showStep((int) Math.round(b.doubleValue()));
            }
        });
        HBox.setHgrow(replaySlider, Priority.ALWAYS);
        HBox rbar = new HBox(10, replayItem, play, stop, replaySlider);
        rbar.setAlignment(Pos.CENTER_LEFT);
        VBox mid = Ui.card(null, null, Ui.cardHead("三维孪生", "左键旋转、右键或 Shift 拖动平移、滚轮缩放、单击设备查看详情；设备外形参照矿用产品实物，布置为示意"),
                tools, tools2, view, rbar, replayInfo);
        VBox.setVgrow(view, Priority.ALWAYS);
        HBox.setHgrow(mid, Priority.ALWAYS);
        mid.setMinWidth(0);

        // 右：诊断与运维
        dGrid.setHgap(10);
        dGrid.setVgap(5);
        trend.setMinSize(200, 150);
        trend.setPrefHeight(170);
        dAdvice.setFillWidth(true);
        VBox detail = new VBox(10, dTitle, dSub, dPills, dGrid, trendHead, trend, Ui.label("处置与依据", "card-title"), dAdvice);
        detail.setPadding(new Insets(0, 4, 0, 0));
        ScrollPane sp = new ScrollPane(detail);
        sp.setFitToWidth(true);
        VBox right = Ui.card(null, null, Ui.cardHead("诊断与运维", "实时数据、链路状态、设备台账与故障目录"), sp);
        VBox.setVgrow(sp, Priority.ALWAYS);
        right.setPrefWidth(340);
        right.setMinWidth(330);

        HBox body = new HBox(16, left, mid, right);
        VBox.setVgrow(body, Priority.ALWAYS);
        VBox all = new VBox(16, kpis, body);
        VBox.setVgrow(body, Priority.ALWAYS);
        showDetail(null);
        Timeline live = new Timeline(new KeyFrame(javafx.util.Duration.seconds(1), e -> {
            String k = view.selected();
            if (k != null && DeviceTwinView.rigDevice(k) != null) {
                updateGauges(k);
            }
        }));
        live.setCycleCount(Animation.INDEFINITE);
        live.play();
        return AppShell.page(Ui.pageHeader("设备三维孪生", "地面监控中心（调度大厅、机房）与井下各区域的监控设备，状态、台账与故障随实时数据变化"), all);
    }

    private TreeItem<String> node(TreeItem<String> parent, String label, String key) {
        TreeItem<String> t = new TreeItem<>(label);
        parent.getChildren().add(t);
        treeItems.put(key, t);
        keyOf.put(t, key);
        return t;
    }

    // ------------------------------------------------------------------ 截图与演示

    void focusView(String name) {
        view.view(name);
    }

    void overlay(int i) {
        Ui.selectSegment(overlaySeg, i);
    }

    void selectDevice(String key) {
        TreeItem<String> t = treeItems.get(key);
        if (t != null) {
            for (TreeItem<String> pa = t.getParent(); pa != null; pa = pa.getParent()) {
                pa.setExpanded(true);
            }
            tree.getSelectionModel().select(t);
        }
    }

    // ------------------------------------------------------------------ 数据

    @Override
    public void onData(LiveData d) {
        statusA = d.statusA() == null ? null : d.statusA().header();
        statusB = d.statusB() == null ? null : d.statusB().header();
        view.setHosts(statusA, statusB);
        if (replay != null) {
            return;
        }
        regions = d.regions();
        view.setRegions(regions);
        apply();
    }

    @Override
    public void refresh() {
        ctx.api.run(() -> {
            Packet l = ctx.api.link().tryCall(Packet.of("STATUS"));
            ApiClient act = ctx.api.active();
            Packet dv = act == null ? null : act.tryCall(Packet.of("DEVICES"));
            Packet kb = act == null ? null : act.tryCall(Packet.of("KB_ALERTS"));
            return new Packet[]{l, dv, kb};
        }, p -> {
            if (p[1] != null && p[1].isOk()) {
                ledgerItems = p[1].node("items");
                view.setLedger(ledgerItems);
            }
            if (replay == null) {
                links = p[0] == null ? null : p[0].node("links");
                view.setLinks(links);
                kb = p[2] == null ? null : p[2].node("items");
                apply();
            }
            if (view.selected() != null) {
                showDetail(view.selected());
            }
        });
    }

    private JsonNode kb;
    private Label[] kpiSubs;

    private void sub(int i, String s) {
        if (kpiSubs != null) {
            kpiSubs[i].setText(s);
        }
    }

    private void apply() {
        boolean aUp = statusA != null;
        boolean bUp = statusB != null;
        hits = detector.detect(new FaultDetector.Input(regions, links, kb, aUp, bUp));
        view.setHits(hits);
        kpis();
    }

    private void kpis() {
        JsonNode act = statusA != null && statusA.path("active").asBoolean() ? statusA : statusB != null && statusB.path("active").asBoolean() ? statusB : null;
        kHost.setText(act == null ? "无工作主机" : "主机 " + act.path("role").asText());
        JsonNode other = act == statusA ? statusB : statusA;
        sub(0, act == null ? "中心站主机均不可达" : "工作主机 · 巡检 " + act.path("pollMs").asLong() / 1000.0 + " s · 热备" + (other == null ? "离线" : "在线"));
        int on = 0;
        int total = 0;
        if (regions != null) {
            for (JsonNode r : regions) {
                total++;
                on += r.path("online").asBoolean() ? 1 : 0;
            }
        }
        int linkFaults = 0;
        if (links != null) {
            for (JsonNode l : links) {
                if (l.path("down").asBoolean() || l.path("frozen").asBoolean() || l.path("latencyMs").asInt() > 0 || l.path("bandwidthBps").asLong() > 0
                        || l.path("pendingFaults").asInt() > 0) {
                    linkFaults++;
                }
            }
        }
        kComm.setText(on + "/" + total);
        sub(1, "分站在线 · 链路注入故障 " + linkFaults + " 条");
        int over = 0;
        int soon = 0;
        int n = 0;
        if (ledgerItems != null) {
            for (JsonNode x : ledgerItems) {
                if (!"在用".equals(x.path("state").asText())) {
                    continue;
                }
                n++;
                String lv = x.path("level").asText();
                if (lv.contains("超期") || lv.contains("8h")) {
                    over++;
                } else if (lv.contains("即将") || x.path("hoursLeft").asLong() < 72) {
                    soon++;
                }
            }
        }
        kLedger.setText(n == 0 ? "—" : over + " 台");
        sub(2, "调校超期 · 3 天内到期 " + soon + " 台 · 在用 " + n + " 台");
        long crit = hits.stream().filter(h -> h.fault().level().equals("critical")).count();
        kFault.setText(hits.size() + " 处");
        sub(3, "当前故障 · 严重 " + crit + " 处（故障目录判定）");
    }

    // ------------------------------------------------------------------ 设备详情

    private void showDetail(String key) {
        dGrid.getChildren().clear();
        dPills.getChildren().clear();
        dAdvice.getChildren().clear();
        trend.setVisible(false);
        trend.setManaged(false);
        trendHead.setText("");
        if (key == null) {
            dTitle.setText("未选择设备");
            dSub.setText("在左侧设备树或三维场景中点击设备，查看实时状态、台账与处置依据。");
            dAdvice.getChildren().add(Ui.label("—", "hint"));
            return;
        }
        DeviceTwinView.Part part = view.parts().get(key);
        dTitle.setText(part == null ? key : part.name());
        if (part != null && part.scene().equals("heading")) {
            headingDetail(key);
            return;
        }
        List<String[]> rows = new ArrayList<>();
        String target = key;
        if (key.startsWith("SEN")) {
            String id = key.substring(3);
            target = id;
            PointConfig pc = pointConfig(id);
            JsonNode pt = view.point(id);
            dSub.setText(pc == null ? "" : pc.kind().label() + "传感器 · " + pc.location());
            rows.add(new String[]{"测点编号", id});
            rows.add(new String[]{"当前值", pt == null ? "—" : DeviceTwinView.valueText(pt)});
            rows.add(new String[]{"状态", pt == null ? "—" : pt.path("statusText").asText()});
            if (pc != null && pc.thresholds() != null) {
                Thresholds t = pc.thresholds();
                rows.add(new String[]{"报警 / 断电 / 复电", t.alarm() + " / " + (t.cut() == null ? "—" : t.cut()) + " / " + (t.restore() == null ? "—" : t.restore())});
                rows.add(new String[]{"门限依据", t.basis()});
                rows.add(new String[]{"关联断电器", pc.cutRelays().isEmpty() ? "—" : String.join("、", pc.cutRelays())});
            }
            rows.add(new String[]{"数据来源", pc == null ? "—" : pc.source()});
            pill(pt == null ? "无数据" : pt.path("statusText").asText(), pt == null ? Ui.Tone.GRAY : "正常".equals(pt.path("statusText").asText()) ? Ui.Tone.GREEN : Ui.Tone.RED);
            loadTrend(id, pc);
        } else if (key.startsWith("REL")) {
            String id = key.substring(3);
            target = id;
            JsonNode r = view.relay(id);
            dSub.setText("断电控制器与馈电传感器");
            boolean pw = r == null || r.path("power").asBoolean(true);
            boolean feed = r == null || r.path("feed").asBoolean(true);
            rows.add(new String[]{"输出", r == null ? "—" : pw ? "供电" : "断电"});
            rows.add(new String[]{"馈电", r == null ? "—" : feed ? "有电" : "无电"});
            rows.add(new String[]{"局扇闭锁", r == null ? "—" : r.path("fanLocked").asBoolean() ? "已闭锁" : "未闭锁"});
            List<String> src = new ArrayList<>();
            for (RegionConfig rc : ctx.mine.regions()) {
                for (PointConfig p : rc.points()) {
                    if (p.cutRelays().contains(id)) {
                        src.add(p.id());
                    }
                }
            }
            rows.add(new String[]{"控制它的测点", src.isEmpty() ? "—" : String.join("、", src)});
            pill(pw ? "供电" : "断电", pw ? Ui.Tone.GREEN : Ui.Tone.RED);
            if (pw != feed) {
                pill("馈电异常", Ui.Tone.RED);
            }
        } else if (key.startsWith("ST")) {
            int region = Integer.parseInt(key.substring(2));
            RegionConfig rc = ctx.mine.region(region);
            JsonNode s = view.stationStat(region);
            boolean on = view.regionOnline(region);
            dSub.setText("矿用本安型监控分站 · " + rc.name());
            target = "ST";
            rows.add(new String[]{"地址", ctx.mine.topology().stationHost(region) + ":" + ctx.mine.topology().stationDataPort(region)});
            rows.add(new String[]{"通信", on ? "在线" : "中断"});
            if (s != null) {
                rows.add(new String[]{"已收采样序号", s.path("lastSeq").asText()});
                rows.add(new String[]{"轮询 / 失败", s.path("polls").asText() + " / " + s.path("failures").asText()});
                rows.add(new String[]{"坏帧 / 重同步", s.path("badFrames").asText() + " / " + s.path("resynced").asText()});
                rows.add(new String[]{"对时残差", s.path("clockResidualMs").asText() + " ms"});
            }
            pill(on ? "在线" : "通信中断", on ? Ui.Tone.GREEN : Ui.Tone.RED);
        } else if (key.startsWith("SW") && !key.equals("SW-CORE")) {
            int region = Integer.parseInt(key.substring(2));
            JsonNode l = view.link(region);
            dSub.setText("井下环网交换机与区域链路（经链路故障服务）");
            target = "LINK";
            rows.add(new String[]{"链路代理", ctx.mine.topology().linkHost(region) + ":" + ctx.mine.topology().linkPort(region)});
            if (l != null) {
                rows.add(new String[]{"断开 / 冻结", (l.path("down").asBoolean() ? "是" : "否") + " / " + (l.path("frozen").asBoolean() ? "是" : "否")});
                rows.add(new String[]{"时延 / 抖动", l.path("latencyMs").asText() + " / " + l.path("jitterMs").asText() + " ms"});
                rows.add(new String[]{"限速", l.path("bandwidthBps").asLong() == 0 ? "不限" : l.path("bandwidthBps").asText() + " bit/s"});
                rows.add(new String[]{"待注入报文故障", l.path("pendingFaults").asText()});
            }
        } else if (key.equals("HOST-A") || key.equals("HOST-B")) {
            char role = key.charAt(5);
            JsonNode h = view.host(role);
            dSub.setText("地面中心站主机（双机热备）");
            target = role == 'A' ? "A" : "B";
            rows.add(new String[]{"地址", ctx.mine.topology().centerHost(role) + ":" + ctx.mine.topology().centerApiPort(role)});
            rows.add(new String[]{"状态", h == null ? "离线" : h.path("active").asBoolean() ? "工作" : "热备"});
            if (h != null) {
                rows.add(new String[]{"巡检周期", h.path("pollMs").asText() + " ms"});
                rows.add(new String[]{"轮询方式", "parallel".equals(h.path("bus").asText()) ? "以太网并行" : "串行总线"});
            }
            pill(h == null ? "离线" : h.path("active").asBoolean() ? "工作" : "热备", h == null ? Ui.Tone.RED : Ui.Tone.GREEN);
        } else if (key.equals("LINK-SVC")) {
            dSub.setText("链路故障服务进程（含各区域故障注入代理）");
            rows.add(new String[]{"控制接口", "172.22.17.31:7300（dev：127.0.0.1:7300）"});
        } else if (key.equals("CONSOLE")) {
            dSub.setText("测评控制台：桌面端与测评引擎在同一进程内运行，出站源地址 172.22.17.20");
        } else if (key.startsWith("FAN")) {
            JsonNode f = view.point("JF1");
            dSub.setText("局部通风机（开停由 JF1 测量，受 K3 控制）");
            rows.add(new String[]{"运行", f == null ? "—" : f.path("value").asDouble(1) >= 0.5 ? "运行" : "停止"});
            target = "JF1";
        } else {
            dSub.setText("本设备不在监测范围内，只作场景布置。");
        }
        JsonNode lg = view.ledgerOf(key.startsWith("ST") ? "ST-" + ctx.mine.region(Integer.parseInt(key.substring(2))).stationNo()
                : key.startsWith("SEN") || key.startsWith("REL") ? key.substring(3) : key);
        if (lg != null) {
            rows.add(new String[]{"台账编号", lg.path("id").asText()});
            rows.add(new String[]{"型号 / 厂家", lg.path("model").asText() + " / " + lg.path("vendor").asText()});
            rows.add(new String[]{"煤安标志", lg.path("safetyCert").asText()});
            rows.add(new String[]{"上次调校", lg.path("lastCalibrated").asText()});
            rows.add(new String[]{"下次到期", lg.path("due").asText() + "（" + lg.path("level").asText() + "）"});
            rows.add(new String[]{"周期依据", lg.path("periodDays").asText() + " 天，" + lg.path("periodBasis").asText()});
            String lv = lg.path("level").asText();
            pill(lv.contains("8h") ? "对照超差，8 h 内须调校" : "调校" + lv, lv.contains("超期") || lv.contains("8h") ? Ui.Tone.RED : lv.contains("即将") ? Ui.Tone.AMBER : Ui.Tone.GREEN);
        }
        int row = 0;
        for (String[] r : rows) {
            Label k = Ui.label(r[0], "hint");
            k.setMinWidth(96);
            Label v = Ui.label(r[1], "tile-who");
            v.setWrapText(true);
            dGrid.add(k, 0, row);
            dGrid.add(v, 1, row);
            row++;
        }
        List<FaultDetector.Hit> hs = new ArrayList<>();
        for (FaultDetector.Hit h : hits) {
            boolean match = h.target().equals(target) || (key.startsWith("ST") && h.target().equals("ST") && ("ST" + h.region()).equals(key))
                    || (key.startsWith("SW") && h.target().equals("LINK") && ("SW" + h.region()).equals(key))
                    || ((key.equals("HOST-A") || key.equals("HOST-B")) && h.target().equals(target));
            if (match) {
                hs.add(h);
            }
        }
        if (hs.isEmpty()) {
            dAdvice.getChildren().add(Ui.label("当前没有判出与该设备相关的故障。", "hint"));
        }
        for (FaultDetector.Hit h : hs) {
            Label t = Ui.label(h.fault().id() + " " + h.fault().name() + "：" + h.evidence(), "tile-who");
            t.setWrapText(true);
            Label a = Ui.label("处置：" + h.fault().action(), "hint");
            a.setWrapText(true);
            Label b = Ui.label("依据：" + h.fault().basis(), "hint");
            b.setWrapText(true);
            VBox box = new VBox(3, t, a, b);
            box.getStyleClass().add("ticker-row");
            box.setStyle(h.fault().level().equals("critical") ? "-fx-background-color: #FEF2F2; -fx-border-color: #FECACA; -fx-border-radius: 10;"
                    : "-fx-background-color: #FFFBEB; -fx-border-color: #FDE68A; -fx-border-radius: 10;");
            dAdvice.getChildren().add(box);
        }
    }

    // ------------------------------------------------------------------ 掘进工作面设备

    private final VBox gauges = new VBox(8);
    private final Map<String, Object[]> gaugeRows = new HashMap<>();

    private static final Map<String, String[]> SPEC = Map.ofEntries(
            Map.entry("RH", new String[]{"悬臂式掘进机，按 EBZ160 公开参数建模", "机长 10.1 m，履带宽 2.4 m，铲板宽 3.0 m，机身高 1.6 m，整机约 48 t；1140 V 供电，受 K2 控制（断电范围为掘进巷道内全部非本质安全型电气设备，AQ 1029 表 1）"}),
            Map.entry("RH-CUT", new String[]{"截割电机 160 kW，截割头 46 r/min，伸缩 550 mm", "截割头为锥形，3 头螺旋布置截齿；电机机壳带散热筋"}),
            Map.entry("RH-PUMP", new String[]{"油泵电机 90 kW，驱动行走、升降、回转与伸缩油缸", "液压油温门限无对应标准条款，按平台设定"}),
            Map.entry("RH-SPRAY", new String[]{"截割头周围外喷雾喷嘴与内喷雾供水", "《煤矿安全规程》第 142 条：内喷雾不小于 2 MPa，外喷雾不小于 4 MPa"}),
            Map.entry("RH-CH4", new String[]{"机载式甲烷断电仪（AQ 1029 第 6.3.4 条）", "报警 1.0%、断电 1.5%、复电 <1.0%，断电范围为掘进机电源（AQ 1029 表 1）；被测系统未接入该仪器，读数取迎头 T3"}),
            Map.entry("RH-SHOVEL", new String[]{"铲板宽 3.0 m，两只星轮装载", "结构部件，无监测量"}),
            Map.entry("RH-CONV", new String[]{"第一运输机：刮板链从铲板穿过本体卸到桥式转载机", "结构部件，无监测量"}),
            Map.entry("RH-TRACK", new String[]{"履带行走部：驱动轮、导向轮、链轨节", "结构部件，无监测量"}),
            Map.entry("RH-ELEC", new String[]{"隔爆兼本安型电气控制箱", "非操作侧装紧急停止按钮，前照明灯与尾灯（规程第 142 条）"}),
            Map.entry("BRIDGE", new String[]{"桥式转载机：搭接在带式输送机机尾上方，行走轮骑在输送机机架上", "后配套设备启动前须开启照明、发出开机信号（规程第 143 条）"}),
            Map.entry("BELT", new String[]{"带式输送机机尾段，槽形托辊 35°，B=800", "未接入监控，只作布置"}),
            Map.entry("FAN", new String[]{"压入式对旋局部通风机 FBD No6.3/2×15，2900 r/min", "装在进风大巷、距巷道口 12 m（规程第 183 条：不小于 10 m）；特性 237～410 m³/min 对应 4775～400 Pa；开停由 JF1 测量（AQ 1029 第 7.9 条）"}),
            Map.entry("DUCT", new String[]{"抗静电阻燃风筒 Φ800，末端装风筒传感器（AQ 1029 第 7.11 条）", "风筒口到迎头距离按作业规程规定（规程第 183 条），图中为 5 m"}));

    private void headingDetail(String key) {
        String[] spec = SPEC.get(key);
        String dev = DeviceTwinView.rigDevice(key);
        if (key.startsWith("H-")) {
            String id = key.substring(2);
            if (id.startsWith("T") || id.equals("JF1")) {
                showDetail("SEN" + id);
            } else {
                showDetail("REL" + id);
            }
            dTitle.setText(view.parts().get(key).name());
            return;
        }
        dSub.setText(spec == null ? "" : spec[0]);
        if (spec != null) {
            Label l = Ui.label(spec[1], "hint");
            l.setWrapText(true);
            dGrid.add(l, 0, 0, 2, 1);
        }
        if (dev == null) {
            dAdvice.getChildren().add(Ui.label("本部件无传感器测点。", "hint"));
            return;
        }
        HeadingRig rig = view.rig();
        if (dev.equals("FAN") || dev.equals("DUCT")) {
            pill(rig.airflow() > 0 ? "运行" : "停止", rig.airflow() > 0 ? Ui.Tone.GREEN : Ui.Tone.RED);
        } else {
            pill(rig.running() ? "运行 · " + rig.phase() : rig.phase(), rig.running() ? Ui.Tone.GREEN : Ui.Tone.RED);
        }
        pill("工况仿真值", Ui.Tone.GRAY);
        gauges.getChildren().clear();
        gaugeRows.clear();
        for (HeadingRig.Reading x : rig.readings(dev)) {
            Label name = Ui.label(x.name(), "hint");
            name.setMinWidth(104);
            Label val = Ui.label("", "tile-who");
            val.setMinWidth(92);
            Canvas bar = new Canvas(110, 12);
            HBox row = new HBox(8, name, val, bar);
            row.setAlignment(Pos.CENTER_LEFT);
            VBox cell = new VBox(2, row);
            if (x.limit() != null) {
                Label b = Ui.label(x.limit().basis(), "hint");
                b.setWrapText(true);
                b.setStyle("-fx-font-size: 11px;");
                b.setMaxWidth(300);
                cell.getChildren().add(b);
            }
            gauges.getChildren().add(cell);
            gaugeRows.put(x.name(), new Object[]{val, bar});
        }
        dGrid.add(gauges, 0, 1, 2, 1);
        updateGauges(key);
        Label note = Ui.label("温度、电流、振动、喷雾压力为工况仿真：按公开产品参数与物理关系计算（电流 I = P / (√3·U·cosφ·η)，绕组一阶热模型，风机特性与风筒阻力求工况点），"
                + "供电与局扇状态取自被测系统（K2、JF1），被测系统未采集这些量。", "hint");
        note.setWrapText(true);
        dAdvice.getChildren().add(note);
    }

    private void updateGauges(String key) {
        String dev = DeviceTwinView.rigDevice(key);
        if (dev == null || gaugeRows.isEmpty()) {
            return;
        }
        for (HeadingRig.Reading x : view.rig().readings(dev)) {
            Object[] o = gaugeRows.get(x.name());
            if (o == null) {
                continue;
            }
            Label val = (Label) o[0];
            val.setText(DeviceTwinView.fmt(x.value()) + " " + x.unit());
            val.setStyle(x.zone() == 2 ? "-fx-text-fill: #DC2626;" : x.zone() == 1 ? "-fx-text-fill: #D97706;" : "");
            Canvas bar = (Canvas) o[1];
            GraphicsContext g = bar.getGraphicsContext2D();
            double w = bar.getWidth();
            g.clearRect(0, 0, w, 12);
            g.setFill(Color.web("#E5E7EB"));
            g.fillRoundRect(0, 3, w, 6, 6, 6);
            double f = Math.max(0, Math.min(1, x.value() / x.max()));
            g.setFill(Color.web(x.zone() == 2 ? "#DC2626" : x.zone() == 1 ? "#F59E0B" : "#16A34A"));
            g.fillRoundRect(0, 3, w * f, 6, 6, 6);
            if (x.limit() != null) {
                for (double m : new double[]{x.limit().warn(), x.limit().alarm()}) {
                    double mx = w * Math.min(1, m / x.max());
                    g.setFill(Color.web(m == x.limit().alarm() ? "#991B1B" : "#92400E"));
                    g.fillRect(mx - 1, 0, 2, 12);
                }
            }
        }
    }

    private void pill(String text, Ui.Tone tone) {
        dPills.getChildren().add(Ui.pill(text, tone));
    }

    private PointConfig pointConfig(String id) {
        for (RegionConfig rc : ctx.mine.regions()) {
            for (PointConfig p : rc.points()) {
                if (p.id().equals(id)) {
                    return p;
                }
            }
        }
        return null;
    }

    private int regionOf(String pointId) {
        for (RegionConfig rc : ctx.mine.regions()) {
            for (PointConfig p : rc.points()) {
                if (p.id().equals(pointId)) {
                    return rc.id();
                }
            }
        }
        return 0;
    }

    private void loadTrend(String id, PointConfig pc) {
        if (pc == null || !pc.kind().analog()) {
            return;
        }
        int region = regionOf(id);
        ctx.api.run(() -> {
            ApiClient act = ctx.api.active();
            return act == null ? null : act.call(Packet.of("SERIES").put("region", region).put("point", id).put("seconds", 600)).orThrow();
        }, s -> {
            if (s == null || !(id.equals(view.selected() == null ? null : view.selected().substring(3)))) {
                return;
            }
            List<double[]> pts = new ArrayList<>();
            for (JsonNode n : s.list("points")) {
                double v = n.get("v").isNull() ? Double.NaN : n.get("v").asDouble();
                pts.add(new double[]{n.get("t").asDouble(), v});
            }
            Thresholds t = pc.thresholds();
            trend.set(List.of(new TrendChart.Series(pc.name(), Palette.SERIES[0], pts)), t == null ? Double.NaN : t.alarm(),
                    t == null || t.cut() == null ? Double.NaN : t.cut(), pc.kind().unit());
            trendHead.setText("近 10 分钟曲线（虚线为报警、断电门限）");
            trend.setVisible(true);
            trend.setManaged(true);
        });
    }

    // ------------------------------------------------------------------ 工况回放

    void startReplay(String item) {
        stopTimer();
        String id = item == null ? "E2" : item.split(" ")[0];
        if (item != null && !item.equals(replayItem.getValue())) {
            replayItem.setValue(item);
        }
        ctx.api.run(() -> {
            Path p = reportPath == null ? null : reportPath.get();
            if (p == null || !Files.exists(p)) {
                p = Path.of("runtime/reports/compliant.json");
            }
            JsonNode rep = Json.MAPPER.readTree(p.toFile());
            for (JsonNode it : rep.path("items")) {
                if (it.path("id").asText().equals(id)) {
                    return it;
                }
            }
            throw new IllegalStateException("检测报告中没有测评项 " + id);
        }, it -> {
            String def = id.equals("E7") ? "T3" : "T0";
            replay = TestReplay.build(regions, it.path("steps"), def);
            replayName = id + " " + it.path("name").asText();
            replaySlider.setMax(Math.max(1, replay.size() - 1));
            int region = id.equals("E7") ? 19 : 18;
            view.view("region" + region);
            replayIndex = -1;
            timer = new Timeline(new KeyFrame(javafx.util.Duration.millis(1800), e -> showStep(replayIndex + 1)));
            timer.setCycleCount(replay.size());
            showStep(0);
            timer.play();
        });
    }

    private String replayName = "";

    /** 截图用：跳到第 k 步。 */
    void replayTo(int k) {
        stopTimer();
        if (replay != null) {
            showStep(Math.min(k, replay.size() - 1));
        }
    }

    private void showStep(int k) {
        if (replay == null || k < 0 || k >= replay.size()) {
            stopTimer();
            return;
        }
        replayIndex = k;
        TestReplay.Step st = replay.get(k);
        long ms = java.time.Duration.between(replay.get(0).t(), st.t()).toMillis();
        view.resetData();
        view.setRegions(st.regions());
        view.setLinks(st.links());
        hits = detector.detect(new FaultDetector.Input(st.regions(), st.links(), null, true, true));
        view.setHits(hits);
        replaySlider.setValue(k);
        replayInfo.setText(replayName + "　第 " + (k + 1) + "/" + replay.size() + " 步　+" + ms + " ms　" + st.text());
        kpis();
        if (view.selected() != null) {
            showDetail(view.selected());
        }
    }

    private void stopTimer() {
        if (timer != null) {
            timer.stop();
            timer = null;
        }
    }

    void stopReplay() {
        stopTimer();
        replay = null;
        replayIndex = -1;
        view.resetData();
        view.setRegions(regions);
        view.setLinks(links);
        replayInfo.setText("选择测评项并播放，场景按检测报告的测试记录逐步变化");
        apply();
    }
}
