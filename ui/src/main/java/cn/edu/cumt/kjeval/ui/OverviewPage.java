package cn.edu.cumt.kjeval.ui;

import com.fasterxml.jackson.databind.JsonNode;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/** 监控总览：指标卡、井下区域地图（按指派网段排列）、事件动态，以及打开智慧大屏的入口。 */
final class OverviewPage implements Page {
    /** 界面事件列表项。 */
    private record CenterEvent(long t, String kind, int region, String text) {
    }

    private final AppContext ctx;
    private final IntConsumer onPickRegion;
    private final Supplier<Path> reportPath;
    private final Label statOnline = new Label("-");
    private final Label statAlarm = new Label("-");
    private final Label statCut = new Label("-");
    private final Label statHost = new Label("-");
    private final RegionMap regionMap = new RegionMap();
    private final VBox eventList = new VBox(8);
    private final List<CenterEvent> recentEvents = new ArrayList<>();
    /** 事件筛选：0 全部、1 报警、2 控制、3 通信。 */
    private int filter;
    private final Label dutyPill = Ui.pill("", Ui.Tone.BLUE);

    OverviewPage(AppContext ctx, IntConsumer onPickRegion, Supplier<Path> reportPath) {
        this.ctx = ctx;
        this.onPickRegion = onPickRegion;
        this.reportPath = reportPath;
    }

    @Override
    public VBox view() {
        HBox stats = new HBox(16, Ui.stat("fth-wifi", Ui.Tone.GREEN, statOnline, "在线分站"),
                Ui.stat("fth-alert-triangle", Ui.Tone.AMBER, statAlarm, "报警中的测点"),
                Ui.stat("fth-power", Ui.Tone.RED, statCut, "断电中的断电器"),
                Ui.stat("fth-server", Ui.Tone.BLUE, statHost, "工作主机"));
        regionMap.setOnPick(onPickRegion::accept);
        VBox mapCard = Ui.card(null, null, Ui.cardHead("井下区域地图",
                "指派网段 172.22.17～36：核心区 1 个 + 井下区域 19 个（已部署 " + ctx.mine.regions().size()
                        + " 个分站），点击方块查看实时曲线"), regionMap);
        HBox.setHgrow(mapCard, Priority.ALWAYS);
        ScrollPane sp = new ScrollPane(eventList);
        sp.setFitToWidth(true);
        HBox tabs = Ui.segmented(List.of("全部", "报警", "控制", "通信"), i -> {
            filter = i;
            renderEvents();
        });
        VBox events = Ui.card(null, null, Ui.cardHead("事件动态", "报警、断电、通信、续传、热备、对时、处置"), tabs, sp);
        VBox.setVgrow(sp, Priority.ALWAYS);
        events.setPrefWidth(360);
        events.setMinWidth(330);
        HBox body = new HBox(16, mapCard, events);
        VBox content = new VBox(16, stats, body);
        VBox.setVgrow(body, Priority.ALWAYS);
        Button screen = new Button("打开智慧大屏");
        screen.getStyleClass().add("btn-primary");
        screen.setOnAction(e -> new BigScreen(ctx.mine, ctx.api, reportPath.get()).show());
        Ui.setPill(dutyPill, "当班 " + BigScreen.shift(LocalTime.now()).substring(0, 3) + " · 心跳 500 ms · 轮询 "
                + ctx.mine.pollMs() / 1000.0 + " s", Ui.Tone.BLUE);
        return AppShell.page(Ui.pageHeader("监控总览", "仿真 KJ 安全监控系统运行状态，数据每 2 秒刷新", ctx.toast, dutyPill, screen), content);
    }

    @Override
    public void onData(LiveData d) {
        regionMap.update(d.regions(), d.statusA() == null ? null : d.statusA().header(),
                d.statusB() == null ? null : d.statusB().header());
        statHost.setText(d.role());
        JsonNode regions = d.regions();
        if (regions != null) {
            int online = 0;
            int alarm = 0;
            int cut = 0;
            int n = 0;
            for (JsonNode r : regions) {
                n++;
                online += r.path("online").asBoolean() ? 1 : 0;
                for (JsonNode p : r.get("points")) {
                    alarm += (p.path("status").asInt() & 1) != 0 ? 1 : 0;
                }
                for (JsonNode k : r.get("relays")) {
                    cut += k.path("power").asBoolean() ? 0 : 1;
                }
            }
            Anim.number(statOnline, online + " / " + n);
            Anim.number(statAlarm, String.valueOf(alarm));
            Anim.number(statCut, String.valueOf(cut));
        }
        if (d.events() != null) {
            for (JsonNode e : d.events()) {
                recentEvents.add(0, new CenterEvent(e.get("t").asLong(), e.get("kind").asText(), e.get("region").asInt(),
                        e.get("text").asText()));
            }
            while (recentEvents.size() > 40) {
                recentEvents.remove(recentEvents.size() - 1);
            }
            renderEvents();
        }
    }

    /** 报警：报警与知识库告警；控制：遥控与异地断电、处置、操作审计、台账、备份；通信：通信、续传、对时、主备、上传、历史库同步。 */
    private boolean matches(CenterEvent e) {
        return switch (filter) {
            case 1 -> e.kind().equals("报警") || e.kind().equals("知识库");
            case 2 -> List.of("控制", "处置", "审计", "台账", "备份").contains(e.kind());
            case 3 -> List.of("通信", "续传", "对时", "热备", "上传", "历史库").contains(e.kind());
            default -> true;
        };
    }

    private void renderEvents() {
        eventList.getChildren().clear();
        for (CenterEvent e : recentEvents) {
            if (!matches(e)) {
                continue;
            }
            Ui.Tone tone = switch (e.kind()) {
                case "报警" -> e.text().contains("结束") ? Ui.Tone.GREEN : e.text().contains("断电") || e.text().contains("不通")
                        ? Ui.Tone.RED : Ui.Tone.AMBER;
                case "通信" -> e.text().contains("不通") ? Ui.Tone.RED : Ui.Tone.GREEN;
                case "热备", "控制", "对时" -> Ui.Tone.BLUE;
                case "处置" -> Ui.Tone.GREEN;
                default -> Ui.Tone.GRAY;
            };
            Label text = Ui.label(e.text(), "tile-who");
            text.setWrapText(true);
            HBox head = new HBox(8, Ui.pill(e.kind(), tone), Ui.label(LocalTime.ofInstant(Instant.ofEpochMilli(e.t()),
                    ZoneId.systemDefault()).withNano(0) + (e.region() > 0 ? " · 区域" + e.region() : ""), "hint"));
            head.setAlignment(Pos.CENTER_LEFT);
            eventList.getChildren().add(new VBox(4, head, text));
        }
    }
}
