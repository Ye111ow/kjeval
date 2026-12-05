package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.datasource.DatasetReplaySource;
import cn.edu.cumt.kjeval.datasource.ModbusGatewaySimulator;
import cn.edu.cumt.kjeval.datasource.ModbusProbe;
import cn.edu.cumt.kjeval.datasource.Quality;
import cn.edu.cumt.kjeval.datasource.Reading;
import cn.edu.cumt.kjeval.datasource.RegisterMap;
import cn.edu.cumt.kjeval.datasource.hw.DeviceProfile;
import cn.edu.cumt.kjeval.datasource.hw.DeviceRunner;
import cn.edu.cumt.kjeval.datasource.hw.DeviceSpec;
import cn.edu.cumt.kjeval.datasource.hw.HwConfig;
import cn.edu.cumt.kjeval.datasource.hw.IoStationSimulator;
import cn.edu.cumt.kjeval.datasource.hw.Resource;
import cn.edu.cumt.kjeval.eval.harness.ApiClient;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import com.fasterxml.jackson.databind.JsonNode;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 设备接入与管理页，三个视图：
 * <ul>
 *   <li>设备台账：全部安全监控设备的台账、调校周期与到期提示（规程第530～532条）、备件比例（AQ 1029 第8.6条），可录入维护记录；</li>
 *   <li>设备模板与连接测试：设备模板中的点位（数据区、地址、量程换算、断线判据），以及用同一套驱动实际读取一次设备；</li>
 *   <li>接入方式：数据集回放、模拟、Modbus TCP/RTU 等接入方式，Modbus 功能码 03 报文测试，各测点的数据来源。</li>
 * </ul>
 */
final class DevicePage implements Page {
    private final AppContext ctx;
    private final MineConfig mine;
    private final HwConfig hw;
    private final String gatewayHost;
    private final List<VBox> panes = new ArrayList<>();
    private HBox seg;
    // 接入方式
    private final TextField host = new TextField();
    private final TextField port = new TextField("5502");
    private final TextField unit = new TextField("1");
    private final TextField start = new TextField("0");
    private final TextField count = new TextField("4");
    private final Button read = new Button("读取寄存器");
    private final Button sim = new Button("启动本机模拟网关");
    private final Label result = Ui.label("", "card-sub");
    private final TableView<String[]> regTable = new TableView<>();
    private ModbusGatewaySimulator gateway;
    // 台账
    private final TableView<JsonNode> ledger = new TableView<>();
    private final Label kTotal = new Label("-");
    private final Label kDue = new Label("-");
    private final Label kFault = new Label("-");
    private final Label kSpare = new Label("-");
    private final FlowPane spares = new FlowPane(8, 6);
    private final VBox detail = new VBox(8);
    private final ComboBox<String> kind = new ComboBox<>();
    private final TextField person = new TextField("安全监控工");
    private final TextField content = new TextField();
    private final CheckBox pass = new CheckBox("合格");
    private final TextField v1 = new TextField();
    private final TextField v2 = new TextField();
    private final TextField v3 = new TextField();
    private final ComboBox<String> newState = new ComboBox<>();
    private final Label vLabel = Ui.label("", "card-sub");
    private final Label formHint = Ui.label("", "card-sub");
    private String selected;
    // 模板与连接测试
    private final ComboBox<String> devicePick = new ComboBox<>();
    private final TableView<String[]> resTable = new TableView<>();
    private final TableView<String[]> testTable = new TableView<>();
    private final Label testResult = Ui.label("", "card-sub");
    private final List<IoStationSimulator> sims = new ArrayList<>();
    private final Button simIo = new Button("启动仿真 I/O 站");

    private static final Map<String, String> KINDS = new LinkedHashMap<>();

    static {
        KINDS.put("调校", "CALIBRATION");
        KINDS.put("对照检查", "COMPARE");
        KINDS.put("巡检", "INSPECTION");
        KINDS.put("故障登记", "FAULT");
        KINDS.put("检修", "REPAIR");
        KINDS.put("状态变更", "STATE");
    }

    DevicePage(AppContext ctx, HwConfig hw) {
        this.ctx = ctx;
        this.mine = ctx.mine;
        this.hw = hw;
        this.gatewayHost = mine.topology().lab() ? "172.22.17.33" : "127.0.0.1";
        host.setText(gatewayHost);
    }

    @Override
    public VBox view() {
        panes.add(ledgerView());
        panes.add(profileView());
        panes.add(accessView());
        VBox body = new VBox();
        for (VBox p : panes) {
            VBox.setVgrow(p, Priority.ALWAYS);
            p.setVisible(false);
            p.setManaged(false);
            body.getChildren().add(p);
        }
        show(0);
        seg = Ui.segmented(List.of("设备台账", "设备模板与连接测试", "接入方式"), this::show);
        return AppShell.page(Ui.pageHeader("设备接入与管理",
                "按 MT/T 1005 信号制式与 KSSJ/CJ15-2023 接入硬件；按规程第530～532条与 AQ 1029 管理台账、调校与维修", seg), body);
    }

    private void show(int i) {
        for (int k = 0; k < panes.size(); k++) {
            panes.get(k).setVisible(k == i);
            panes.get(k).setManaged(k == i);
        }
    }

    /** 切换视图（截图用）。 */
    void showView(int i) {
        if (seg != null) {
            Ui.selectSegment(seg, i);
        }
    }

    // ===================================================================== 台账

    private VBox ledgerView() {
        HBox stats = new HBox(16, Ui.stat("fth-hard-drive", Ui.Tone.BLUE, kTotal, "台账设备"),
                Ui.stat("fth-clock", Ui.Tone.AMBER, kDue, "到期或超期（含 8h 内须调校）"),
                Ui.stat("fth-alert-triangle", Ui.Tone.RED, kFault, "未处理故障"),
                Ui.stat("fth-package", Ui.Tone.GREEN, kSpare, "备件比例达标类别（≥20%）"));
        ledger.getColumns().addAll(List.of(
                Tables.col("编号", 74, "id"),
                Tables.col("名称", 150, "name"),
                Tables.col("类别 / 原理", 120, n -> Tables.text(n, "category") + (Tables.text(n, "principle").isEmpty() ? ""
                        : " / " + Tables.text(n, "principle"))),
                Tables.pillCol("状态", 70, n -> Tables.text(n, "state"), s -> switch (s) {
                    case "在用" -> Ui.Tone.GREEN;
                    case "检修" -> Ui.Tone.AMBER;
                    case "报废" -> Ui.Tone.RED;
                    default -> Ui.Tone.GRAY;
                }),
                Tables.col("周期", 56, n -> n.path("periodDays").asInt() + "天"),
                Tables.col("下次调校/测试", 128, "due"),
                Tables.pillCol("提示", 110, n -> Tables.text(n, "level"), DevicePage::levelTone)));
        ledger.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        ledger.setPlaceholder(Ui.label(hw.devices().isEmpty() && hw.equipment().isEmpty()
                ? "未加载硬件配置：启动中心站与桌面端时加 --hardware config/hw-dev.json" : "正在读取中心站台账…", "card-sub"));
        ledger.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> select(b));
        Label sp = Ui.label("备件（AQ 1029 第8.6条：备用数量不少于应配备数量的 20%）：", "card-sub");
        VBox list = Ui.card(null, null, Ui.cardHead("安全监控设备台账", "台账在中心站保存；到期按规程第531条按检测原理计算，对照超差按第532条 8h 内调校"),
                ledger, new HBox(8, sp, spares));
        VBox.setVgrow(ledger, Priority.ALWAYS);
        HBox.setHgrow(list, Priority.ALWAYS);
        list.setMinHeight(0);
        ledger.setMinHeight(0);

        kind.getItems().setAll(KINDS.keySet());
        kind.setPrefWidth(120);
        kind.setValue("调校");
        kind.valueProperty().addListener((o, a, b) -> adaptForm());
        newState.getItems().setAll("在用", "备用", "检修", "报废");
        newState.setValue("检修");
        content.setPromptText("内容，如：零点与 2.0%CH4 标准气调校；报废须写原因");
        GridPane form = new GridPane();
        form.setHgap(8);
        form.setVgap(8);
        form.addRow(0, Ui.label("类型", "form-label"), kind, Ui.label("记录人", "form-label"), person);
        form.addRow(1, Ui.label("内容", "form-label"), content);
        GridPane.setColumnSpan(content, 3);
        form.addRow(2, vLabel, v1, v2, v3);
        form.addRow(3, pass, newState);
        v1.setPrefColumnCount(5);
        v2.setPrefColumnCount(5);
        v3.setPrefColumnCount(5);
        Button submit = new Button("提交记录");
        submit.getStyleClass().add("btn-primary");
        submit.setOnAction(e -> submitRecord());
        formHint.setWrapText(true);
        adaptForm();
        ScrollPane sc = new ScrollPane(detail);
        sc.setFitToWidth(true);
        sc.setPrefViewportHeight(260);
        detail.setPadding(new Insets(2, 6, 6, 2));
        VBox right = Ui.card(null, null, sc, Ui.label("录入维护记录", "card-title"), form, new HBox(10, submit, formHint));
        right.setPrefWidth(430);
        right.setMinWidth(410);
        right.setMinHeight(0);
        VBox.setVgrow(sc, Priority.ALWAYS);
        detail.getChildren().setAll(Ui.label("选择左侧一台设备查看台账与维护记录", "card-sub"));
        HBox body = new HBox(16, list, right);
        body.setMinHeight(0);
        VBox box = new VBox(16, stats, body);
        VBox.setVgrow(body, Priority.ALWAYS);
        return box;
    }

    private static Ui.Tone levelTone(String s) {
        return switch (s) {
            case "正常" -> Ui.Tone.GREEN;
            case "即将到期" -> Ui.Tone.AMBER;
            case "已超期", "8h内须调校" -> Ui.Tone.RED;
            default -> Ui.Tone.GRAY;
        };
    }

    private void adaptForm() {
        String k = kind.getValue();
        boolean cal = k.equals("调校");
        boolean cmp = k.equals("对照检查");
        v1.setVisible(cal || cmp);
        v2.setVisible(cal || cmp);
        v3.setVisible(cal || cmp);
        vLabel.setText(cal ? "零点/标气/显示" : cmp ? "便携/传感器/允差" : "");
        v1.setPromptText(cal ? "零点示值" : "便携仪");
        v2.setPromptText(cal ? "标准气%" : "传感器");
        v3.setPromptText(cal ? "通气后显示" : "允许误差");
        pass.setVisible(cal || k.equals("检修") || k.equals("巡检"));
        newState.setVisible(k.equals("状态变更"));
        formHint.setText(cal ? "AQ 1029 第8.3.5条：调校含零点、显示值、报警点、断电点、复电点" : cmp
                ? "规程第532条：读数差大于允许误差时 8h 内调校" : k.equals("状态变更") ? "报废须写明原因（AQ 1029 第8.7条）" : "");
    }

    private void select(JsonNode n) {
        detail.getChildren().clear();
        if (n == null) {
            selected = null;
            return;
        }
        selected = Tables.text(n, "id");
        detail.getChildren().add(Ui.label(Tables.text(n, "id") + "  " + Tables.text(n, "name"), "card-title"));
        FlowPane pills = new FlowPane(8, 6, Ui.pill(Tables.text(n, "state"), Ui.Tone.BLUE), Ui.pill(Tables.text(n, "level"),
                levelTone(Tables.text(n, "level"))), Ui.pill(Tables.text(n, "source"), Ui.Tone.GRAY));
        detail.getChildren().add(pills);
        String[][] rows = {
                {"类别 / 检测原理", Tables.text(n, "category") + " / " + Tables.text(n, "principle")},
                {"厂家 / 型号 / 出厂编号", Tables.text(n, "vendor") + " / " + Tables.text(n, "model") + " / " + Tables.text(n, "serialNo")},
                {"安全标志编号 / 防爆标志", Tables.text(n, "safetyCert") + " / " + Tables.text(n, "exMark")},
                {"安装地点 / 区域 / 对应测点", Tables.text(n, "location") + " / " + Tables.text(n, "region") + " / " + Tables.text(n, "target")},
                {"安装日期 / 责任人", Tables.text(n, "installedOn") + " / " + Tables.text(n, "keeper")},
                {"通信地址", Tables.text(n, "endpoint").isEmpty() ? "—（不经网络通信）" : Tables.text(n, "endpoint")},
                {"调校周期", n.path("periodDays").asInt() + " 天（" + Tables.text(n, "periodBasis") + "）"},
                {"上次调校 / 下次到期", Tables.text(n, "lastCalibrated") + " / " + Tables.text(n, "due")},
        };
        for (String[] r : rows) {
            Label l = Ui.label(r[0] + "：" + r[1], "card-sub");
            l.setWrapText(true);
            l.setMinHeight(Region.USE_PREF_SIZE);
            detail.getChildren().add(l);
        }
        if (!Tables.text(n, "note").isEmpty()) {
            Label note = Ui.label("⚠ " + Tables.text(n, "note"), "kb-banner");
            note.setWrapText(true);
            note.setMinHeight(Region.USE_PREF_SIZE);
            detail.getChildren().add(note);
        }
        String id = selected;
        ctx.api.run(() -> {
            ApiClient c = ctx.api.active();
            return c == null ? null : c.call(Packet.of("DEVICE_LOG").put("device", id)).orThrow();
        }, p -> {
            if (p == null || !id.equals(selected)) {
                return;
            }
            detail.getChildren().add(Ui.label("维护记录", "field-label"));
            List<JsonNode> items = new ArrayList<>();
            p.list("items").forEach(items::add);
            if (items.isEmpty()) {
                detail.getChildren().add(Ui.label("暂无记录", "card-sub"));
            }
            DateTimeFormatter f = DateTimeFormatter.ofPattern("MM-dd HH:mm")
                    .withZone(ZoneId.systemDefault());
            for (int i = items.size() - 1; i >= 0; i--) {
                JsonNode e = items.get(i);
                String k = KINDS.entrySet().stream().filter(x -> x.getValue().equals(Tables.text(e, "kind"))).map(Map.Entry::getKey)
                        .findFirst().orElse(Tables.text(e, "kind"));
                String pv = e.path("pass").isNull() || e.path("pass").isMissingNode() ? "" : e.path("pass").asBoolean() ? "，合格" : "，不合格";
                Label l = Ui.label(f.format(Instant.ofEpochMilli(e.path("time").asLong())) + "  " + k + pv + "  "
                        + Tables.text(e, "content") + (e.path("values").size() > 0 ? "  " + e.path("values") : "")
                        + (Tables.text(e, "newState").isEmpty() ? "" : " → " + Tables.text(e, "newState")) + "（" + Tables.text(e, "person") + "）",
                        "card-sub");
                l.setWrapText(true);
                l.setMinHeight(Region.USE_PREF_SIZE);
                detail.getChildren().add(l);
            }
        });
    }

    private void submitRecord() {
        if (selected == null) {
            formHint.setText("请先在左侧选择设备");
            return;
        }
        String k = KINDS.get(kind.getValue());
        Map<String, Double> values = new LinkedHashMap<>();
        try {
            if (k.equals("CALIBRATION")) {
                values.put("zero", Double.parseDouble(v1.getText().trim()));
                values.put("gas", Double.parseDouble(v2.getText().trim()));
                values.put("span", Double.parseDouble(v3.getText().trim()));
            } else if (k.equals("COMPARE")) {
                values.put("portable", Double.parseDouble(v1.getText().trim()));
                values.put("sensor", Double.parseDouble(v2.getText().trim()));
                values.put("tolerance", Double.parseDouble(v3.getText().trim()));
            }
        } catch (NumberFormatException e) {
            formHint.setText("数值格式不正确");
            return;
        }
        Packet req = Packet.of("DEVICE_RECORD").put("device", selected).put("kind", k).put("person", person.getText())
                .put("content", content.getText()).putObject("values", values);
        if (pass.isVisible()) {
            req.put("pass", pass.isSelected());
        }
        if (newState.isVisible()) {
            req.put("state", newState.getValue());
        }
        submitRecord(req);
    }

    /** 直接提交一条记录（界面与截图共用）。 */
    void submitRecord(Packet req) {
        submitRecord(req, false);
    }

    /** 录入一条维护记录；onceToday 为 true 时，若该设备当天已有同类同内容的记录则不再录入（截图反复运行时不累积重复记录）。 */
    void submitRecord(Packet req, boolean onceToday) {
        ctx.api.run(() -> {
            ApiClient c = ctx.api.active();
            if (c == null) {
                return Packet.error("未连接中心站");
            }
            if (onceToday) {
                Packet log = c.call(Packet.of("DEVICE_LOG").put("device", req.str("device", "")));
                long dayStart = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
                if (log.isOk() && log.node("items") != null) {
                    for (JsonNode e : log.list("items")) {
                        if (e.path("time").asLong() >= dayStart && req.str("kind", "").equals(e.path("kind").asText())
                                && req.str("content", "").equals(e.path("content").asText())) {
                            return Packet.ok().put("id", e.path("id").asLong());
                        }
                    }
                }
            }
            return c.call(ctx.api.auth(c, req));
        }, p -> {
            formHint.setText(p.isOk() ? "已记录（编号 " + p.num("id", 0) + "）" : "✕ " + p.str("message", "失败"));
            if (p.isOk()) {
                content.clear();
                refresh();
            }
        });
    }

    /** 选中某台设备（截图用）。 */
    void selectDevice(String id) {
        ledger.getItems().stream().filter(n -> id.equals(Tables.text(n, "id"))).findFirst().ifPresent(n -> {
            ledger.getSelectionModel().select(n);
            ledger.scrollTo(n);
        });
    }

    @Override
    public void refresh() {
        ctx.api.run(() -> {
            ApiClient c = ctx.api.active();
            return c == null ? null : c.call(Packet.of("DEVICES")).orThrow();
        }, p -> {
            if (p == null) {
                return;
            }
            List<JsonNode> items = new ArrayList<>();
            p.list("items").forEach(items::add);
            String sel = selected;
            ledger.setItems(FXCollections.observableArrayList(items));
            kTotal.setText(String.valueOf(items.size()));
            kDue.setText(String.valueOf(items.stream().filter(n -> Set.of("即将到期", "已超期", "8h内须调校")
                    .contains(Tables.text(n, "level"))).count()));
            kFault.setText(String.valueOf(items.stream().mapToInt(n -> n.path("openFaults").asInt()).sum()));
            int ok = 0;
            int all = 0;
            spares.getChildren().clear();
            for (JsonNode s : p.list("spares")) {
                all++;
                boolean good = s.path("ok").asBoolean();
                ok += good ? 1 : 0;
                spares.getChildren().add(Ui.pill(Tables.text(s, "category") + " " + s.path("spare").asInt() + "/" + s.path("inUse").asInt(),
                        good ? Ui.Tone.GREEN : Ui.Tone.AMBER));
            }
            kSpare.setText(ok + " / " + all);
            if (sel != null) {
                selectDevice(sel);
            }
        });
    }

    // ===================================================================== 模板与连接测试

    private VBox profileView() {
        String[] rh = {"点位", "数据区", "地址（协议 / 手册）", "类型", "读写", "原始量程 → 工程量程", "断线 / 超量程判据", "说明"};
        double[] rw = {56, 92, 104, 76, 44, 176, 120, 124};
        columns(resTable, rh, rw);
        devicePick.getItems().setAll(hw.devices().stream().map(d -> d.id() + "  " + d.name()).toList());
        devicePick.valueProperty().addListener((o, a, b) -> showProfile());
        Button test = new Button("连接测试");
        test.getStyleClass().add("btn-primary");
        test.setOnAction(e -> connectTest());
        simIo.setOnAction(e -> startIoSims());
        simIo.setDisable(hw.simulators().isEmpty());
        HBox bar = new HBox(10, Ui.label("设备", "form-label"), devicePick, test, simIo);
        bar.setAlignment(Pos.CENTER_LEFT);
        VBox prof = Ui.card(null, null, Ui.cardHead("设备模板与点位", "参照 EdgeX device profile、Neuron tag：数据区＋地址＋数据类型＋量程换算＋质量判据"),
                bar, resTable, testResult);
        testResult.setWrapText(true);
        VBox.setVgrow(resTable, Priority.ALWAYS);
        String[] th = {"点位", "工程量", "单位", "质量"};
        double[] tw = {52, 72, 64, 126};
        columns(testTable, th, tw);
        testTable.setPlaceholder(Ui.label("点击“连接测试”：用分站同一套驱动与模板读取一次", "card-sub"));
        Label notes = Ui.label("""
                信号制式（MT/T 1005—2006，现 KA/T 1005）：频率型 200～1000Hz、正负脉宽 ≥0.3ms（4.5.1.2）；电流型 1～5mA 或 4～20mA（4.5.1.3）；\
                开关量有源高电平 ≥3.0V、低电平 ≤0.5V（4.5.2.2）；数字信号按 MT/T 899。传感器至分站有线传输宜采用工业以太网、RS485、CAN\
                （AQ 6201—2019 第5.8条）。断线（<3.6mA，故障信号）、超量程（>20.5mA）判据按 NAMUR NE43。""", "card-sub");
        notes.setWrapText(true);
        notes.setMinHeight(Region.USE_PREF_SIZE);
        VBox right = Ui.card(null, null, Ui.cardHead("连接测试结果", "工程量与质量码；质量不好的读数由分站按故障闭锁处理"), testTable, notes);
        VBox.setVgrow(testTable, Priority.ALWAYS);
        right.setPrefWidth(360);
        right.setMinWidth(340);
        HBox.setHgrow(prof, Priority.ALWAYS);
        HBox body = new HBox(16, prof, right);
        VBox box = new VBox(16, body);
        VBox.setVgrow(body, Priority.ALWAYS);
        if (!devicePick.getItems().isEmpty()) {
            devicePick.setValue(devicePick.getItems().get(0));
        } else {
            testResult.setText("未加载硬件配置（--hardware config/hw-dev.json）");
        }
        return box;
    }

    private DeviceSpec pickedDevice() {
        String v = devicePick.getValue();
        return v == null ? null : hw.device(v.split(" ")[0]);
    }

    private void showProfile() {
        DeviceSpec d = pickedDevice();
        if (d == null) {
            return;
        }
        DeviceProfile p = hw.profile(d.profile());
        List<String[]> rows = new ArrayList<>();
        for (Resource r : p.resources()) {
            int base = switch (r.table()) {
                case COIL -> 1;
                case DISCRETE -> 10001;
                case INPUT -> 30001;
                case HOLDING -> 40001;
            };
            String range = r.rawLow() == null ? "—" : fmt(r.rawLow()) + "～" + fmt(r.rawHigh()) + " → " + fmt(r.engLow()) + "～"
                    + fmt(r.engHigh()) + " " + r.unit();
            String judge = (r.faultBelow() == null ? "—" : "<" + fmt(r.faultBelow())) + " / " + (r.overAbove() == null ? "—" : ">" + fmt(r.overAbove()));
            rows.add(new String[]{r.name(), switch (r.table()) {
                case COIL -> "线圈";
                case DISCRETE -> "离散输入";
                case INPUT -> "输入寄存器";
                case HOLDING -> "保持寄存器";
            }, r.offset() + " / " + (base + r.offset()), r.type().name(), r.access(), range, judge, r.desc()});
        }
        resTable.setItems(FXCollections.observableArrayList(rows));
        testResult.setText(p.name() + "；" + p.signal() + "。依据：" + p.basis() + "。通信地址 " + d.endpoint() + "，从站 " + d.unitId()
                + "，采集周期 " + d.pollMs() + "ms，连续失败 " + d.degradeAfter() + " 次降级" + (d.backup() == null ? "" : "，备用地址 " + d.backup()));
    }

    private static String fmt(Double v) {
        return v == Math.rint(v) ? String.valueOf(v.longValue()) : String.valueOf(v);
    }

    void startIoSims() {
        if (!sims.isEmpty()) {
            return;
        }
        int k = 0;
        try {
            for (HwConfig.SimSpec s : hw.simulators()) {
                DeviceSpec d = hw.device(s.device());
                IoStationSimulator io = new IoStationSimulator(d, hw.profile(d.profile()), s, DatasetReplaySource.builtin(1, 3600L * k++));
                io.start();
                sims.add(io);
            }
            simIo.setText("仿真 I/O 站运行中");
            simIo.setDisable(true);
        } catch (Exception e) {
            testResult.setText("仿真 I/O 站启动失败（可能已由 bin/kj-iosim.sh 启动）：" + e.getMessage());
        }
    }

    void connectTest() {
        DeviceSpec d = pickedDevice();
        if (d == null) {
            return;
        }
        DeviceProfile p = hw.profile(d.profile());
        testResult.setText("正在读取 " + d.endpoint() + " …");
        Thread.ofVirtual().name("device-test").start(() -> {
            String msg;
            List<String[]> rows = new ArrayList<>();
            try (DeviceRunner r = new DeviceRunner(d, p)) {
                long t0 = System.currentTimeMillis();
                try {
                    r.pollOnce();
                    msg = "✓ 读取成功：" + r.requestsPerPoll() + " 次请求（相邻点位合并读取），用时 " + (System.currentTimeMillis() - t0) + "ms";
                } catch (Exception e) {
                    msg = "✕ 读取失败：" + r.status().lastError();
                }
                Map<String, Reading> v = r.sample();
                for (Resource res : p.resources()) {
                    Reading rd = v.get(d.id() + "." + res.name());
                    boolean bad = rd != null && rd.quality() != Quality.GOOD;
                    String val = rd == null || bad || Double.isNaN(rd.value()) ? "—" : res.type() == Resource.DataType.BOOL
                            ? (rd.value() != 0 ? "1" : "0") : String.format("%.3f", rd.value());
                    rows.add(new String[]{res.name(), val, res.unit() == null ? "" : res.unit(),
                            rd == null ? "—" : rd.quality().label()});
                }
            }
            String m = msg;
            Platform.runLater(() -> {
                testResult.setText(m);
                testTable.setItems(FXCollections.observableArrayList(rows));
            });
        });
    }

    // ===================================================================== 接入方式

    private VBox accessView() {
        HBox cards = new HBox(14,
                card("fth-database", "数据集回放", Ui.pill("使用中", Ui.Tone.GREEN),
                        "Methane 公开数据集（CC BY 4.0），1s 采样，按测点映射回放到各分站"),
                card("fth-sliders", "参数化模拟", Ui.pill("使用中", Ui.Tone.GREEN),
                        "数据集中没有的量（CO、局扇开停），界面与报告标注“模拟值”"),
                card("fth-cpu", "Modbus TCP / RTU", Ui.pill(hw.devices().isEmpty() ? "已实现 · 可接入" : "已接入 " + hw.devices().size() + " 台",
                                Ui.Tone.BLUE),
                        "功能码 01/02/03/04/05/06/16；设备模板配置点位、量程换算与断线判据；断电器输出写后回读"),
                card("fth-git-merge", "驱动扩展点", Ui.pill("SPI", Ui.Tone.BLUE),
                        "按设备地址的协议名选择驱动；OPC UA、CAN、厂商私有协议实现 Driver 接口即可接入"),
                card("fth-folder", "138号联网文件", Ui.pill("非侵入式分析", Ui.Tone.BLUE),
                        "读取在用 KJ 系统按 138 号格式生成的上传文件，统计周期与完整性"));
        for (Node n : cards.getChildren()) {
            HBox.setHgrow(n, Priority.ALWAYS);
        }
        GridPane form = new GridPane();
        form.setHgap(10);
        form.setVgap(10);
        form.addRow(0, Ui.label("网关地址", "form-label"), host, Ui.label("端口", "form-label"), port);
        form.addRow(1, Ui.label("从站地址", "form-label"), unit, Ui.label("起始寄存器", "form-label"), start);
        form.addRow(2, Ui.label("寄存器个数", "form-label"), count);
        port.setPrefColumnCount(6);
        unit.setPrefColumnCount(4);
        start.setPrefColumnCount(4);
        count.setPrefColumnCount(4);
        read.getStyleClass().add("btn-primary");
        read.setOnAction(e -> read());
        sim.setOnAction(e -> startSimulator());
        result.setWrapText(true);
        columns(regTable, new String[]{"寄存器", "原始值", "映射通道", "缩放", "换算值"}, new double[]{80, 90, 130, 70, 110});
        regTable.setPlaceholder(Ui.label("点击“读取寄存器”发出 Modbus 请求", "card-sub"));
        Label note = Ui.label("通用寄存器读取（功能码 03），用于现场核对点表；正式接入请在硬件配置中定义设备模板与绑定。", "card-sub");
        note.setWrapText(true);
        note.setMinHeight(Region.USE_PREF_SIZE);
        VBox test = Ui.card(null, null, Ui.cardHead("Modbus TCP 报文测试", "实际发出功能码 03 报文读取保持寄存器", sim, read), form,
                result, regTable, note);
        VBox.setVgrow(regTable, Priority.ALWAYS);
        test.setPrefWidth(500);
        test.setMinWidth(480);

        TableView<String[]> points = new TableView<>();
        columns(points, new String[]{"区域", "测点", "数据来源", "接入方式"}, new double[]{50, 200, 170, 160});
        Map<String, String> bound = new LinkedHashMap<>();
        hw.points().forEach(b -> bound.put(b.region() + "/" + b.point(), b.source()));
        for (RegionConfig r : mine.regions()) {
            for (PointConfig p : r.points()) {
                String src = p.source();
                String b = bound.get(r.id() + "/" + p.id());
                String way = b != null ? "硬件（" + hw.device(b.split("\\.")[0]).endpoint() + "）"
                        : src.startsWith("dataset:") ? "数据集" : src.startsWith("sim:") ? "模拟" : src;
                points.getItems().add(new String[]{String.valueOf(r.id()), p.id() + " " + p.name(), b != null ? b : src, way});
            }
        }
        for (HwConfig.RelayBinding b : hw.relays()) {
            points.getItems().add(new String[]{String.valueOf(b.region()), "断电器 " + b.relay(), b.output()
                    + (b.feedback() == null ? "" : " / 馈电 " + b.feedback()), "硬件输出（写后回读）"});
        }
        VBox pointCard = Ui.card(null, null, Ui.cardHead("测点与断电器接入表", "绑定到硬件的测点读数带质量码；断电器动作写到设备开关量输出"), points);
        VBox.setVgrow(points, Priority.ALWAYS);
        HBox.setHgrow(pointCard, Priority.ALWAYS);
        HBox body = new HBox(16, test, pointCard);
        VBox content = new VBox(16, cards, body);
        VBox.setVgrow(body, Priority.ALWAYS);
        return content;
    }

    private static void columns(TableView<String[]> t, String[] heads, double[] w) {
        for (int i = 0; i < heads.length; i++) {
            final int k = i;
            TableColumn<String[], String> c = new TableColumn<>(heads[i]);
            c.setPrefWidth(w[i]);
            c.setCellValueFactory(d -> new SimpleStringProperty(d.getValue()[k]));
            t.getColumns().add(c);
        }
        t.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
    }

    private static VBox card(String icon, String title, Label pill, String text) {
        org.kordamp.ikonli.javafx.FontIcon i = new org.kordamp.ikonli.javafx.FontIcon(icon);
        i.setIconSize(18);
        i.getStyleClass().add("stat-icon-blue");
        HBox head = new HBox(8, i, Ui.label(title, "card-title"));
        head.setAlignment(Pos.CENTER_LEFT);
        Label t = Ui.label(text, "card-sub");
        t.setWrapText(true);
        t.setMinHeight(Region.USE_PREF_SIZE);
        t.setMaxWidth(Double.MAX_VALUE);
        VBox c = Ui.card(null, null, head, pill, t);
        c.setPrefWidth(220);
        c.setMinWidth(180);
        return c;
    }

    void startSimulator() {
        if (gateway != null) {
            result.setText("模拟网关已在 " + gatewayHost + ":" + port.getText() + " 运行");
            return;
        }
        try {
            gateway = new ModbusGatewaySimulator(gatewayHost, Integer.parseInt(port.getText().trim()), 1,
                    ModbusGatewaySimulator.demoMap(1), DatasetReplaySource.builtin(1, 0));
            gateway.start();
            sim.setText("模拟网关运行中");
            sim.setDisable(true);
            result.setText("已在 " + gatewayHost + ":" + port.getText().trim() + " 启动模拟 Modbus TCP 网关（从站1，寄存器0～3，数据来自公开数据集）");
        } catch (Exception e) {
            result.setText("模拟网关启动失败：" + e.getMessage());
        }
    }

    void read() {
        String h = host.getText().trim();
        int p;
        int u;
        int s;
        int n;
        try {
            p = Integer.parseInt(port.getText().trim());
            u = Integer.parseInt(unit.getText().trim());
            s = Integer.parseInt(start.getText().trim());
            n = Integer.parseInt(count.getText().trim());
        } catch (NumberFormatException e) {
            result.setText("端口、从站地址、寄存器须为整数");
            return;
        }
        read.setDisable(true);
        result.setText("正在读取 " + h + ":" + p + " …");
        Thread.ofVirtual().name("device-modbus").start(() -> {
            ModbusProbe.Result r = ModbusProbe.readHolding(h, p, u, s, n, 1500);
            Platform.runLater(() -> {
                read.setDisable(false);
                if (!r.ok()) {
                    result.setText("✕ 读取失败：" + r.error());
                    regTable.getItems().clear();
                    return;
                }
                result.setText("✓ 读取成功：建立连接 " + r.connectMs() + "ms，请求—应答 " + r.readMs() + "ms，" + r.raw().size() + " 个寄存器");
                List<RegisterMap> maps = ModbusGatewaySimulator.demoMap(u);
                List<String[]> rows = new ArrayList<>();
                for (int i = 0; i < r.raw().size(); i++) {
                    int addr = s + i;
                    int raw = r.raw().get(i);
                    RegisterMap m = maps.stream().filter(x -> x.address() == addr).findFirst().orElse(null);
                    rows.add(new String[]{String.valueOf(addr), String.valueOf(raw), m == null ? "—" : m.channel(),
                            m == null ? "—" : "÷" + (int) m.scale(), m == null ? "—" : String.format("%.2f", m.decode(raw))});
                }
                regTable.setItems(FXCollections.observableArrayList(rows));
            });
        });
    }

    void close() {
        if (gateway != null) {
            gateway.close();
        }
        sims.forEach(IoStationSimulator::close);
    }
}
