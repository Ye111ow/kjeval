package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.eval.harness.ApiClient;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.RelayConfig;
import com.fasterxml.jackson.databind.JsonNode;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 历史与报表页（数据来自中心站历史库）：
 * <ul>
 *   <li>历史曲线：AQ 6201—2019 第5.6.9条；</li>
 *   <li>记录查询：报警、断电、馈电异常、设备故障记录（第5.6.7.7～5.6.7.9条），按对象汇总次数与累计时间；</li>
 *   <li>日（班）报表：第5.6.14条，可导出 CSV 与可打印的 HTML；</li>
 *   <li>遥控与备份：地面中心站手动遥控断电/复电（第5.5.2.5条，须登录并再次输入口令）、数据备份（第5.5.11条）、操作记录（第5.6.1条）。</li>
 * </ul>
 */
final class HistoryPage implements Page {
    private boolean autoLoaded;
    private static final DateTimeFormatter T = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter HMS = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());
    private final AppContext ctx;
    private final MineConfig mine;
    private final List<VBox> panes = new ArrayList<>();
    private HBox seg;
    // 曲线
    private final ComboBox<String> point = new ComboBox<>();
    private final ComboBox<String> span = new ComboBox<>();
    private final HistoryChart chart = new HistoryChart();
    private final Label chartInfo = Ui.label("", "card-sub");
    // 记录
    private final ComboBox<String> recKind = new ComboBox<>();
    private final ComboBox<String> recSpan = new ComboBox<>();
    private final TableView<String[]> recTable = new TableView<>();
    private final TableView<String[]> recSum = new TableView<>();
    // 报表
    private final ComboBox<String> repKind = new ComboBox<>();
    private final DatePicker repDate = new DatePicker(LocalDate.now());
    private final ComboBox<String> shift = new ComboBox<>();
    private final TableView<List<String>> repTable = new TableView<>();
    private final Label repInfo = Ui.label("", "card-sub");
    private JsonNode lastReport;
    // 遥控与备份
    private final ComboBox<String> relay = new ComboBox<>();
    private final TextField reason = new TextField();
    private final Label ctlInfo = Ui.label("", "card-sub");
    private final TableView<String[]> ops = new TableView<>();
    private final Label histInfo = Ui.label("", "card-sub");
    private final Label syncInfo = Ui.label("", "card-sub");
    private final Label sealInfo = Ui.label("", "card-sub");
    /** 操作记录中的操作名（接口名 → 中文）。 */
    private static final Map<String, String> OP_NAMES = Map.of("LOGIN", "登录", "LOGOUT", "注销", "HANDLE", "报警处置",
            "REMOTE_CONTROL", "遥控", "BACKUP", "备份", "DEVICE_RECORD", "台账录入", "HIST_VERIFY", "主备校验", "SEAL_HEAD", "存档链头");

    private static final Map<String, String> SPANS = new LinkedHashMap<>();
    private static final Map<String, String> KINDS = new LinkedHashMap<>();

    static {
        SPANS.put("最近 10 分钟", "600000");
        SPANS.put("最近 30 分钟", "1800000");
        SPANS.put("最近 1 小时", "3600000");
        SPANS.put("最近 8 小时（一个班）", "28800000");
        SPANS.put("最近 24 小时", "86400000");
        KINDS.put("全部", "");
        KINDS.put("报警（001）", "001");
        KINDS.put("断电（002）", "002");
        KINDS.put("馈电异常（003）", "003");
        KINDS.put("设备故障（004/006/008）", "004,006,008");
    }

    HistoryPage(AppContext ctx) {
        this.ctx = ctx;
        this.mine = ctx.mine;
    }

    @Override
    public VBox view() {
        panes.add(curveView());
        panes.add(recordView());
        panes.add(reportView());
        panes.add(controlView());
        VBox body = new VBox();
        for (VBox p : panes) {
            VBox.setVgrow(p, Priority.ALWAYS);
            p.setVisible(false);
            p.setManaged(false);
            body.getChildren().add(p);
        }
        show(0);
        seg = Ui.segmented(List.of("历史曲线", "记录查询", "日（班）报表", "遥控与备份"), this::show);
        return AppShell.page(Ui.pageHeader("历史与报表", "中心站历史库：实时值保存 3 个月、统计值与记录保存 2 年（AQ 6201—2019 第5.7.7条）", seg), body);
    }

    private void show(int i) {
        for (int k = 0; k < panes.size(); k++) {
            panes.get(k).setVisible(k == i);
            panes.get(k).setManaged(k == i);
        }
        if (i == 3) {
            refreshControl();
        }
    }

    void showView(int i) {
        if (seg != null) {
            Ui.selectSegment(seg, i);
        }
    }

    private static <T> TableView<T> stretch(TableView<T> t) {
        t.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        VBox.setVgrow(t, Priority.ALWAYS);
        t.setMinHeight(0);
        return t;
    }

    private static void columns(TableView<String[]> t, String[] heads, double[] w) {
        t.getColumns().clear();
        for (int i = 0; i < heads.length; i++) {
            final int k = i;
            TableColumn<String[], String> c = new TableColumn<>(heads[i]);
            c.setPrefWidth(w[i]);
            c.setCellValueFactory(d -> new SimpleStringProperty(k < d.getValue().length ? d.getValue()[k] : ""));
            t.getColumns().add(c);
        }
    }

    private interface Call {
        Packet run(ApiClient c) throws Exception;
    }

    private void query(Call call, Consumer<Packet> ok) {
        ctx.api.run(() -> {
            ApiClient c = ctx.api.active();
            return c == null ? Packet.error("未连接中心站") : call.run(c);
        }, p -> {
            if (p.isOk()) {
                ok.accept(p);
            } else {
                ctx.toast.setText(p.str("message", "请求失败"));
            }
        });
    }

    // ===================================================================== 曲线

    private VBox curveView() {
        for (RegionConfig r : mine.regions()) {
            for (PointConfig p : r.points()) {
                if (p.kind().valueType().equals("MN")) {
                    point.getItems().add(r.id() + "/" + p.id() + "  " + p.name());
                }
            }
        }
        point.setValue(point.getItems().get(0));
        span.getItems().setAll(SPANS.keySet());
        span.setValue("最近 10 分钟");
        Button go = new Button("查询");
        go.getStyleClass().add("btn-primary");
        go.setOnAction(e -> loadCurve());
        point.setOnAction(e -> loadCurve());
        span.setOnAction(e -> loadCurve());
        HBox bar = new HBox(10, Ui.label("测点", "form-label"), point, Ui.label("时段", "form-label"), span, go);
        bar.setAlignment(Pos.CENTER_LEFT);
        chartInfo.setWrapText(true);
        VBox card = Ui.card(null, null, Ui.cardHead("模拟量历史曲线", "AQ 6201—2019 第5.6.9条：黄、红、蓝虚线分别为报警、断电、复电浓度；移动鼠标查看游标读数"),
                bar, chartInfo, chart);
        VBox.setVgrow(chart, Priority.ALWAYS);
        VBox box = new VBox(card);
        VBox.setVgrow(card, Priority.ALWAYS);
        return box;
    }

    private PointConfig picked(String v, int[] regionOut) {
        String[] rp = v.split("\\s+")[0].split("/");
        regionOut[0] = Integer.parseInt(rp[0]);
        return mine.region(regionOut[0]).points().stream().filter(x -> x.id().equals(rp[1])).findFirst().orElseThrow();
    }

    void loadCurve() {
        int[] rg = new int[1];
        PointConfig p = picked(point.getValue(), rg);
        long to = System.currentTimeMillis();
        long from = to - Long.parseLong(SPANS.get(span.getValue()));
        query(c -> {
            Packet s = c.call(Packet.of("HIST_SERIES").put("region", rg[0]).put("point", p.id()).put("from", from).put("to", to)
                    .put("points", 300));
            Packet r = c.call(Packet.of("HIST_RECORDS").put("codes", "001,002").put("from", from).put("to", to));
            if (s.isOk() && r.isOk()) {
                s.putNode("records", r.node("items"));
            }
            return s;
        }, s -> {
            List<JsonNode> recs = new ArrayList<>();
            if (s.node("records") != null) {
                for (JsonNode n : s.list("records")) {
                    boolean mineRec = n.path("region").asInt() == rg[0] && (n.path("target").asText().equals(p.id())
                            || p.cutRelays().contains(n.path("target").asText()));
                    if (mineRec) {
                        recs.add(n);
                    }
                }
            }
            var th = p.thresholds();
            chart.set(s.node("points"), recs, from, to, th == null ? Double.NaN : th.alarm(),
                    th == null || th.cut() == null ? Double.NaN : th.cut(), th == null || th.restore() == null ? Double.NaN : th.restore(),
                    p.kind().unit());
            chartInfo.setText(p.location() + " · " + p.name() + " · " + T.format(Instant.ofEpochMilli(from)) + " ～ "
                    + T.format(Instant.ofEpochMilli(to)) + " · " + s.node("points").size() + " 个时间段（每段给出平均、最大、最小值）"
                    + (th == null ? "" : " · 报警 " + th.alarm() + (th.cut() == null ? "" : "，断电 " + th.cut())
                    + (th.restore() == null ? "" : "，复电 " + th.restore())) + " · 期间报警/断电记录 " + recs.size() + " 条");
        });
    }

    /** 游标定位（截图用）。 */
    void cursorAt(double f) {
        chart.cursorAt(f);
    }

    // ===================================================================== 记录查询

    private VBox recordView() {
        recKind.getItems().setAll(KINDS.keySet());
        recKind.setValue("全部");
        recSpan.getItems().setAll(SPANS.keySet());
        recSpan.setValue("最近 24 小时");
        Button go = new Button("查询");
        go.getStyleClass().add("btn-primary");
        go.setOnAction(e -> loadRecords());
        HBox bar = new HBox(10, Ui.label("类型", "form-label"), recKind, Ui.label("时段", "form-label"), recSpan, go);
        bar.setAlignment(Pos.CENTER_LEFT);
        columns(recTable, new String[]{"编号", "对象", "类型", "开始", "结束", "持续", "最大值及时刻", "措施（录入人）"},
                new double[]{50, 170, 110, 110, 110, 70, 130, 250});
        columns(recSum, new String[]{"对象", "类型", "次数", "累计时间", "最大值及时刻"}, new double[]{260, 150, 80, 150, 200});
        VBox list = Ui.card(null, null, Ui.cardHead("记录明细", "AQ 6201—2019 第5.6.7.7～5.6.7.9条：每次起止时刻、持续时间、最大值及时刻、措施"), bar,
                stretch(recTable));
        VBox sum = Ui.card(null, null, Ui.cardHead("按对象汇总", "累计次数与累计时间"), recSum);
        recSum.setPrefHeight(170);
        recSum.setMinHeight(150);
        // 明细在上、汇总在下，两张表都占满宽度，列不再被挤压
        VBox body = new VBox(16, list, sum);
        VBox.setVgrow(list, Priority.ALWAYS);
        VBox box = new VBox(body);
        VBox.setVgrow(body, Priority.ALWAYS);
        return box;
    }

    void loadRecords() {
        long to = System.currentTimeMillis();
        long from = to - Long.parseLong(SPANS.get(recSpan.getValue()));
        query(c -> c.call(Packet.of("HIST_RECORDS").put("codes", KINDS.get(recKind.getValue())).put("from", from).put("to", to)), p -> {
            List<String[]> rows = new ArrayList<>();
            Map<String, double[]> agg = new LinkedHashMap<>();
            Map<String, String> aggMax = new LinkedHashMap<>();
            for (JsonNode n : p.list("items")) {
                long s = n.path("start").asLong();
                long e = n.path("end").asLong();
                long d = (e == 0 ? to : e) - s;
                String obj = n.path("region").asText() + "/" + n.path("target").asText() + " " + n.path("name").asText();
                String type = n.path("code").asText() + " " + n.path("kind").asText();
                String max = Double.isNaN(n.path("max").asDouble(Double.NaN)) || n.path("max").isNull() ? "—"
                        : String.format("%.2f %s", n.path("max").asDouble(), T.format(Instant.ofEpochMilli(n.path("maxT").asLong())));
                rows.add(new String[]{n.path("id").asText(), obj, type, T.format(Instant.ofEpochMilli(s)),
                        e == 0 ? "未结束" : T.format(Instant.ofEpochMilli(e)), AlarmPage.dur(d),
                        max, n.path("measure").asText().isEmpty() ? "未录入" : n.path("measure").asText() + "（" + n.path("handler").asText() + "）"});
                String k = obj + "|" + type;
                double[] a = agg.computeIfAbsent(k, x -> new double[3]);
                a[0]++;
                a[1] += d;
                if (!max.equals("—") && n.path("max").asDouble() > a[2]) {
                    a[2] = n.path("max").asDouble();
                    aggMax.put(k, max);
                }
            }
            recTable.setItems(FXCollections.observableArrayList(rows));
            List<String[]> sums = new ArrayList<>();
            agg.forEach((k, a) -> {
                String[] ks = k.split("\\|");
                sums.add(new String[]{ks[0], ks[1], String.valueOf((int) a[0]), AlarmPage.dur((long) a[1]), aggMax.getOrDefault(k, "—")});
            });
            recSum.setItems(FXCollections.observableArrayList(sums));
        });
    }

    // ===================================================================== 报表

    private VBox reportView() {
        repKind.getItems().setAll("analog 模拟量日（班）报表", "alarm 模拟量报警日（班）报表", "cut 模拟量断电日（班）报表",
                "feed 模拟量馈电异常日（班）报表", "fault 监控设备故障日（班）报表");
        repKind.setValue(repKind.getItems().get(0));
        shift.getItems().setAll("全天", "零点班 0:00～8:00", "八点班 8:00～16:00", "四点班 16:00～24:00");
        shift.setValue("全天");
        Button go = new Button("生成报表");
        go.getStyleClass().add("btn-primary");
        go.setOnAction(e -> loadReport());
        Button csv = new Button("导出 CSV");
        csv.setOnAction(e -> export("csv"));
        Button html = new Button("导出打印版（HTML）");
        html.setOnAction(e -> export("html"));
        HBox bar = new HBox(10, Ui.label("报表", "form-label"), repKind, Ui.label("日期", "form-label"), repDate, shift, go, csv, html);
        bar.setAlignment(Pos.CENTER_LEFT);
        repInfo.setWrapText(true);
        repTable.setPlaceholder(Ui.label("选择报表与日期后点击“生成报表”", "card-sub"));
        stretch(repTable);
        repTable.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);
        VBox card = Ui.card(null, null, Ui.cardHead("日（班）报表", "列项按 AQ 6201—2019 第5.6.14条；数据来自历史库的 5 分钟统计值与记录"), bar,
                repInfo, repTable);
        VBox box = new VBox(card);
        VBox.setVgrow(card, Priority.ALWAYS);
        return box;
    }

    private long[] range() {
        LocalDate d = repDate.getValue() == null ? LocalDate.now() : repDate.getValue();
        long day = d.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        int i = shift.getItems().indexOf(shift.getValue());
        return i <= 0 ? new long[]{day, day + 86_400_000L} : new long[]{day + (i - 1) * 8 * 3_600_000L, day + i * 8 * 3_600_000L};
    }

    void loadReport() {
        long[] r = range();
        String kind = repKind.getValue().split(" ")[0];
        query(c -> c.call(Packet.of("REPORT").put("kind", kind).put("from", r[0]).put("to", Math.min(r[1], System.currentTimeMillis()))),
                p -> {
                    JsonNode rep = p.node("report");
                    lastReport = rep;
                    repTable.getColumns().clear();
                    int k = 0;
                    for (JsonNode col : rep.path("columns")) {
                        final int idx = k++;
                        TableColumn<List<String>, String> c = new TableColumn<>(col.asText());
                        c.setPrefWidth(idx == 0 ? 130 : idx == 1 ? 160 : col.asText().length() > 5 ? 104 : 78);
                        c.setCellValueFactory(d -> new SimpleStringProperty(idx < d.getValue().size() ? d.getValue().get(idx) : ""));
                        repTable.getColumns().add(c);
                    }
                    List<List<String>> rows = new ArrayList<>();
                    for (JsonNode row : rep.path("rows")) {
                        List<String> cells = new ArrayList<>();
                        row.forEach(x -> cells.add(x.asText()));
                        rows.add(cells);
                    }
                    repTable.setItems(FXCollections.observableArrayList(rows));
                    StringBuilder notes = new StringBuilder();
                    rep.path("notes").forEach(n -> notes.append("；").append(n.asText()));
                    repInfo.setText(rep.path("title").asText() + "　统计时段 " + rep.path("period").asText() + "　依据 "
                            + rep.path("basis").asText() + notes);
                });
    }

    private void export(String fmt) {
        long[] r = range();
        String kind = repKind.getValue().split(" ")[0];
        query(c -> c.call(Packet.of("REPORT").put("kind", kind).put("from", r[0]).put("to", Math.min(r[1], System.currentTimeMillis()))
                .put("format", fmt)), p -> {
            try {
                Path dir = Path.of("runtime/reports/daily");
                Files.createDirectories(dir);
                Path f = dir.resolve(kind + "-" + repDate.getValue() + "-" + shift.getItems().indexOf(shift.getValue()) + "." + fmt);
                Files.writeString(f, p.str("content", ""), StandardCharsets.UTF_8);
                repInfo.setText("已导出：" + f.toAbsolutePath());
            } catch (IOException e) {
                repInfo.setText("导出失败：" + e.getMessage());
            }
        });
    }

    // ===================================================================== 遥控与备份

    private VBox controlView() {
        for (RegionConfig r : mine.regions()) {
            for (RelayConfig k : r.relays()) {
                relay.getItems().add(r.id() + "/" + k.id() + "  " + k.name());
            }
        }
        relay.setValue(relay.getItems().get(0));
        reason.setPromptText("原因（必填），如：瓦斯超限波及区域，按应急预案遥控断电");
        Button cut = new Button("遥控断电");
        cut.getStyleClass().add("btn-danger");
        cut.setOnAction(e -> remote(true));
        Button restore = new Button("遥控复电");
        restore.setOnAction(e -> remote(false));
        GridPane g = new GridPane();
        g.setHgap(10);
        g.setVgap(10);
        g.addRow(0, Ui.label("断电器", "form-label"), relay);
        g.addRow(1, Ui.label("原因", "form-label"), reason);
        GridPane.setHgrow(reason, Priority.ALWAYS);
        ctlInfo.setWrapText(true);
        Label note = Ui.label("AQ 6201—2019 第5.5.2.5条：地面中心站手动遥控断电/复电，具有操作权限管理和操作记录功能；第5.6.1条：控制须使用密码操作。"
                + "须以“调度主任”或“系统管理员”登录，执行前再次输入口令；甲烷未降到复电浓度时，分站就地逻辑仍保持断电。", "card-sub");
        note.setWrapText(true);
        note.setMinHeight(Region.USE_PREF_SIZE);
        VBox ctl = Ui.card(null, null, Ui.cardHead("手动遥控断电/复电", "命令经工作主机下发到分站，分站确认后执行", cut, restore), g, ctlInfo, note);
        Button bak = new Button("备份");
        bak.setOnAction(e -> backup());
        Button verify = new Button("主备校验");
        verify.setOnAction(e -> verify());
        histInfo.setWrapText(true);
        syncInfo.setWrapText(true);
        syncInfo.setMinHeight(Region.USE_PREF_SIZE);
        sealInfo.setWrapText(true);
        sealInfo.setMinHeight(Region.USE_PREF_SIZE);
        for (Button x : List.of(cut, restore, verify, bak)) {
            x.setMinWidth(Region.USE_PREF_SIZE);
        }
        VBox db = Ui.card(null, null, Ui.cardHead("历史库与备份", "AQ 6201 第5.5.11条数据备份；AQ 1029 第10.1.4条每 3 个月备份一次、保存 2 年", verify, bak),
                histInfo, syncInfo, sealInfo);
        VBox left = new VBox(16, ctl, db);
        left.setPrefWidth(480);
        left.setMinWidth(460);
        columns(ops, new String[]{"时间", "用户", "角色", "操作", "对象", "结果", "内容"},
                new double[]{86, 66, 80, 90, 58, 52, 270});
        VBox log = Ui.card(null, null, Ui.cardHead("操作记录", "第5.6.1条：登录、处置、台账、遥控、备份，含被拒绝的操作"), stretch(ops));
        HBox.setHgrow(log, Priority.ALWAYS);
        HBox body = new HBox(16, left, log);
        VBox box = new VBox(body);
        VBox.setVgrow(body, Priority.ALWAYS);
        return box;
    }

    private void remote(boolean cut) {
        String rel = relay.getValue();
        String why = reason.getText().strip();
        if (!ctx.api.loggedIn()) {
            ctlInfo.setText("请先在左下角登录");
            return;
        }
        if (why.isEmpty()) {
            ctlInfo.setText("请填写遥控原因");
            return;
        }
        LoginDialog.ask("遥控确认", "确认" + (cut ? "遥控断电 " : "遥控复电 ") + rel + "：请再次输入口令", ctx.api.user(), false)
                .ifPresent(c -> remote(rel, cut, why, c[1]));
    }

    /** 下发遥控命令（界面与截图共用）。 */
    void remote(String rel, boolean cut, String why, String password) {
        String[] rr = rel.split("\\s+")[0].split("/");
        query(c -> c.call(ctx.api.auth(c, Packet.of("REMOTE_CONTROL").put("region", Integer.parseInt(rr[0])).put("relay", rr[1])
                .put("cut", cut).put("reason", why).put("password", password))), p -> {
            ctlInfo.setText("✓ 已下发" + (cut ? "遥控断电" : "遥控复电") + "命令：" + rel);
            refreshControl();
        });
    }

    private void backup() {
        query(c -> c.call(ctx.api.auth(c, Packet.of("BACKUP"))), p -> {
            histInfo.setText("✓ 已备份到 " + p.str("file", "") + "（" + p.num("bytes", 0) / 1024 + " KB）");
            refreshControl();
        });
    }

    /** 主备历史库一致性校验（第5.5.9条双机热备份、第5.6.6条防止修改存储内容）：在工作主机上发起，只比对不改写。 */
    void verify() {
        syncInfo.setText("正在与对端主机比对最近 2 小时的历史库……");
        query(c -> c.call(Packet.of("HIST_VERIFY").put("hours", 2)), p -> {
            JsonNode v = p.node("verify");
            boolean ok = v != null && v.path("mismatched").asInt() == 0;
            syncInfo.setText((ok ? "✓ 主备一致：" : "⚠ 主备不一致：") + p.str("summary", "")
                    + "（按 10 分钟分段比对条数与 SHA-256 摘要；备用主机每 2s 增量复制，每分钟自动校验并按工作主机补齐）");
        });
    }

    private void refreshControl() {
        query(c -> {
            Packet o = c.call(Packet.of("OPLOG").put("from", 0));
            Packet i = c.call(Packet.of("HIST_INFO"));
            if (o.isOk() && i.isOk()) {
                o.putNode("info", i.node("counts")).put("dir", i.str("dir", ""));
            }
            Packet sl = c.call(Packet.of("SEAL_STATUS"));
            if (o.isOk() && sl.isOk()) {
                o.putNode("seal", sl.node("seal"));
            }
            return o;
        }, p -> {
            List<String[]> rows = new ArrayList<>();
            for (JsonNode n : p.list("items")) {
                rows.add(new String[]{HMS.format(Instant.ofEpochMilli(n.path("t").asLong())), n.path("user").asText(), n.path("role").asText(),
                        OP_NAMES.getOrDefault(n.path("op").asText(), n.path("op").asText()), n.path("target").asText(), n.path("ok").asBoolean() ? "成功" : "拒绝",
                        n.path("detail").asText() + "（" + n.path("addr").asText() + "）"});
            }
            ops.setItems(FXCollections.observableArrayList(rows));
            JsonNode sl = p.node("seal");
            if (sl != null) {
                sealInfo.setText(!sl.path("enabled").asBoolean() ? "关键记录加密存档：未配置公钥（AQ 6201—2019 第5.5.4.2条）"
                        : (sl.path("chainOk").asBoolean() && sl.path("anchorsBad").asLong() == 0 ? "✓ " : "⚠ ")
                        + "关键记录加密存档（第5.5.4.2条）：超限报警、断电、馈电异常记录 " + sl.path("entries").asLong()
                        + " 份快照，RSA-3072 加密，公钥指纹 " + sl.path("key").asText() + "；哈希链：" + sl.path("chainDetail").asText()
                        + "；链头 " + sl.path("headHash").asText().substring(0, Math.min(16, sl.path("headHash").asText().length()))
                        + "…，已写入操作记录 " + sl.path("anchors").asLong() + " 处，不一致 " + sl.path("anchorsBad").asLong() + " 处");
            }
            JsonNode i = p.node("info");
            if (i != null && histInfo.getText().isEmpty() || i != null && !histInfo.getText().startsWith("✓")) {
                histInfo.setText("历史库 " + p.str("dir", "") + "：原始值 " + i.path("samples").asLong() + " 行（保存 " + i.path("rawDays").asLong()
                        + " 天），5 分钟统计值 " + i.path("stats").asLong() + " 行、报警断电等记录 " + i.path("records").asLong()
                        + " 条、操作记录 " + i.path("oplog").asLong() + " 条（保存 " + i.path("recordDays").asLong() + " 天）");
            }
        });
    }

    @Override
    public void refresh() {
        // 第一次显示时自动查询一次曲线、记录和报表，之后按需查询，不随数据刷新
        if (!autoLoaded) {
            autoLoaded = true;
            loadCurve();
            loadRecords();
            loadReport();
        }
    }
}
