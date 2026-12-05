package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Args;
import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.datasource.hw.HwConfig;
import cn.edu.cumt.kjeval.eval.harness.ApiClient;
import cn.edu.cumt.kjeval.kj.center.DemoAccounts;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * KJEval 测评平台桌面端。本类只负责外壳：创建各页面、组织导航分组、每 2 秒从中心站取一次数据分发给所有页面，
 * 并刷新当前可见页面的附加数据。页面分四组：
 * 监测（总览、实时、工作面孪生、网络孪生）、运维（报警处置、闭锁测试台账、安全监控知识库）、
 * 测评（链路与故障注入、测评任务、检测报告、容量测评）、数据（联网上传、设备接入、数据来源与规则）。
 * 启动参数：--config 配置 [--report 报告.json] [--compare 对比报告.json] [--ledger 台账.json] [--capacity 容量结果.json]
 * [--shots 截图目录] [--screen true]
 */
public final class KjEvalApp extends Application {
    private final List<Page> pages = new ArrayList<>();
    private AppContext ctx;
    private Scene scene;
    private Args args;
    private long eventCursor;
    private int visible;
    private OverviewPage overview;
    private RealtimePage realtime;
    private FaceTwinPage faceTwin;
    private Tunnel3DPage tunnel3d;
    private DeviceTwinPage devTwin;
    private AcceptancePage acceptance;
    private CasesPage cases;
    private AlarmPage alarm;
    private LockPage lock;
    private ReportPage report;
    private UploadPage upload;
    private DevicePage device;
    private HistoryPage history;
    private final AlarmSound sound = new AlarmSound();
    private KnowledgePage knowledge;
    private LinkPage link;
    private EvalPage evalPage;
    private CapacityPage capacity;

    @Override
    public void start(Stage stage) throws Exception {
        // 控件底座主题：AtlantaFX Primer Light（MIT），其上叠加本平台样式表
        Application.setUserAgentStylesheet(new atlantafx.base.theme.PrimerLight().getUserAgentStylesheet());
        args = Args.parse(getParameters().getRaw().toArray(new String[0]));
        MineConfig mine = Json.read(Path.of(args.get("config", "config/mine-dev.json")), MineConfig.class);
        Label toast = Ui.label("", "page-sub");
        AppShell shell = new AppShell("测评平台");
        ctx = new AppContext(mine, new Api(mine, e -> toast.setText("通信失败：" + e)), toast, shell, stage);
        shell.setConnection("仿真矿井 " + mine.mineName(), "模式 " + mine.mode() + " · 巡检周期 " + mine.pollMs() + "ms · "
                + mine.regions().size() + " 个分站");

        report = new ReportPage(ctx);
        tunnel3d = new Tunnel3DPage(ctx, report::reportPath);
        devTwin = new DeviceTwinPage(ctx, report::reportPath);
        realtime = new RealtimePage(ctx);
        overview = new OverviewPage(ctx, id -> {
            realtime.selectRegion(id);
            select(pages.indexOf(realtime));
        }, report::reportPath);
        faceTwin = new FaceTwinPage(ctx);
        alarm = new AlarmPage(mine, ctx.api, toast);
        lock = new LockPage(mine, Path.of(args.get("ledger", "runtime/ledger/lock-tests.json")), toast);
        knowledge = new KnowledgePage(ctx, Path.of(args.get("kbBacktest", "runtime/kb/backtest.json")));
        link = new LinkPage(ctx);
        capacity = new CapacityPage(Path.of(args.get("capacity", "runtime/capacity/capacity-dev.json")));
        evalPage = new EvalPage(ctx, (r, p) -> {
            report.showReport(r, p);
            select(pages.indexOf(report));
        });
        upload = new UploadPage(ctx);
        HwConfig hw = HwConfig.empty();
        if (args.has("hardware")) {
            try {
                hw = HwConfig.load(Path.of(args.get("hardware")));
            } catch (Exception e) {
                toast.setText("硬件配置加载失败：" + e.getMessage());
            }
        }
        device = new DevicePage(ctx, hw);
        history = new HistoryPage(ctx);

        acceptance = new AcceptancePage(ctx, getHostServices());
        acceptance.setReportSink(report::showReport);
        shell.addSection("开始");
        add("fth-check-square", "演示与验收", acceptance);
        String demoUser = args.get("user", "diaodu");
        String demoPassword = args.get("password", System.getenv("KJ_PASSWORD"));
        if (demoPassword == null) {
            demoPassword = DemoAccounts.password(demoUser);
        }
        cases = new CasesPage(ctx, getHostServices(), mine.mode(), args.get("hardware"), demoUser, demoPassword);
        add("fth-clipboard", "验收案例", cases);
        shell.addSection("监测");
        add("fth-grid", "监控总览", overview);
        add("fth-activity", "实时监测", realtime);
        add("fth-layers", "工作面孪生", faceTwin);
        add("fth-globe", "网络孪生", new NetTwinPage(ctx));
        add("fth-box", "巷道三维孪生", tunnel3d);
        add("fth-monitor", "设备三维孪生", devTwin);
        shell.addSection("运维");
        add("fth-bell", "报警处置", alarm);
        add("fth-clock", "历史与报表", history);
        add("fth-shield", "闭锁测试台账", lock);
        add("fth-book-open", "安全监控知识库", knowledge);
        shell.addSection("测评");
        add("fth-share-2", "链路与故障注入", link);
        add("fth-play-circle", "测评任务", evalPage);
        add("fth-file-text", "检测报告", report);
        add("fth-bar-chart-2", "容量测评", capacity);
        shell.addSection("数据");
        add("fth-upload-cloud", "联网上传", upload);
        add("fth-cpu", "设备接入", device);
        add("fth-database", "数据来源与规则", new SourcePage(mine));
        Map<String, Page> byName = Map.of("监控总览", overview, "巷道三维孪生", tunnel3d, "设备三维孪生", devTwin, "链路与故障注入", link,
                "检测报告", report, "报警处置", alarm);
        acceptance.setNavigator(name -> {
            Page pg = byName.get(name);
            if (pg != null) {
                select(pages.indexOf(pg));
            }
        });
        shell.setOnSwitch(i -> {
            visible = i;
            pages.get(i).refresh();
        });

        scene = new Scene(shell, 1480, 920);
        scene.getStylesheets().add(getClass().getResource("kjeval.css").toExternalForm());
        stage.setTitle("KJEval 矿井安全监控网络仿真与通信可靠性测评平台");
        stage.setScene(scene);
        stage.setOnCloseRequest(e -> device.close());
        stage.show();
        ctx.shell.setUser("", this::userClick);
        if (args.has("user") && !demoPassword.isBlank()) {
            doLogin(demoUser, demoPassword);
        }
        Path rp = Path.of(args.get("report", "runtime/reports/compliant.json"));
        if (Files.exists(rp)) {
            report.loadReport(rp);
            // 默认与缺陷配置的报告对比（样例数据见 samples/，首次启动时复制到 runtime/reports/）
            Path cp = Path.of(args.get("compare", "runtime/reports/defect.json"));
            if (!args.has("shots") && Files.exists(cp)) {
                report.compareWith(cp);
            }
        }
        tick();
        Timeline t = new Timeline(new KeyFrame(Duration.seconds(2), e -> tick()));
        t.setCycleCount(Timeline.INDEFINITE);
        t.play();
        if (args.has("screen")) {
            BigScreen big = new BigScreen(mine, ctx.api, report.reportPath());
            big.show();
            if (args.has("shots")) {
                new Shots(big.scene(), args.get("shots")).step(null, 8000, "screen-1.png").step(null, 6000, "screen-2.png").run();
            }
            return;
        }
        if (args.has("shots")) {
            shots();
        }
    }

    /** 用户区按钮：未登录时弹出登录框，已登录时注销。 */
    private void userClick() {
        if (ctx.api.loggedIn()) {
            ctx.api.run(() -> {
                ctx.api.logout();
                return "";
            }, v -> ctx.shell.setUser("", this::userClick));
            return;
        }
        LoginDialog.ask("登录", "操作权限管理（AQ 6201 第5.6.1条）：报警处置、台账录入、遥控断电/复电、数据备份须登录", "", true)
                .ifPresent(c -> doLogin(c[0], c[1]));
    }

    private void doLogin(String user, String password) {
        ctx.api.run(() -> {
            try {
                return ctx.api.login(user, password);
            } catch (IOException e) {
                return "✕" + e.getMessage();
            }
        }, label -> {
            if (label.startsWith("✕")) {
                ctx.toast.setText("登录失败：" + label.substring(1));
                ctx.shell.setUser("", this::userClick);
            } else {
                ctx.toast.setText("已登录：" + label);
                ctx.shell.setUser(label, this::userClick);
            }
        });
    }

    private void add(String icon, String name, Page page) {
        pages.add(page);
        ctx.shell.addPage(icon, name, page.view());
    }

    private void select(int index) {
        ctx.shell.select(index);
    }

    /** 取一次中心站数据分发给所有页面，再刷新当前可见页面。 */
    private void tick() {
        ctx.api.run(() -> {
            Packet a = ctx.api.centerA().tryCall(Packet.of("STATUS"));
            Packet b = ctx.api.centerB().tryCall(Packet.of("STATUS"));
            ApiClient act = a != null && a.node("active").asBoolean() ? ctx.api.centerA()
                    : b != null && b.node("active").asBoolean() ? ctx.api.centerB() : null;
            Packet snap = act == null ? null : act.call(Packet.of("SNAPSHOT")).orThrow();
            Packet ev = act == null ? null : act.call(Packet.of("EVENTS").put("since", eventCursor)).orThrow();
            String role = act == null ? "无" : act == ctx.api.centerA() ? "主机 A" : "主机 B";
            return new LiveData(a, b, snap, ev == null ? null : ev.node("items"), role);
        }, d -> {
            if (d.events() != null) {
                d.events().forEach(e -> eventCursor = Math.max(eventCursor, e.get("id").asLong()));
            }
            if (d.regions() != null) {
                ctx.lastRegions = d.regions();
            }
            int n = sound.update(d.regions());
            ctx.shell.setAlarm(n, sound.ringing(), () -> {
                sound.silence();
                ctx.shell.setAlarm(n, false, sound::silence);
            });
            pages.forEach(p -> p.onData(d));
            pages.get(visible).refresh();
        });
    }

    private void shots() {
        int iTwin = pages.indexOf(faceTwin);
        Shots s = new Shots(scene, args.get("shots"));
        if (args.has("shots-only") && args.get("shots-only").equals("pages")) {
            // 逐页截图，不做任何操作（检查各页打开时的内容）
            for (int i = 0; i < pages.size(); i++) {
                int k = i;
                s.step(() -> select(k), 4000, String.format("p%02d.png", k));
            }
            s.run();
            return;
        }
        if (args.has("shots-only") && args.get("shots-only").equals("cases")) {
            // 运行案例 1（通信中断时就地断电），结束后截图
            s.step(() -> select(pages.indexOf(cases)), 4000, "k21a-cases.png")
                    .step(() -> cases.runCase("1"), 150000, "k21c-cases-compare.png").run();
            return;
        }
        if (args.has("shots-only") && args.get("shots-only").equals("acceptance")) {
            s.step(() -> select(pages.indexOf(acceptance)), 6000, "k20a-acceptance.png")
                    .step(() -> {
                        acceptance.demoStep("1");
                    }, 2000, null)
                    .step(() -> {
                        select(pages.indexOf(acceptance));
                        acceptance.demoStep("2");
                    }, 6000, null)
                    .step(() -> select(pages.indexOf(acceptance)), 2000, null)
                    .step(() -> acceptance.demoStep("4"), 6000, null)
                    .step(() -> select(pages.indexOf(acceptance)), 2000, "k20b-acceptance-done.png")
                    .step(() -> acceptance.restoreEverything(), 3000, null).run();
            return;
        }
        if (args.has("shots-only") && args.get("shots-only").equals("devtwin")) {
            s.step(() -> {
                select(pages.indexOf(devTwin));
                devTwin.focusView("heading");
            }, 7000, "k19a-heading.png")
                    .step(() -> devTwin.selectDevice("RH-CUT"), 3500, "k19b-heading-cut.png")
                    .step(() -> devTwin.selectDevice("RH-PUMP"), 3500, "k19c-heading-pump.png")
                    .step(() -> devTwin.selectDevice("FAN"), 3500, "k19d-heading-fan.png")
                    .step(() -> devTwin.selectDevice("RH-SPRAY"), 3500, "k19e-heading-spray.png")
                    .step(() -> {
                        devTwin.selectDevice("@heading");
                        tunnel3d.injectDemo();
                    }, 9000, "k19f-heading-fanstop.png")
                    .step(() -> {
                        tunnel3d.clearAll();
                        devTwin.focusView("center");
                    }, 6000, "k18a-devtwin-center.png")
                    .step(() -> devTwin.focusView("room"), 3000, "k18b-devtwin-room.png")
                    .step(() -> devTwin.selectDevice("HOST-A"), 3000, "k18c-devtwin-host.png")
                    .step(() -> {
                        tunnel3d.injectDemo();
                        devTwin.selectDevice("@region18");
                    }, 9000, "k18d-devtwin-region18.png")
                    .step(() -> devTwin.selectDevice("SENT0"), 4000, "k18e-devtwin-t0.png")
                    .step(() -> {
                        devTwin.selectDevice("@region18");
                        devTwin.overlay(1);
                    }, 3000, "k18f-devtwin-ledger.png")
                    .step(() -> {
                        devTwin.overlay(0);
                        tunnel3d.clearAll();
                        devTwin.startReplay("E2 链路中断时就地断电");
                    }, 4000, null)
                    .step(() -> devTwin.replayTo(3), 3000, "k18g-devtwin-replay.png")
                    .step(() -> devTwin.stopReplay(), 1500, null).run();
            return;
        }
        if (args.has("shots-only") && args.get("shots-only").equals("tunnel")) {
            s.step(() -> select(pages.indexOf(tunnel3d)), 5000, "k16-tunnel3d.png")
                    .step(() -> tunnel3d.injectDemo(), 9000, null)
                    .step(() -> tunnel3d.focusView("face"), 3000, "k16b-tunnel3d-face.png")
                    .step(() -> {
                        tunnel3d.tab(1);
                        tunnel3d.showSection("C");
                    }, 3000, "k16c-tunnel3d-section-c.png")
                    .step(() -> tunnel3d.showSection("B"), 3000, "k16d-tunnel3d-section-b.png")
                    .step(() -> tunnel3d.showSection("D"), 3000, "k16e-tunnel3d-section-d.png")
                    .step(() -> tunnel3d.showSection("A"), 3000, "k16j-tunnel3d-section-a.png")
                    .step(() -> tunnel3d.showSection("E"), 3000, "k16k-tunnel3d-section-e.png")
                    .step(() -> {
                        tunnel3d.tab(0);
                        tunnel3d.roamAt("gate", 30, 0);
                    }, 3000, "k17a-walk-gate.png")
                    .step(() -> {
                        tunnel3d.roamAt("face", 186, 0);
                        tunnel3d.roamAim("T0");
                    }, 3000, "k17b-walk-face.png")
                    .step(() -> {
                        tunnel3d.roamAt("heading", 22, Math.PI);
                        tunnel3d.roamAim("T3");
                    }, 3000, "k17c-walk-heading.png")
                    .step(() -> {
                        tunnel3d.roamFirstPerson(true);
                        tunnel3d.roamAt("tail", 3, 0);
                        tunnel3d.roamAim("T2");
                    }, 3000, "k17d-walk-tail.png")
                    .step(() -> {
                        tunnel3d.roamFirstPerson(false);
                        tunnel3d.roamAt("face", 186, 0);
                        tunnel3d.roamOrbit(186, 159, -2.5, 0.78, 15);
                    }, 4000, "k17e-walk-orbit-face.png")
                    .step(() -> tunnel3d.roamOrbit(100, 60, -2.6, 1.0, 125), 5000, "k17f-walk-orbit-all.png")
                    .step(() -> {
                        tunnel3d.roamAt("heading", 22, Math.PI);
                        tunnel3d.roamOrbit(120, 72, 2.3, 0.72, 13);
                    }, 4000, "k17g-walk-orbit-heading.png")
                    .step(() -> {
                        tunnel3d.roamFirstPerson(false);
                        tunnel3d.exitRoam();
                    }, 1000, null)
                    .step(() -> {
                        tunnel3d.clearAll();
                        tunnel3d.tab(0);
                        tunnel3d.focusView("overview");
                        tunnel3d.overlay("interlock");
                    }, 9000, "k16f-tunnel3d-interlock.png")
                    .step(() -> tunnel3d.overlay("ledger"), 3000, "k16g-tunnel3d-ledger.png")
                    .step(() -> {
                        tunnel3d.overlay("none");
                        tunnel3d.tab(2);
                        tunnel3d.startReplay("E2 链路中断时就地断电");
                    }, 2500, null)
                    .step(() -> tunnel3d.replayTo(3), 3000, "k16h-tunnel3d-replay-e2.png")
                    .step(() -> tunnel3d.startReplay("E7 甲烷风电闭锁"), 2500, null)
                    .step(() -> tunnel3d.replayTo(3), 3000, "k16i-tunnel3d-replay-e7.png")
                    .step(() -> tunnel3d.stopReplay(), 1500, null).run();
            return;
        }
        s.step(() -> select(pages.indexOf(overview)), 5000, "k1-overview.png")
                .step(() -> select(pages.indexOf(realtime)), 3000, "k2-realtime.png")
                .step(() -> realtime.selectPoint(2), 2500, "k2b-realtime-return.png")
                .step(() -> select(iTwin), 4000, "k8-twin-face.png")
                .step(() -> faceTwin.scenario(3.0, false), 2500, "k8b-twin-whatif.png")
                .step(() -> {
                    faceTwin.scenario(1.0, false);
                    select(iTwin + 1);
                }, 3500, "k9-twin-net.png")
                .step(() -> select(pages.indexOf(tunnel3d)), 4000, "k16-tunnel3d.png")
                .step(() -> tunnel3d.injectDemo(), 9000, null)
                .step(() -> tunnel3d.focusView("face"), 3000, "k16b-tunnel3d-face.png")
                .step(() -> tunnel3d.focusView("heading"), 3000, "k16c-tunnel3d-heading.png")
                .step(() -> {
                    tunnel3d.focusView("overview");
                    tunnel3d.clearAll();
                }, 4000, null)
                .step(() -> select(pages.indexOf(alarm)), 2500, null)
                .step(() -> alarm.selectFirstTodo(), 1500, "k10-alarm.png")
                .step(() -> alarm.fillAndSubmit("传感器调校通气（标校）",
                        "闭锁测试期间注入标准气样，核对测试记录无误，测点已恢复正常", "值班员"), 2500, null)
                .step(() -> alarm.selectFirstDone(), 1500, "k10b-alarm-handled.png")
                .step(() -> {
                    select(pages.indexOf(history));
                    history.loadCurve();
                }, 2500, null)
                .step(() -> history.cursorAt(0.82), 1200, "k15-history-curve.png")
                .step(() -> {
                    history.showView(1);
                    history.loadRecords();
                }, 2000, "k15b-history-records.png")
                .step(() -> {
                    history.showView(2);
                    history.loadReport();
                }, 2500, "k15c-history-report.png")
                .step(() -> {
                    history.showView(3);
                    history.remote("20/K4", true, "演示：一采区变电所检修，遥控断电", args.get("password", ""));
                }, 2500, null)
                .step(() -> {
                    history.remote("20/K4", false, "演示：检修完毕，遥控复电", args.get("password", ""));
                    history.verify();
                }, 4000, "k15d-history-control.png")
                .step(() -> {
                    select(pages.indexOf(lock));
                    lock.selectFirst();
                }, 2000, "k11-lock.png")
                .step(() -> {
                    select(pages.indexOf(knowledge));
                    knowledge.select("KB-CH4-001");
                }, 2500, "k14-knowledge.png")
                .step(() -> knowledge.select("KB-DQ-005"), 1500, "k14b-knowledge-calib.png")
                .step(() -> knowledge.select("KB-OUT-001"), 1500, "k14c-knowledge-outburst.png")
                .step(() -> knowledge.showSearch("局扇停了恢复通风前检查什么"), 2000, "k14d-knowledge-search.png")
                .step(() -> knowledge.showSearch("回风隅角甲烷超过多少断电"), 1500, "k14e-knowledge-search-table19.png")
                .step(() -> knowledge.showGraph("R:KB-FAN-001"), 1500, "k14f-knowledge-graph.png")
                .step(() -> knowledge.showGraph("C:GZ2025#533"), 1500, "k14g-knowledge-graph-clause.png")
                .step(() -> select(pages.indexOf(link)), 3000, "k3-link.png")
                .step(() -> select(pages.indexOf(evalPage)), 1500, "k4-eval.png")
                .step(() -> select(pages.indexOf(report)), 1500, "k5-report.png")
                .step(() -> {
                    if (args.has("compare")) {
                        report.compareWith(Path.of(args.get("compare")));
                    }
                }, 1500, args.has("compare") ? "k5b-report-compare.png" : null)
                .step(() -> select(pages.indexOf(capacity)), 2000, "k12-capacity.png")
                .step(() -> {
                    select(pages.indexOf(upload));
                    upload.refreshUpload(true);
                }, 2500, null)
                .step(() -> upload.selectYcbjWithRecords(), 1500, "k6-upload.png")
                .step(() -> {
                    select(pages.indexOf(device));
                    device.showView(2);
                    device.startSimulator();
                }, 1500, null)
                .step(device::read, 2000, "k13-device.png")
                .step(() -> {
                    device.showView(0);
                    device.refresh();
                }, 2000, null)
                .step(() -> device.submitRecord(Packet.of("DEVICE_RECORD").put("device", "SEN-T0")
                        .put("kind", "COMPARE").put("person", "瓦斯检查工").put("content", "每日对照（便携式甲烷检测报警仪）")
                        .putObject("values", Map.of("portable", 0.52, "sensor", 0.31, "tolerance", 0.1)), true), 2000, null)
                .step(() -> device.selectDevice("SEN-T0"), 2000, "k13b-device-ledger.png")
                .step(() -> {
                    device.showView(1);
                    device.connectTest();
                }, 2500, "k13c-device-profile.png")
                .step(() -> select(pages.indexOf(device) + 1), 1500, "k7-source.png")
                .step(() -> {
                    select(pages.indexOf(evalPage));
                    evalPage.runItems(List.of("E1", "E2"));
                }, 16000, "k4b-eval-running.png");
        s.run();
    }
}
