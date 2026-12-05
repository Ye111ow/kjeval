package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.eval.harness.ApiClient;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import com.fasterxml.jackson.databind.JsonNode;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 报警处置页：《煤矿安全规程》(2025)第533条——报警、断电、馈电异常等信息出现时要及时处理并汇报，处理过程和结果记录备案。
 * 值班人员选中一条报警/异常记录，录入异常原因、措施和录入人；中心站把处置信息写入 138 号文 YCBJ 记录第 12～15 字段。
 * 常见原因分类参考邢呈呈《工矿自动化》2017(6)对监控伪数据成因的划分（调校、电磁干扰、传输或设备故障）。
 */
final class AlarmPage implements Page {
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter T = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());
    private static final Map<String, List<String>> CAUSES = Map.of(
            "001", List.of("瓦斯涌出异常（割煤后涌出增大）", "传感器调校通气（标校）", "风量不足或风流短路", "电磁干扰造成数值跳变"),
            "002", List.of("甲烷超限就地断电", "传感器故障闭锁断电", "局部通风机停风断电（风电闭锁）", "异地断电规则动作"),
            "003", List.of("馈电传感器故障或接线松动", "断电器触点粘连，未能断电", "开关未执行断电命令"),
            "004", List.of("传感器断线或接线松动", "传感器故障", "传感器电源故障"),
            "006", List.of("分站断电或故障", "传输线路或交换机故障", "链路拥塞、应答超时"),
            "008", List.of("探头损坏输出越界", "真实高浓度超出量程"));

    private final MineConfig mine;
    private final Api api;
    private final Label toast;
    private final Label kOpen = new Label("-");
    private final Label kTodo = new Label("-");
    private final Label kDone = new Label("-");
    private final Label kAvg = new Label("-");
    private final TableView<JsonNode> table = new TableView<>();
    private final Label dTitle = Ui.label("选择左侧一条记录", "card-title");
    private final VBox dInfo = new VBox(6);
    private final ComboBox<String> cause = new ComboBox<>();
    private final TextArea measure = new TextArea();
    private final TextField handler = new TextField("值班员");
    private final Button submit = new Button("提交处置记录");
    {
        submit.setMinWidth(Region.USE_PREF_SIZE);
    }
    private final Label hint = Ui.label("", "card-sub");
    private final VBox guide = new VBox(6);
    private final Button useGuide = new Button("按指引填写措施");
    private String guideText = "";
    private HBox filter;
    private int filterIndex;
    private List<JsonNode> all = List.of();

    AlarmPage(MineConfig mine, Api api, Label toast) {
        this.mine = mine;
        this.api = api;
        this.toast = toast;
    }

    @Override
    public VBox view() {
        HBox stats = new HBox(16, Ui.stat("fth-alert-octagon", Ui.Tone.RED, kOpen, "进行中的报警/异常"),
                Ui.stat("fth-clock", Ui.Tone.AMBER, kTodo, "待处置"),
                Ui.stat("fth-check-circle", Ui.Tone.GREEN, kDone, "已处置并记录"),
                Ui.stat("fth-activity", Ui.Tone.BLUE, kAvg, "平均处置响应"));
        table.getColumns().addAll(List.of(
                Tables.col("编号", 44, "id"),
                Tables.col("区域", 44, n -> Tables.text(n, "region")),
                Tables.col("对象", 142, "name"),
                Tables.pillCol("类型", 122, n -> Tables.text(n, "code") + " " + Tables.text(n, "type"),
                        s -> s.startsWith("001") || s.startsWith("008") ? Ui.Tone.AMBER : Ui.Tone.RED),
                Tables.col("开始", 74, n -> HM.format(Instant.ofEpochMilli(n.path("start").asLong()))),
                Tables.col("持续", 70, n -> dur((n.path("end").asLong() == 0 ? System.currentTimeMillis() : n.path("end").asLong())
                        - n.path("start").asLong()) + (n.path("end").asLong() == 0 ? "…" : "")),
                Tables.col("最大值", 58, n -> Double.isNaN(n.path("max").asDouble()) ? "—" : String.format("%.2f", n.path("max").asDouble())),
                Tables.pillCol("处置", 92, n -> n.path("handledAt").asLong() > 0 ? "已处置" : "待处置",
                        s -> s.startsWith("已") ? Ui.Tone.GREEN : Ui.Tone.AMBER)));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> showDetail(b));
        filter = Ui.segmented(List.of("全部", "待处置", "进行中", "已处置"), i -> {
            filterIndex = i;
            applyFilter();
        });
        VBox list = Ui.card(null, null, Ui.cardHead("报警/异常台账", "类型编码按 138 号文表5；按开始时间倒序", filter), table);
        VBox.setVgrow(table, Priority.ALWAYS);
        HBox.setHgrow(list, Priority.ALWAYS);

        cause.setEditable(true);
        cause.setMaxWidth(Double.MAX_VALUE);
        cause.setPromptText("选择或输入异常原因");
        measure.setPromptText("例如：现场检查传感器并重新调校；加强工作面通风后浓度回落，恢复供电");
        measure.setWrapText(true);
        measure.setPrefRowCount(4);
        submit.getStyleClass().add("btn-primary");
        submit.setDisable(true);
        submit.setOnAction(e -> submit());
        GridPane form = new GridPane();
        form.setHgap(10);
        form.setVgap(10);
        form.addRow(0, Ui.label("异常原因", "form-label"), cause);
        form.addRow(1, Ui.label("处理措施", "form-label"), measure);
        form.addRow(2, Ui.label("录入人", "form-label"), handler);
        GridPane.setHgrow(cause, Priority.ALWAYS);
        GridPane.setHgrow(measure, Priority.ALWAYS);
        hint.setWrapText(true);
        Label map = Ui.label("写入联网上传 YCBJ 记录：第12字段 异常原因、第13字段 措施、第14字段 录入时间、第15字段 录入人"
                + "（安监总厅规划〔2016〕138号 表17）。异常结束后录入的，在下一个 YCBJ 文件中补报一次。", "card-sub");
        map.setWrapText(true);
        ScrollPane gs = new ScrollPane(guide);
        gs.setFitToWidth(true);
        gs.setPrefViewportHeight(210);
        gs.setMinHeight(120);
        useGuide.setDisable(true);
        useGuide.setOnAction(e -> measure.setText(guideText));
        HBox gh = new HBox(10, Ui.label("处置指引（知识库）", "card-title"), Ui.grow(), useGuide);
        gh.setAlignment(Pos.CENTER_LEFT);
        VBox detail = Ui.card(null, null, dTitle, dInfo, gh, gs, Ui.label("处置记录", "card-title"), form,
                new HBox(10, submit, hint), map);
        detail.setPrefWidth(420);
        detail.setMinWidth(400);
        detail.setPadding(new Insets(18));
        HBox body = new HBox(16, list, detail);
        VBox content = new VBox(16, stats, body);
        VBox.setVgrow(body, Priority.ALWAYS);
        return AppShell.page(Ui.pageHeader("报警处置",
                "《煤矿安全规程》(2025)第533条：报警、断电、馈电异常等信息出现时要及时处理并汇报，处理过程和结果记录备案"), content);
    }

    @Override
    public void refresh() {
        api.run(() -> {
            ApiClient act = api.active();
            return act == null ? null : act.call(Packet.of("ALARMS").put("since", 0)).orThrow();
        }, p -> {
            if (p == null) {
                return;
            }
            List<JsonNode> items = new ArrayList<>();
            p.list("items").forEach(items::add);
            items.sort((a, b) -> Long.compare(b.path("start").asLong(), a.path("start").asLong()));
            all = items;
            int open = 0;
            int todo = 0;
            int done = 0;
            long sum = 0;
            for (JsonNode n : items) {
                boolean handled = n.path("handledAt").asLong() > 0;
                open += n.path("end").asLong() == 0 ? 1 : 0;
                todo += handled ? 0 : 1;
                if (handled) {
                    done++;
                    sum += n.path("handledAt").asLong() - n.path("start").asLong();
                }
            }
            Anim.number(kOpen, String.valueOf(open));
            Anim.number(kTodo, String.valueOf(todo));
            Anim.number(kDone, String.valueOf(done));
            kAvg.setText(done == 0 ? "—" : dur(sum / done));
            applyFilter();
        });
    }

    private void applyFilter() {
        List<JsonNode> shown = all.stream().filter(n -> switch (filterIndex) {
            case 1 -> n.path("handledAt").asLong() == 0;
            case 2 -> n.path("end").asLong() == 0;
            case 3 -> n.path("handledAt").asLong() > 0;
            default -> true;
        }).toList();
        String sel = table.getSelectionModel().getSelectedItem() == null ? null
                : Tables.text(table.getSelectionModel().getSelectedItem(), "id");
        table.setItems(FXCollections.observableArrayList(shown));
        if (sel != null) {
            shown.stream().filter(n -> sel.equals(Tables.text(n, "id"))).findFirst()
                    .ifPresent(n -> table.getSelectionModel().select(n));
        }
    }

    /** 选中第一条待处置记录（截图与演示用）。 */
    void selectFirstTodo() {
        all.stream().filter(n -> n.path("handledAt").asLong() == 0).findFirst().ifPresent(n -> table.getSelectionModel().select(n));
    }

    /** 选中第一条已处置记录（截图与演示用）。 */
    void selectFirstDone() {
        all.stream().filter(n -> n.path("handledAt").asLong() > 0).findFirst().ifPresent(n -> table.getSelectionModel().select(n));
    }

    /** 以给定内容填写并提交当前选中记录（演示用）。 */
    void fillAndSubmit(String c, String m, String who) {
        cause.setValue(c);
        measure.setText(m);
        handler.setText(who);
        submit();
    }

    private void showDetail(JsonNode n) {
        submit.setDisable(n == null);
        dInfo.getChildren().clear();
        if (n == null) {
            dTitle.setText("选择左侧一条记录");
            return;
        }
        String code = Tables.text(n, "code");
        dTitle.setText("#" + Tables.text(n, "id") + " " + Tables.text(n, "name") + " · " + code + " " + Tables.text(n, "type"));
        boolean open = n.path("end").asLong() == 0;
        HBox pills = new HBox(8, Ui.pill("区域" + Tables.text(n, "region") + " " + mine.region(n.path("region").asInt()).name(),
                Ui.Tone.BLUE), open ? Ui.pill("进行中", Ui.Tone.RED) : Ui.pill("已结束", Ui.Tone.GRAY),
                n.path("handledAt").asLong() > 0 ? Ui.pill("✓ 已处置", Ui.Tone.GREEN) : Ui.pill("待处置", Ui.Tone.AMBER));
        dInfo.getChildren().add(pills);
        long end = open ? System.currentTimeMillis() : n.path("end").asLong();
        String th = Double.isNaN(n.path("alarmTh").asDouble()) ? "" : "，报警门限 " + Tables.text(n, "alarmTh")
                + "，解报门限 " + Tables.text(n, "releaseTh");
        dInfo.getChildren().add(Ui.label("开始 " + T.format(Instant.ofEpochMilli(n.path("start").asLong())) + "，持续 "
                + dur(end - n.path("start").asLong()) + th
                + (Double.isNaN(n.path("max").asDouble()) ? "" : "，期间最大值 " + String.format("%.2f", n.path("max").asDouble())),
                "card-sub"));
        cause.setItems(FXCollections.observableArrayList(CAUSES.getOrDefault(code, List.of())));
        loadGuide(code, n.path("region").asInt(), Tables.text(n, "target"));
        if (n.path("handledAt").asLong() > 0) {
            cause.setValue(Tables.text(n, "cause"));
            measure.setText(Tables.text(n, "measure"));
            handler.setText(Tables.text(n, "handler"));
            hint.setText("已于 " + T.format(Instant.ofEpochMilli(n.path("handledAt").asLong())) + " 录入，响应 "
                    + dur(n.path("handledAt").asLong() - n.path("start").asLong()) + "；可修改后重新提交");
        } else {
            cause.setValue(null);
            measure.clear();
            hint.setText("");
        }
    }

    /** 向中心站查询适用的处置预案（KB_PLAYBOOK），每一步附依据条款原文。 */
    private void loadGuide(String code, int region, String target) {
        guide.getChildren().setAll(Ui.label("查询中…", "card-sub"));
        useGuide.setDisable(true);
        api.run(() -> {
            ApiClient act = api.active();
            return act == null ? null : act.call(Packet.of("KB_PLAYBOOK").put("code", code).put("region", region)
                    .put("target", target)).orThrow();
        }, p -> {
            guide.getChildren().clear();
            if (p == null || !p.node("items").elements().hasNext()) {
                guide.getChildren().add(Ui.label("知识库中没有该类型的处置预案", "card-sub"));
                return;
            }
            StringBuilder fill = new StringBuilder();
            for (JsonNode pb : p.list("items")) {
                guide.getChildren().add(Ui.label(pb.path("name").asText(), "field-label"));
                int i = 1;
                for (JsonNode st : pb.path("steps")) {
                    Label step = Ui.label(i + ". 【" + st.path("who").asText() + "】" + st.path("do").asText(), "card-sub");
                    step.setWrapText(true);
                    step.setMinHeight(Region.USE_PREF_SIZE);
                    guide.getChildren().add(step);
                    for (JsonNode c : st.path("cites")) {
                        Label cl = Ui.label("    依据 " + c.path("cite").asText() + "［" + c.path("verify").asText() + "］："
                                + c.path("text").asText(), "kb-cite");
                        cl.setWrapText(true);
                        cl.setMinHeight(Region.USE_PREF_SIZE);
                        guide.getChildren().add(cl);
                    }
                    if (fill.length() < 160) {
                        fill.append(fill.isEmpty() ? "" : "；").append(st.path("do").asText().split("[；;]")[0]);
                    }
                    i++;
                }
            }
            guideText = fill.toString();
            useGuide.setDisable(false);
        });
    }

    private void submit() {
        JsonNode n = table.getSelectionModel().getSelectedItem();
        if (n == null) {
            return;
        }
        String c = cause.getEditor().getText() == null || cause.getEditor().getText().isBlank() ? cause.getValue()
                : cause.getEditor().getText();
        String m = measure.getText();
        String who = handler.getText();
        long id = n.path("id").asLong();
        api.run(() -> {
            ApiClient act = api.active();
            if (act == null) {
                throw new IllegalStateException("没有工作主机");
            }
            return act.call(api.auth(act, Packet.of("HANDLE").put("id", id).put("cause", c == null ? "" : c).put("measure", m)
                    .put("handler", who)));
        }, r -> {
            if (r.isOk()) {
                hint.setText("✓ 已记录，下一个 YCBJ 文件将带上处置信息");
                refresh();
            } else {
                hint.setText("✕ " + r.str("message"));
            }
        });
    }

    static String dur(long ms) {
        long s = Math.max(0, ms / 1000);
        return s < 60 ? s + " 秒" : s < 3600 ? s / 60 + "分" + s % 60 + "秒" : s / 3600 + "时" + s % 3600 / 60 + "分";
    }
}
