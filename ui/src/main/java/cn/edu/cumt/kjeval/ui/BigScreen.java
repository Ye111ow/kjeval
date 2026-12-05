package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.eval.harness.ApiClient;
import cn.edu.cumt.kjeval.eval.harness.EvalReport;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.Thresholds;
import com.fasterxml.jackson.databind.JsonNode;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 智慧大屏（深色，按 1920×1080 设计，供调度中心大屏显示）：顶栏（主备、模式、当班班次、时钟）、指标行、
 * 井下区域态势与主备、联网上传状态；中栏为井下通风与安全监控一张图、关键测点曲线、指派网段通信矩阵；
 * 右栏为报警与联动事件、最近一次合规测评画像；底栏注明数据来源与依据。每 2 秒刷新。
 */
public final class BigScreen {
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy年MM月dd日 EEEE");

    /** 中栏三条关键测点曲线：区域、测点。 */
    private static final int[][] KEY = {{18, 0}, {19, 0}};

    private final MineConfig mine;
    private final Api api;
    private final Stage stage = new Stage();
    private final Scene scene;
    private final Label clock = Ui.label("", "screen-clock");
    private final Label date = Ui.label("", "screen-sub");
    private final Label dataTime = Ui.label("", "screen-sub");
    private final FlowPane hostPills = new FlowPane(8, 8);
    private final Label kOnline = new Label("-");
    /** 待处置的报警/异常记录数（规程第533条）。 */
    private final Label kPoints = new Label("-");
    private final Label kAlarm = new Label("-");
    private final Label kCut = new Label("-");
    private final Label kComm = new Label("-");
    private final Label kEval = new Label("-");
    private final VBox regionCards = new VBox(10);
    private final VBox hostCard = new VBox(8);
    private final List<TrendChart> charts = new ArrayList<>();
    private final List<Label> chartTitles = new ArrayList<>();
    private final GridPane miniMap = new GridPane();
    private final MineOverview overview;
    private final Label shiftPill = Ui.pill("", Ui.Tone.BLUE);
    private final VBox ticker = new VBox(8);
    private final VBox uploadBox = new VBox(6);
    private final ProfileChart evalChart = new ProfileChart();
    private final Label evalHead = Ui.label("", "card-sub");
    private final List<JsonNode> events = new ArrayList<>();
    private long eventCursor;
    private final ApiClient station18;

    private final Path reportPath;

    public BigScreen(MineConfig mine, Api api, Path reportPath) {
        this.mine = mine;
        this.api = api;
        this.reportPath = reportPath;
        this.station18 = new ApiClient(mine.topology().stationHost(18), mine.topology().stationTestPort(18));
        this.overview = new MineOverview(mine);
        evalChart.setTheme(ChartTheme.DARK);
        VBox content = body();
        content.getStyleClass().add("screen");
        content.setStyle("-fx-padding: 14 20 14 20;");
        VBox root = new VBox(topBar(), content);
        root.getStyleClass().add("screen-dark");
        VBox.setVgrow(content, Priority.ALWAYS);
        scene = new Scene(root, 1920, 1080);
        scene.getStylesheets().add(BigScreen.class.getResource("kjeval.css").toExternalForm());
        stage.setTitle("KJEval 智慧监测大屏");
        stage.setScene(scene);
    }

    public Scene scene() {
        return scene;
    }

    public void show() {
        stage.show();
        tick();
        refresh();
        Timeline clockLine = new Timeline(new KeyFrame(Duration.seconds(1), e -> tick()));
        clockLine.setCycleCount(Timeline.INDEFINITE);
        clockLine.play();
        Timeline data = new Timeline(new KeyFrame(Duration.seconds(2), e -> refresh()));
        data.setCycleCount(Timeline.INDEFINITE);
        data.play();
    }

    // ============================== 布局 ==============================

    private HBox topBar() {
        Label mark = new Label("KJ");
        mark.getStyleClass().add("brand-mark");
        VBox title = new VBox(2, Ui.label("矿井安全监控 · 通信可靠性智慧监测大屏", "screen-title"),
                Ui.label(mine.mineName() + " · " + mine.systemModel() + " · " + mine.regions().size() + " 个井下分站 · 巡检周期 "
                        + mine.pollMs() / 1000.0 + "s · " + (mine.topology().lab() ? "lab 模式：指派网段 172.22.17～172.22.36"
                        : "dev 模式：127.0.0.1（lab 模式绑定指派网段 172.22.17～36）"), "screen-sub"));
        HBox liveRow = new HBox(6, Anim.liveDot(Color.web("#059669")), clock);
        liveRow.setAlignment(Pos.CENTER_RIGHT);
        VBox time = new VBox(2, liveRow, date);
        time.setAlignment(Pos.CENTER_RIGHT);
        VBox right = new VBox(6, new HBox(8, hostPills, shiftPill), dataTime);
        right.setAlignment(Pos.CENTER_RIGHT);
        HBox bar = new HBox(16, mark, title, Ui.grow(), right, time);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("screen-bar");
        return bar;
    }

    private VBox body() {
        HBox kpis = new HBox(14,
                kpi(kOnline, "在线分站", "bar-green"),
                kpi(kPoints, "待处置报警/异常", "bar-amber"),
                kpi(kAlarm, "报警测点", "bar-amber"),
                kpi(kCut, "断电中的断电器", "bar-red"),
                kpi(kComm, "链路轮询成功率", "bar-blue"),
                kpi(kEval, "最近测评通过", "bar-green"));
        VBox left = new VBox(14, panel("井下区域态势", "最高甲烷浓度按《煤矿安全规程》(2025)表19判定", regionCards),
                panel("双机热备", "规程第527条：备机60s内投入", hostCard),
                panel("指派网段通信矩阵", "172.22.17 为地面核心区，18～36 为井下区域", miniMap));
        left.setPrefWidth(470);
        left.setMinWidth(470);

        VBox chartsBox = new VBox(8);
        for (int[] k : KEY) {
            Label t = Ui.label("", "card-title");
            TrendChart c = new TrendChart();
            c.setTheme(ChartTheme.DARK);
            c.setPrefHeight(120);
            c.setMinHeight(90);
            chartTitles.add(t);
            charts.add(c);
            VBox one = new VBox(2, t, c);
            VBox.setVgrow(c, Priority.ALWAYS);
            VBox.setVgrow(one, Priority.ALWAYS);
            chartsBox.getChildren().add(one);
        }
        VBox.setVgrow(chartsBox, Priority.ALWAYS);
        miniMap.setHgap(8);
        miniMap.setVgap(8);
        VBox chartsPanel = panel("关键测点实时曲线", "最近 10 分钟；虚线为报警、断电门限", chartsBox);
        VBox center = new VBox(14, panel("井下通风与安全监控一张图", "地面环网 → 主井 → 井下环网 → 各区域分站；支路红色虚线表示分站不通", overview),
                chartsPanel);
        VBox.setVgrow(chartsPanel, Priority.ALWAYS);
        HBox.setHgrow(center, Priority.ALWAYS);

        evalChart.prefWidthProperty().set(430);
        evalChart.setMinHeight(170);
        evalChart.setPrefHeight(230);
        VBox right = new VBox(14, panel("报警与联动事件", "实时滚动，最新在上", ticker),
                panel("联网上传", "安监总厅规划〔2016〕138号", uploadBox),
                panel("最近一次合规测评画像", null, evalHead, evalChart));
        right.setPrefWidth(480);
        right.setMinWidth(480);
        VBox.setVgrow(right.getChildren().get(2), Priority.ALWAYS);

        HBox main = new HBox(14, left, center, right);
        VBox.setVgrow(main, Priority.ALWAYS);
        Label foot = Ui.label("数据来源：区域18 为公开数据集回放（Kozielski 等，Methane，Mendeley Data DOI 10.17632/yd7vw4c5mk.1，CC BY 4.0，"
                + "波兰煤矿 2014-04-12 实测，阈值按我国规程判定）；区域19、20 为同一数据集其他通道的演示映射；一氧化碳、局扇开停为模拟值。"
                + "依据：《煤矿安全规程》(2025)第525～542条、AQ 6201—2019、安监总厅规划〔2016〕138号。", "screen-foot");
        foot.setWrapText(true);
        return new VBox(14, kpis, main, foot);
    }

    private static HBox kpi(Label value, String name, String bar) {
        Region accent = new Region();
        accent.getStyleClass().addAll("kpi-bar", bar);
        value.getStyleClass().add("kpi-value");
        HBox h = new HBox(14, accent, new VBox(2, value, Ui.label(name, "kpi-label")));
        h.getStyleClass().add("kpi");
        HBox.setHgrow(h, Priority.ALWAYS);
        h.setMaxWidth(Double.MAX_VALUE);
        return h;
    }

    private static VBox panel(String title, String sub, Node... content) {
        VBox head = new VBox(2, Ui.label(title, "panel-title"));
        if (sub != null) {
            head.getChildren().add(Ui.label(sub, "card-sub"));
        }
        VBox p = new VBox(10, head);
        p.getChildren().addAll(content);
        p.getStyleClass().add("card");
        p.setStyle("-fx-padding: 16; -fx-spacing: 10;");
        return p;
    }

    // ============================== 刷新 ==============================

    private void tick() {
        LocalDateTime now = LocalDateTime.now();
        clock.setText(now.format(CLOCK));
        date.setText(now.format(DATE));
        Ui.setPill(shiftPill, "当班 " + shift(now.toLocalTime()), Ui.Tone.BLUE);
    }

    /** 三班制（与日（班）报表一致）：零点班 0～8 时、八点班 8～16 时、四点班 16～24 时。 */
    static String shift(LocalTime t) {
        int h = t.getHour();
        return h < 8 ? "零点班 00:00～08:00" : h < 16 ? "八点班 08:00～16:00" : "四点班 16:00～24:00";
    }

    private void refresh() {
        api.run(() -> {
            Map<String, Object> m = new HashMap<>();
            Packet a = api.centerA().tryCall(Packet.of("STATUS"));
            Packet b = api.centerB().tryCall(Packet.of("STATUS"));
            m.put("A", a);
            m.put("B", b);
            ApiClient act = a != null && a.node("active").asBoolean() ? api.centerA()
                    : b != null && b.node("active").asBoolean() ? api.centerB() : null;
            if (act != null) {
                m.put("status", act == api.centerA() ? a : b);
                m.put("snap", act.call(Packet.of("SNAPSHOT")).orThrow());
                m.put("events", act.call(Packet.of("EVENTS").put("since", eventCursor)).orThrow());
                List<Packet> series = new ArrayList<>();
                for (int[] k : KEY) {
                    RegionConfig r = mine.region(k[0]);
                    series.add(act.call(Packet.of("SERIES").put("region", k[0]).put("point", r.points().get(k[1]).id())
                            .put("seconds", 600)).orThrow());
                }
                m.put("series", series);
                m.put("dir", act.call(Packet.of("UPLOAD_DIR")).orThrow().str("dir"));
                int todo = 0;
                for (JsonNode n : act.call(Packet.of("ALARMS").put("since", 0)).orThrow().node("items")) {
                    todo += n.path("handledAt").asLong() > 0 ? 0 : 1;
                }
                m.put("todo", todo);
            }
            Packet st = station18.tryCall(Packet.of("STATE"));
            if (st != null && st.isOk()) {
                m.put("dataTime", st.node("state").path("dataTime").asText());
            }
            m.put("report", reportPath != null && Files.exists(reportPath) ? Json.read(reportPath, EvalReport.class) : latestReport());
            return m;
        }, this::apply);
    }

    @SuppressWarnings("unchecked")
    private void apply(Map<String, Object> m) {
        if (m.get("todo") instanceof Integer todo) {
            Anim.number(kPoints, String.valueOf(todo));
        }
        Packet a = (Packet) m.get("A");
        Packet b = (Packet) m.get("B");
        hostPills.getChildren().setAll(host("主机A", a), host("主机B", b), Ui.pill("模式 " + mine.mode(), Ui.Tone.BLUE));
        hostPills.setAlignment(Pos.CENTER_RIGHT);
        dataTime.setText(m.containsKey("dataTime") ? "回放数据时间 " + m.get("dataTime") : "");
        hostCard.getChildren().setAll(hostRow("主机A", mine.topology().centerHost('A') + ":" + mine.topology().centerApiPort('A'), a),
                hostRow("主机B", mine.topology().centerHost('B') + ":" + mine.topology().centerApiPort('B'), b));
        Packet snap = (Packet) m.get("snap");
        Packet status = (Packet) m.get("status");
        if (snap != null) {
            applySnapshot(snap.node("regions"));
        }
        overview.update(snap == null ? null : snap.node("regions"), a != null, a != null && a.node("active").asBoolean(),
                b != null, b != null && b.node("active").asBoolean());
        if (status != null) {
            long polls = 0;
            long fails = 0;
            for (JsonNode s : status.list("stations")) {
                polls += s.path("polls").asLong();
                fails += s.path("failures").asLong();
            }
            kComm.setText(polls + fails == 0 ? "—" : String.format("%.1f%%", 100.0 * polls / (polls + fails)));
        }
        Packet ev = (Packet) m.get("events");
        if (ev != null) {
            for (JsonNode e : ev.list("items")) {
                eventCursor = Math.max(eventCursor, e.get("id").asLong());
                events.add(0, e);
            }
            while (events.size() > 80) {
                events.remove(events.size() - 1);
            }
            renderTicker();
        }
        List<Packet> series = (List<Packet>) m.get("series");
        if (series != null) {
            for (int i = 0; i < KEY.length; i++) {
                RegionConfig r = mine.region(KEY[i][0]);
                PointConfig p = r.points().get(KEY[i][1]);
                List<double[]> pts = new ArrayList<>();
                for (JsonNode n : series.get(i).node("points")) {
                    pts.add(new double[]{n.get("t").asDouble(), n.get("v").isNull() ? Double.NaN : n.get("v").asDouble()});
                }
                Thresholds t = p.thresholds();
                chartTitles.get(i).setText(r.name() + " · " + p.name().replace(r.name().substring(0, 5), "") + "（" + p.location()
                        + "，报警≥" + t.alarm() + "%，断电≥" + t.cut() + "%）");
                charts.get(i).set(List.of(new TrendChart.Series(p.name(), ChartTheme.DARK.series()[i], pts)), t.alarm(), t.cut(), "%CH4");
            }
        }
        applyUpload((String) m.get("dir"));
        EvalReport rep = (EvalReport) m.get("report");
        if (rep != null) {
            kEval.setText(rep.passed() + " / " + rep.total());
            evalHead.setText(rep.profile() + " · " + rep.startedAt() + " · 用时 " + rep.durationMs() / 1000 + " 秒");
            evalChart.setSeries(null, List.of(new ProfileChart.Series("通过率", rep.byCategory())));
        }
    }

    private void applySnapshot(JsonNode regions) {
        int online = 0;
        int alarm = 0;
        int cut = 0;
        Map<Integer, JsonNode> byId = new HashMap<>();
        regionCards.getChildren().clear();
        for (JsonNode r : regions) {
            byId.put(r.get("region").asInt(), r);
            boolean on = r.path("online").asBoolean();
            online += on ? 1 : 0;
            double max = Double.NaN;
            String maxName = "";
            boolean ra = false;
            for (JsonNode p : r.get("points")) {
                if ((p.path("status").asInt() & 1) != 0) {
                    alarm++;
                    ra = true;
                }
                double v = p.path("value").asDouble();
                if ("%CH4".equals(p.path("unit").asText()) && !Double.isNaN(v) && (Double.isNaN(max) || v > max)) {
                    max = v;
                    maxName = p.path("location").asText();
                }
            }
            FlowPane relays = new FlowPane(6, 6);
            boolean rc = false;
            for (JsonNode k : r.get("relays")) {
                boolean power = k.path("power").asBoolean();
                rc |= !power;
                cut += power ? 0 : 1;
                relays.getChildren().add(Ui.pill(k.path("id").asText() + (power ? " 供电" : " 断电"), power ? Ui.Tone.GREEN : Ui.Tone.RED));
            }
            HBox head = new HBox(8, Ui.label(r.path("name").asText(), "card-title"), Ui.grow(),
                    !on ? Ui.pill("分站不通", Ui.Tone.RED) : rc ? Ui.pill("断电", Ui.Tone.RED)
                            : ra ? Ui.pill("报警", Ui.Tone.AMBER) : Ui.pill("正常", Ui.Tone.GREEN));
            head.setAlignment(Pos.CENTER_LEFT);
            HBox value = new HBox(6, Ui.label(Double.isNaN(max) ? "—" : String.format("%.2f", max), "region-value"),
                    Ui.label("%CH4 · " + maxName, "card-sub"));
            value.setAlignment(Pos.BASELINE_LEFT);
            value.getChildren().forEach(n -> ((Label) n).setMinWidth(Region.USE_PREF_SIZE));
            value.setMinWidth(Region.USE_PREF_SIZE);
            relays.setAlignment(Pos.CENTER_RIGHT);
            relays.setPrefWrapLength(160);
            HBox meta = new HBox(8, value, Ui.grow(), relays);
            meta.setAlignment(Pos.CENTER_LEFT);
            VBox card = new VBox(head, Ui.label(mine.topology().stationHost(r.get("region").asInt()) + ":" + mine.topology().stationDataPort(r.get("region").asInt())
                    + " · 分站" + r.path("station").asText(), "hint"),
                    meta);
            card.getStyleClass().add("region-card");
            if (!on || rc) {
                card.getStyleClass().add("state-red");
            } else if (ra) {
                card.getStyleClass().add("state-amber");
            }
            regionCards.getChildren().add(card);
        }
        Anim.number(kOnline, online + " / " + regions.size());

        Anim.number(kAlarm, String.valueOf(alarm));
        Anim.number(kCut, String.valueOf(cut));
        miniMap.getChildren().clear();
        for (int i = 0; i < 20; i++) {
            int net = 17 + i;
            Label netLabel = Ui.label("." + net, "mini-net");
            netLabel.setMinWidth(Region.USE_PREF_SIZE);
            HBox t = new HBox(6, netLabel);
            t.setAlignment(Pos.CENTER_LEFT);
            t.getStyleClass().add("mini-tile");
            JsonNode r = byId.get(net);
            if (net == 17) {
                t.getChildren().add(Ui.label("核心", "mini-text"));
                t.getStyleClass().add("mini-core");
            } else if (r == null) {
                t.getChildren().add(Ui.label("预留", "mini-text"));
            } else {
                boolean bad = !r.path("online").asBoolean();
                boolean anyCut = false;
                for (JsonNode k : r.get("relays")) {
                    anyCut |= !k.path("power").asBoolean();
                }
                String nm = r.path("name").asText().replaceAll("^\\d+", "");
                t.getChildren().add(Ui.label(nm.length() > 2 ? nm.substring(0, 2) : nm, "mini-text"));
                t.getStyleClass().add(bad || anyCut ? "mini-bad" : "mini-ok");
            }
            GridPane.setHgrow(t, Priority.ALWAYS);
            t.setMaxWidth(Double.MAX_VALUE);
            miniMap.add(t, i % 5, i / 5);
        }
    }

    private static Label host(String name, Packet s) {
        if (s == null) {
            return Ui.pill(name + " 离线", Ui.Tone.RED);
        }
        return s.node("active").asBoolean() ? Ui.pill(name + " 工作中", Ui.Tone.GREEN) : Ui.pill(name + " 热备", Ui.Tone.GRAY);
    }

    private static HBox hostRow(String name, String ip, Packet s) {
        Label state = host(name, s);
        String since = "";
        if (s != null && s.node("active").asBoolean() && s.num("activeSince", 0) > 0) {
            since = "自 " + LocalTime.ofInstant(Instant.ofEpochMilli(s.num("activeSince", 0)), ZoneId.systemDefault())
                    .withNano(0) + " 起工作";
        } else if (s != null) {
            since = "监听心跳，判定时间 3s";
        } else {
            since = "无响应";
        }
        HBox h = new HBox(10, Ui.label(name, "card-title"), Ui.label(ip, "hint"), Ui.grow(), Ui.label(since, "card-sub"), state);
        h.setAlignment(Pos.CENTER_LEFT);
        return h;
    }

    private void renderTicker() {
        ticker.getChildren().clear();
        for (JsonNode e : events) {
            String kind = e.get("kind").asText();
            String text = e.get("text").asText();
            if (kind.equals("知识库") || kind.equals("审计")) {
                continue;                       // 大屏只显示报警与联动；知识库告警和操作审计在桌面端查看
            }
            if (ticker.getChildren().size() >= 4) {
                break;
            }
            Ui.Tone tone = switch (kind) {
                case "报警" -> text.contains("结束") ? Ui.Tone.GREEN : text.contains("断电") ? Ui.Tone.RED : Ui.Tone.AMBER;
                case "通信" -> text.contains("不通") ? Ui.Tone.RED : Ui.Tone.GREEN;
                case "热备", "控制", "续传" -> Ui.Tone.BLUE;
                default -> Ui.Tone.GRAY;
            };
            int region = e.get("region").asInt();
            HBox head = new HBox(8, Ui.pill(kind, tone), Ui.label(LocalTime.ofInstant(Instant.ofEpochMilli(e.get("t").asLong()),
                    ZoneId.systemDefault()).withNano(0) + (region > 0 ? " · 区域" + region : ""), "hint"));
            head.setAlignment(Pos.CENTER_LEFT);
            Label t = Ui.label(text, "tile-who");
            t.setWrapText(true);
            VBox row = new VBox(head, t);
            row.getStyleClass().add("ticker-row");
            ticker.getChildren().add(row);
        }
    }

    private void applyUpload(String dir) {
        uploadBox.getChildren().clear();
        if (dir == null) {
            uploadBox.getChildren().add(Ui.label("工作主机不可用", "card-sub"));
            return;
        }
        try (Stream<Path> s = Files.list(Path.of(dir))) {
            List<Path> files = s.filter(p -> p.toString().endsWith(".TXT")).toList();
            Map<String, Long> count = new HashMap<>();
            String latest = "";
            for (Path f : files) {
                String n = f.getFileName().toString();
                String type = n.substring(21, 25);
                count.merge(type, 1L, Long::sum);
                if (n.contains("_SSSJ_") && n.compareTo(latest) > 0) {
                    latest = n;
                }
            }
            String last = latest.isEmpty() ? "—" : latest.substring(26, 28 + 12).replaceAll("(\\d{4})(\\d{2})(\\d{2})(\\d{2})(\\d{2})(\\d{2})",
                    "$4:$5:$6");
            FlowPane pills = new FlowPane(6, 6);
            for (String[] t : new String[][]{{"CDDY", "测点定义"}, {"SSSJ", "实时"}, {"KGBH", "开关量变化"}, {"YCBJ", "报警异常"}, {"WFSJ", "五分钟"}}) {
                pills.getChildren().add(Ui.pill(t[1] + " " + count.getOrDefault(t[0], 0L), count.containsKey(t[0]) ? Ui.Tone.BLUE : Ui.Tone.GRAY));
            }
            HBox lastRow = new HBox(8, Ui.label("最新实时数据文件", "card-sub"), Ui.grow(), Ui.label(last, "card-title"),
                    Ui.pill("生成周期 10s", Ui.Tone.GREEN));
            lastRow.setAlignment(Pos.CENTER_LEFT);
            uploadBox.getChildren().addAll(lastRow, pills);
        } catch (Exception e) {
            uploadBox.getChildren().add(Ui.label("读取上传目录失败：" + e.getMessage(), "card-sub"));
        }
    }

    private static EvalReport latestReport() {
        Path dir = Path.of("runtime/reports");
        if (!Files.isDirectory(dir)) {
            return null;
        }
        try (Stream<Path> s = Files.list(dir)) {
            Path p = s.filter(f -> f.toString().endsWith(".json")).max(Comparator.comparingLong(f -> f.toFile().lastModified()))
                    .orElse(null);
            return p == null ? null : Json.read(p, EvalReport.class);
        } catch (Exception e) {
            return null;
        }
    }
}
