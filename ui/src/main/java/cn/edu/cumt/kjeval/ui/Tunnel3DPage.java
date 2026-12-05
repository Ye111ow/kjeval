package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.eval.harness.ApiClient;
import cn.edu.cumt.kjeval.eval.twin.FaultCatalog;
import cn.edu.cumt.kjeval.eval.twin.FaultDetector;
import cn.edu.cumt.kjeval.eval.twin.MineLayout3D;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.RemoteRule;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableView;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 巷道三维孪生：左侧为可旋转、缩放的三维巷道模型；右侧为当前故障（按故障目录判定，点击可定位）、
 * 故障注入演示和故障目录（判定方式、依据、三维反馈）。故障注入调用分站测试接口与链路故障服务，与测评引擎使用的接口相同。
 */
final class Tunnel3DPage implements Page {
    private final AppContext ctx;
    private final MineLayout3D lay = MineLayout3D.demo();
    private final FaultCatalog catalog = FaultCatalog.load();
    private final FaultDetector detector;
    private final Tunnel3DView view;
    private final VBox faultList = new VBox(8);
    private final Label faultHead = Ui.label("", "card-sub");
    private final Map<Integer, ApiClient> stations = new LinkedHashMap<>();
    private final TableView<JsonNode> catalogTable = new TableView<>();
    private JsonNode regions;
    private boolean aUp = true;
    private boolean bUp = true;
    private boolean aActive = true;
    private JsonNode links;
    private JsonNode kb;
    private final TunnelSectionView sectionView;
    private final Supplier<Path> reportPath;
    private final ComboBox<String> replayItem = new ComboBox<>();
    private final VBox replaySteps = new VBox(6);
    private final Label replayHead = Ui.label("选择测评项后点击“回放”，按测试记录逐步还原被测系统状态", "card-sub");
    private List<TestReplay.Step> replay;
    private int replayIndex = -1;
    private String replayName = "";
    private Timeline replayTimer;
    private List<FaultDetector.Hit> lastHits = List.of();
    private HBox seg;
    private HBox layers;
    private final TunnelWalkView walk;
    private VBox modelCard;
    private VBox walkCard;
    private boolean secShown;

    Tunnel3DPage(AppContext ctx, Supplier<Path> reportPath) {
        this.ctx = ctx;
        this.reportPath = reportPath;
        this.sectionView = new TunnelSectionView(lay);
        this.detector = new FaultDetector(catalog, ctx.mine);
        this.view = new Tunnel3DView(lay);
        this.walk = new TunnelWalkView(lay);
        interlocks();
        ctx.mine.regions().forEach(r -> stations.put(r.id(),
                new ApiClient(ctx.mine.topology().stationHost(r.id()), ctx.mine.topology().stationTestPort(r.id()))));
    }

    @Override
    public VBox view() {
        HBox views = new HBox(6);
        for (String[] v : new String[][]{{"overview", "总览"}, {"face", "综采工作面"}, {"heading", "掘进工作面"}, {"top", "俯视"}}) {
            Button b = new Button(v[1]);
            b.getStyleClass().add("btn-small");
            b.setMinWidth(Region.USE_PREF_SIZE);
            b.setOnAction(e -> view.view(v[0]));
            views.getChildren().add(b);
        }
        layers = Ui.segmented(List.of("实时状态", "闭锁关系", "设备台账"), i -> view.setOverlay(i == 1 ? "interlock" : i == 2 ? "ledger" : "none"));
        Button roam = new Button("巡检漫游");
        roam.getStyleClass().addAll("btn-small", "btn-primary");
        roam.setMinWidth(Region.USE_PREF_SIZE);
        roam.setOnAction(e -> roamAt("gate", 20, 0));
        HBox tools = new HBox(10, layers, Ui.grow(), views, roam);
        tools.setAlignment(Pos.CENTER_LEFT);
        VBox model = Ui.card(null, null, Ui.cardHead("巷道三维孪生",
                "中心线＋断面拉伸建模；近侧墙体剖切显示；A～E 为横截面位置"), tools, view);
        VBox.setVgrow(view, Priority.ALWAYS);
        HBox.setHgrow(model, Priority.ALWAYS);
        modelCard = model;

        // 巡检漫游
        HBox spots = new HBox(6);
        for (String[] v : new String[][]{{"gate", "20", "运输巷"}, {"face", "150", "综采工作面"}, {"heading", "40", "掘进巷道"},
                {"tail", "20", "回风巷"}, {"ret", "70", "采区回风巷"}}) {
            Button b = new Button(v[2]);
            b.getStyleClass().add("btn-small");
            b.setMinWidth(Region.USE_PREF_SIZE);
            b.setOnAction(e -> roamAt(v[0], Double.parseDouble(v[1]), 0));
            spots.getChildren().add(b);
        }
        Button exit = new Button("退出漫游");
        exit.getStyleClass().add("btn-small");
        exit.setMinWidth(Region.USE_PREF_SIZE);
        exit.setOnAction(e -> exitRoam());
        Button bird = new Button("剖切鸟瞰");
        bird.getStyleClass().add("btn-small");
        bird.setMinWidth(Region.USE_PREF_SIZE);
        bird.setOnAction(e -> {
            walk.setOrbit(!walk.isOrbit());
            walk.focusInput();
        });
        HBox wtools = new HBox(6, spots, Ui.grow(), bird, exit);
        wtools.setAlignment(Pos.CENTER_LEFT);
        walkCard = Ui.card(null, null, Ui.cardHead("巡检漫游", "在巷道内行走查看测点、设备与管线；准心对准测点显示读数与安设依据"), wtools, walk);
        VBox.setVgrow(walk, Priority.ALWAYS);
        walkCard.setMinWidth(0);
        walkCard.setVisible(false);
        walk.setOnExit(this::exitRoam);

        ScrollPane sp = new ScrollPane(faultList);
        sp.setFitToWidth(true);
        VBox faults = Ui.card(null, null, Ui.cardHead("当前故障", "按故障目录判定；点击条目在模型中定位"), faultHead, sp);
        VBox.setVgrow(sp, Priority.ALWAYS);
        VBox.setVgrow(faults, Priority.ALWAYS);

        FlowPane inject = new FlowPane(8, 8,
                station("回风隅角甲烷 1.6%", 18, Packet.of("INJECT").put("point", "T0").put("value", "1.6")),
                station("回风巷甲烷传感器断线", 18, Packet.of("FAULT").put("point", "T2").put("on", "true")),
                station("回风巷风速 0.15 m/s", 18, Packet.of("INJECT").put("point", "FS1").put("value", "0.15")),
                station("一氧化碳 30 ppm", 18, Packet.of("INJECT").put("point", "CO1").put("value", "30")),
                station("K1 馈电卡滞", 18, Packet.of("FEED_STUCK").put("relay", "K1").put("on", "true")),
                station("局部通风机停风", 19, Packet.of("FAN").put("on", "false")),
                link("区域18 链路断开", Packet.of("DOWN").put("region", 18).put("on", "true")),
                link("区域19 时延 300±200ms", Packet.of("LATENCY").put("region", 19).put("ms", 300).put("jitter", 200)));
        Button clear = new Button("全部恢复");
        clear.getStyleClass().add("btn-success");
        clear.setOnAction(e -> clearAll());
        inject.getChildren().add(clear);
        inject.getChildren().forEach(n -> ((Button) n).getStyleClass().add("btn-small"));
        VBox demo = Ui.card(null, null, Ui.cardHead("故障注入演示", "经分站测试接口与链路故障服务注入，观察模型中的反馈"), inject);

        catalogTable.getColumns().addAll(List.of(Tables.col("编号", 46, "id"), Tables.col("故障", 120, "name"),
                Tables.col("类别", 72, "category"), Tables.col("三维反馈", 260, "feedback"), Tables.col("依据", 360, "basis")));
        catalogTable.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);
        ArrayNode rows = Json.MAPPER.createArrayNode();
        for (FaultCatalog.Fault f : catalog.all()) {
            rows.addObject().put("id", f.id()).put("name", f.name()).put("category", f.category()).put("feedback", f.feedback())
                    .put("basis", f.basis());
        }
        Tables.setItems(catalogTable, rows, "id");
        VBox cat = Ui.card(null, null, Ui.cardHead("故障目录（7 类 20 种）", "判定方式、三维反馈与依据条款，详见 faults.yaml"), catalogTable);
        VBox.setVgrow(catalogTable, Priority.ALWAYS);

        // 横截面
        HBox secButtons = new HBox(6);
        for (MineLayout3D.Section sec : lay.sections()) {
            Button b = new Button(sec.id() + "—" + sec.id());
            b.getStyleClass().add("btn-small");
            b.setMinWidth(Region.USE_PREF_SIZE);
            b.setOnAction(e -> showSection(sec.id()));
            secButtons.getChildren().add(b);
        }
        VBox secBig = Ui.card(null, null, Ui.cardHead("巷道横截面", "按作业规程断面图画法绘制，距离按规程逐条核对"), secButtons, sectionView);
        secBig.setMinWidth(0);
        VBox.setVgrow(sectionView, Priority.ALWAYS);
        HBox.setHgrow(secBig, Priority.ALWAYS);
        secBig.setVisible(false);
        Label secNote = Ui.label("A—A 运输巷：带式输送机、人行道、管线与电缆的布置和安全间隙。\n"
                + "B—B 综采工作面：液压支架、刮板输送机、采煤机与采空区。\n"
                + "C—C 回风巷：甲烷、风速、温度、一氧化碳传感器的吊挂位置。\n"
                + "D—D 掘进巷道：风筒、掘进机、动力电缆与 T3。\n"
                + "E—E 采区回风巷测风站：锚网喷半圆拱断面与 T5、FS2。\n\n"
                + "剖切位置在三维模型中以 A～E 标出；断面随实时数据变化（断电设备红框、局扇停风时风筒变灰）。", "card-sub");
        secNote.setWrapText(true);
        VBox secCard = Ui.card(null, null, Ui.cardHead("横截面说明", "点击上方按钮切换断面"), secNote);
        // 测评回放
        Button play = new Button("回放");
        play.getStyleClass().add("btn-primary");
        play.setOnAction(e -> startReplay(replayItem.getValue()));
        Button stop = new Button("结束回放");
        stop.setOnAction(e -> stopReplay());
        replayItem.getItems().setAll("E1 甲烷超限就地断电", "E2 链路中断时就地断电", "E3 复电条件", "E4 异地断电",
                "E7 甲烷风电闭锁", "E8 传感器故障闭锁", "E9 馈电异常判定");
        replayItem.setValue("E2 链路中断时就地断电");
        HBox rbar = new HBox(8, replayItem, play, stop);
        rbar.setAlignment(Pos.CENTER_LEFT);
        ScrollPane rsp = new ScrollPane(replaySteps);
        rsp.setFitToWidth(true);
        VBox repCard = Ui.card(null, null, Ui.cardHead("测评回放", "按检测报告中的测试记录逐步还原；模型与横截面同步变化"), rbar, replayHead, rsp);
        VBox.setVgrow(rsp, Priority.ALWAYS);
        VBox.setVgrow(repCard, Priority.ALWAYS);

        StackPane rightStack = new StackPane(new VBox(16, faults, demo), secCard, repCard, cat);
        for (int i = 1; i < 4; i++) {
            rightStack.getChildren().get(i).setVisible(false);
        }
        seg = Ui.segmented(List.of("故障态势", "横截面", "测评回放", "故障目录"), i -> {
            for (int k = 0; k < 4; k++) {
                rightStack.getChildren().get(k).setVisible(k == i);
            }
        });
        VBox right = new VBox(12, seg, rightStack);
        VBox.setVgrow(rightStack, Priority.ALWAYS);
        VBox.setVgrow(faults, Priority.ALWAYS);
        right.setPrefWidth(470);
        right.setMinWidth(450);
        StackPane left = new StackPane(model, secBig, walkCard);
        HBox.setHgrow(left, Priority.ALWAYS);
        seg.getChildren().forEach(n -> ((ToggleButton) n).selectedProperty().addListener((o, a, b) -> {
            boolean secTab = ((ToggleButton) seg.getChildren().get(1)).isSelected();
            secShown = secTab;
            walkCard.setVisible(false);
            model.setVisible(!secTab);
            secBig.setVisible(secTab);
        }));
        HBox body = new HBox(16, left, right);
        return AppShell.page(Ui.pageHeader("巷道三维孪生", "12301 综采工作面、12302 掘进工作面与一采区回风巷的三维模型，"
                + "测点、设备、风流、通信链路随实时数据与故障变化"), body);
    }

    private Button station(String text, int region, Packet req) {
        Button b = new Button(text);
        b.getStyleClass().add("btn-danger");
        b.setOnAction(e -> ctx.api.run(() -> stations.get(region).call(req).orThrow(), p -> {
            ctx.toast.setText("已注入：" + text);
            refresh();
        }));
        return b;
    }

    private Button link(String text, Packet req) {
        Button b = new Button(text);
        b.getStyleClass().add("btn-danger");
        b.setOnAction(e -> ctx.api.run(() -> ctx.api.link().call(req).orThrow(), p -> {
            ctx.toast.setText("已注入：" + text);
            refresh();
        }));
        return b;
    }

    /** 撤销演示注入：清除测点注入值与传感器故障、启动局部通风机、解除馈电卡滞、清除各区域链路故障。 */
    void clearAll() {
        ctx.api.run(() -> {
            ApiClient s18 = stations.get(18);
            for (String p : List.of("T0", "FS1", "CO1")) {
                s18.tryCall(Packet.of("CLEAR").put("point", p));
            }
            s18.tryCall(Packet.of("FAULT").put("point", "T2").put("on", "false"));
            s18.tryCall(Packet.of("FEED_STUCK").put("relay", "K1").put("on", "false"));
            if (stations.containsKey(19)) {
                stations.get(19).tryCall(Packet.of("FAN").put("on", "true"));
            }
            for (int r : stations.keySet()) {
                ctx.api.link().tryCall(Packet.of("CLEAR").put("region", r));
            }
            return true;
        }, ok -> {
            ctx.toast.setText("已恢复全部演示故障");
            refresh();
        });
    }

    /** 截图与演示用：按顺序注入一组故障。 */
    void injectDemo() {
        ctx.api.run(() -> {
            stations.get(18).tryCall(Packet.of("INJECT").put("point", "T0").put("value", "1.6"));
            stations.get(18).tryCall(Packet.of("FAULT").put("point", "T2").put("on", "true"));
            stations.get(19).tryCall(Packet.of("FAN").put("on", "false"));
            ctx.api.link().tryCall(Packet.of("LATENCY").put("region", 20).put("ms", 300).put("jitter", 200));
            return true;
        }, ok -> refresh());
    }

    /** 进入巡检漫游：人员放在某条巷道距起点 along 米处，turn 为相对巷道方向的转角（弧度）。 */
    void roamAt(String roadway, double along, double turn) {
        walk.setOrbit(false);
        walk.place(roadway, along, turn);
        modelCard.setVisible(false);
        walkCard.getParent().getChildrenUnmodifiable().forEach(n -> n.setVisible(n == walkCard));
        walk.focusInput();
    }

    void roamOrbit(double x, double z, double yaw, double pitch, double dist) {
        walk.orbitView(x, z, yaw, pitch, dist);
    }

    void roamAim(String anchorId) {
        walk.aim(anchorId);
    }

    void roamFirstPerson(boolean v) {
        walk.setFirstPerson(v);
    }

    void exitRoam() {
        walkCard.getParent().getChildrenUnmodifiable().forEach(n -> n.setVisible(n == modelCard));
        if (secShown) {
            tab(0);
        }
    }

    void focusView(String name) {
        view.view(name);
    }

    void tab(int i) {
        Ui.selectSegment(seg, i);
    }

    void overlay(String o) {
        Ui.selectSegment(layers, o.equals("interlock") ? 1 : o.equals("ledger") ? 2 : 0);
    }

    void showSection(String id) {
        sectionView.show(id);
        MineLayout3D.Section sec = lay.sections().stream().filter(x -> x.id().equals(id)).findFirst().orElseThrow();
        MineLayout3D.P3 c = lay.roadways().get(sec.roadway()).at(sec.along());
        view.focusPoint(c);
    }

    /** 闭锁关系：测点 → 断电器（表19 断电、故障闭锁、风电闭锁、异地断电），以及各断电器的断电范围（巷道）。 */
    private void interlocks() {
        List<String[]> l = new ArrayList<>();
        for (RegionConfig r : ctx.mine.regions()) {
            for (PointConfig p : r.points()) {
                for (String k : p.cutRelays()) {
                    l.add(new String[]{p.id(), k, "甲烷电闭锁"});
                }
            }
            if (r.windLock() != null) {
                for (String k : r.windLock().cutRelays()) {
                    l.add(new String[]{r.windLock().fanPoint(), k, "风电闭锁"});
                }
            }
        }
        for (RemoteRule rr : ctx.mine.remoteRules()) {
            l.add(new String[]{rr.sensorPoint(), rr.relayId(), "异地断电"});
        }
        // 断电范围（表19 与配置中的断电区域描述）：K1 工作面及其回风巷；K2 掘进巷道；K4 采区回风巷
        view.setInterlocks(l, Map.of("K1", List.of("face", "tail"), "K2", List.of("heading"), "K4", List.of("ret", "link")));
    }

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
            String def = id.equals("E7") ? "T3" : id.equals("E4") ? "T2" : "T0";
            replay = TestReplay.build(regions, it.path("steps"), def);
            replayName = id + " " + it.path("name").asText();
            replayHead.setText(replayName + "：实测 " + it.path("measured").asText() + "，" + (it.path("passed").asBoolean() ? "通过" : "不通过")
                    + "。依据：" + it.path("basis").asText());
            replayHead.setWrapText(true);
            replayIndex = -1;
            renderSteps();
            view.view(id.equals("E7") ? "heading" : id.equals("E4") ? "overview" : "face");
            replayTimer = new Timeline(new KeyFrame(javafx.util.Duration.millis(1800), e -> nextStep()));
            replayTimer.setCycleCount(replay.size());
            nextStep();
            replayTimer.play();
        });
    }

    /** 截图用：直接跳到第 k 步。 */
    void replayTo(int k) {
        stopTimer();
        while (replay != null && replayIndex < Math.min(k, replay.size() - 1)) {
            nextStep();
        }
    }

    private void nextStep() {
        if (replay == null || replayIndex >= replay.size() - 1) {
            stopTimer();
            return;
        }
        replayIndex++;
        TestReplay.Step st = replay.get(replayIndex);
        long ms = java.time.Duration.between(replay.get(0).t(), st.t()).toMillis();
        view.resetData();
        view.setRegions(st.regions());
        view.setLinks(st.links());
        view.setReplay(replayName.split(" ")[0] + " 回放  第 " + (replayIndex + 1) + "/" + replay.size() + " 步  +" + ms + " ms  " + st.text());
        List<FaultDetector.Hit> hits = detector.detect(new FaultDetector.Input(st.regions(), st.links(), null, true, true));
        view.setHits(hits);
        walk.resetData();
        walk.setRegions(st.regions());
        walk.setHits(hits);
        sectionView.update(st.regions(), hits);
        renderSteps();
    }

    private void renderSteps() {
        replaySteps.getChildren().clear();
        if (replay == null) {
            return;
        }
        for (int i = 0; i < replay.size(); i++) {
            TestReplay.Step st = replay.get(i);
            long ms = java.time.Duration.between(replay.get(0).t(), st.t()).toMillis();
            Label l = Ui.label((i + 1) + ".  +" + ms + " ms　" + st.text(), i == replayIndex ? "tile-who" : "hint");
            l.setWrapText(true);
            VBox row = new VBox(l);
            row.getStyleClass().add("ticker-row");
            row.setStyle(i == replayIndex ? "-fx-background-color: #EFF6FF; -fx-border-color: #BFDBFE; -fx-border-radius: 10;"
                    : "-fx-background-color: #F8FAFC;");
            int k = i;
            row.setOnMouseClicked(e -> {
                stopTimer();
                replayIndex = k - 1;
                nextStep();
            });
            replaySteps.getChildren().add(row);
        }
    }

    private void stopTimer() {
        if (replayTimer != null) {
            replayTimer.stop();
            replayTimer = null;
        }
    }

    void stopReplay() {
        stopTimer();
        replay = null;
        replayIndex = -1;
        view.setReplay(null);
        view.resetData();
        walk.resetData();
        renderSteps();
        apply();
    }

    private boolean replaying() {
        return replay != null;
    }

    @Override
    public void onData(LiveData d) {
        if (replaying()) {
            return;
        }
        regions = d.regions();
        aUp = d.statusA() != null;
        bUp = d.statusB() != null;
        aActive = d.statusA() != null && d.statusA().node("active").asBoolean();
        view.setRegions(regions);
        view.setHosts(aUp, bUp, aActive);
        apply();
    }

    @Override
    public void refresh() {
        ctx.api.run(() -> {
            Packet l = ctx.api.link().tryCall(Packet.of("STATUS"));
            ApiClient act = ctx.api.active();
            Packet k = act == null ? null : act.tryCall(Packet.of("KB_ALERTS"));
            Packet dv = act == null ? null : act.tryCall(Packet.of("DEVICES"));
            return new Packet[]{l, k, dv};
        }, p -> {
            if (p[2] != null && p[2].isOk()) {
                view.setLedger(p[2].node("items"));
            }
            if (replaying()) {
                return;
            }
            links = p[0] == null ? null : p[0].node("links");
            kb = p[1] == null ? null : p[1].node("items");
            view.setLinks(links);
            apply();
        });
    }

    private void apply() {
        if (replaying()) {
            return;
        }
        List<FaultDetector.Hit> hits = detector.detect(new FaultDetector.Input(regions, links, kb, aUp, bUp));
        lastHits = hits;
        view.setHits(hits);
        walk.setRegions(regions);
        walk.setHits(hits);
        sectionView.update(regions, hits);
        faultList.getChildren().clear();
        long crit = hits.stream().filter(h -> h.fault().level().equals("critical")).count();
        faultHead.setText(hits.isEmpty() ? "当前无故障" : "共 " + hits.size() + " 处，其中严重 " + crit + " 处");
        List<String> seen = new ArrayList<>();
        for (FaultDetector.Hit h : hits) {
            String key = h.fault().id() + h.region() + h.target();
            if (seen.contains(key)) {
                continue;
            }
            seen.add(key);
            Ui.Tone tone = switch (h.fault().level()) {
                case "critical" -> Ui.Tone.RED;
                case "warning" -> Ui.Tone.AMBER;
                default -> Ui.Tone.BLUE;
            };
            HBox head = new HBox(8, Ui.pill(h.fault().id() + " " + h.fault().name(), tone), Ui.grow(),
                    Ui.label(h.region() > 0 ? "区域" + h.region() : "地面", "hint"));
            head.setAlignment(Pos.CENTER_LEFT);
            Label what = Ui.label(h.targetName() + "：" + h.evidence(), "tile-who");
            what.setWrapText(true);
            Label basis = Ui.label("依据：" + h.fault().basis(), "hint");
            basis.setWrapText(true);
            Label act = Ui.label("处置：" + h.fault().action(), "hint");
            act.setWrapText(true);
            VBox row = new VBox(4, head, what, basis, act);
            row.getStyleClass().add("ticker-row");
            row.setStyle("-fx-background-color: #F8FAFC; -fx-cursor: hand;");
            String target = anchorOf(h);
            row.setOnMouseClicked(e -> {
                if (target != null) {
                    view.focus(target);
                }
            });
            faultList.getChildren().add(row);
        }
    }

    private String anchorOf(FaultDetector.Hit h) {
        String t = h.target();
        if (t.equals("ST") || t.equals("LINK")) {
            return "ST" + h.region();
        }
        return lay.anchors().containsKey(t) ? t : null;
    }
}
