package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.eval.harness.ApiClient;
import cn.edu.cumt.kjeval.eval.harness.TestItems;
import cn.edu.cumt.kjeval.eval.kb.KbBacktest;
import cn.edu.cumt.kjeval.kj.kb.ClauseCorpus;
import cn.edu.cumt.kjeval.kj.kb.KbLibrary;
import cn.edu.cumt.kjeval.kj.kb.KbModel;
import cn.edu.cumt.kjeval.kj.kb.KnowledgeBase;
import cn.edu.cumt.kjeval.kj.kb.RuleTester;
import com.fasterxml.jackson.databind.JsonNode;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 安全监控知识库页：规则表（类型、状态、级别、回测频次）、所选规则的完整说明（条件、参数取值理由、报警合理化信息、
 * 出处及核实级别、误报说明、回归样例结果、回测统计与样例），以及中心站实时产生的知识库告警。
 */
final class KnowledgePage implements Page {
    private static final DateTimeFormatter T = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());
    private final AppContext ctx;
    private final Path backtestFile;
    private KnowledgeBase kb;
    private final Map<String, List<RuleTester.Result>> tests = new HashMap<>();
    private final Map<String, KbBacktest.RuleStat> back = new HashMap<>();
    private KbBacktest.Report report;
    private final TableView<KnowledgeBase.CompiledRule> table = new TableView<>();
    private final VBox detail = new VBox(10);
    private final TableView<JsonNode> alerts = new TableView<>();
    private final Label kRules = new Label("-");
    private final Label kTests = new Label("-");
    private final Label kBack = new Label("-");
    private final Label kLive = new Label("-");
    private String loadError;
    private KbLibrary lib;
    private KbSearchView searchView;
    private KbGraphView graphView;
    private HBox seg;
    private final List<VBox> panes = new ArrayList<>();

    KnowledgePage(AppContext ctx, Path backtestFile) {
        this.ctx = ctx;
        this.backtestFile = backtestFile;
        try {
            kb = KnowledgeBase.load();
            for (RuleTester.Result r : RuleTester.runAll(kb)) {
                tests.computeIfAbsent(r.ruleId(), k -> new ArrayList<>()).add(r);
            }
        } catch (RuntimeException e) {
            loadError = e.getMessage();
        }
        try {
            lib = KbLibrary.shared();
            for (TestItems.Item it : TestItems.all(ctx.mine)) {
                lib.linkTestItem(it.id(), it.name(), it.basis());
            }
            searchView = new KbSearchView(lib, id -> {
                Ui.selectSegment(seg, 0);
                select(id);
            }, id -> {
                Ui.selectSegment(seg, 2);
                graphView.focus(id);
            });
            graphView = new KbGraphView(lib);
        } catch (RuntimeException e) {
            loadError = (loadError == null ? "" : loadError + "；") + e.getMessage();
        }
        try {
            if (Files.exists(backtestFile)) {
                report = Json.read(backtestFile, KbBacktest.Report.class);
                report.rules().forEach(s -> back.put(s.ruleId(), s));
            }
        } catch (Exception e) {
            report = null;
        }
    }

    @Override
    public VBox view() {
        HBox stats = new HBox(16, Ui.stat("fth-book-open", Ui.Tone.BLUE, kRules, "规则（stable / test / 实验）"),
                Ui.stat("fth-check-square", Ui.Tone.GREEN, kTests, "回归样例通过"),
                Ui.stat("fth-bar-chart", Ui.Tone.AMBER, kBack, "回测：每 10 分钟平均告警"),
                Ui.stat("fth-bell", Ui.Tone.RED, kLive, "进行中的知识库告警"));
        table.getColumns().addAll(List.of(
                col("编号", 124, r -> r.id()),
                col("规则", 240, r -> r.rule().name()),
                pill("状态", 84, r -> statusName(r.rule().status())),
                col("级别", 130, r -> String.join("/", r.levels().stream().map(KnowledgeBase.CompiledLevel::level).toList())),
                col("回测次/天", 84, r -> back.containsKey(r.id()) ? String.format("%.2f", back.get(r.id()).perDay()) : "—")));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> showRule(b));
        VBox list = Ui.card(null, null, Ui.cardHead("规则库", "每条规则一个 YAML 文件；按“测点类型＋设置地点”绑定，不写死测点号"), table);
        VBox.setVgrow(table, Priority.ALWAYS);
        HBox.setHgrow(list, Priority.ALWAYS);
        ScrollPane sp = new ScrollPane(detail);
        sp.setFitToWidth(true);
        detail.setPadding(new Insets(2, 8, 8, 2));
        VBox right = Ui.card(null, null, sp);
        VBox.setVgrow(sp, Priority.ALWAYS);
        right.setPrefWidth(540);
        right.setMinWidth(500);
        right.setMinHeight(0);
        sp.setMinHeight(0);
        sp.setPrefViewportHeight(320);
        list.setMinHeight(0);
        table.setMinHeight(0);
        HBox mid = new HBox(16, list, right);
        mid.setMinHeight(0);
        alerts.getColumns().addAll(List.of(
                Tables.col("开始", 110, n -> T.format(Instant.ofEpochMilli(n.path("start").asLong()))),
                Tables.col("规则", 230, n -> Tables.text(n, "rule") + " " + Tables.text(n, "name")),
                Tables.col("测点", 150, "binding"),
                Tables.pillCol("级别", 100, n -> Tables.text(n, "level"), KnowledgePage::tone),
                Tables.col("证据", 420, "evidence")));
        alerts.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        alerts.setPrefHeight(170);
        alerts.setMinHeight(150);
        alerts.setPlaceholder(Ui.label("暂无知识库告警", "card-sub"));
        alerts.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> {
            if (b != null) {
                select(Tables.text(b, "rule"));
            }
        });
        VBox live = Ui.card(null, null, Ui.cardHead("实时知识库告警", "中心站对实时数据运行规则引擎；带标校状态位的数据标为“非真实报警”"), alerts);
        VBox content = new VBox(16, stats, mid, live);
        VBox.setVgrow(mid, Priority.ALWAYS);
        panes.add(content);
        if (searchView != null) {
            panes.add(searchView.view());
            panes.add(graphView.view());
        }
        VBox body = new VBox();
        panes.forEach(p -> {
            VBox.setVgrow(p, Priority.ALWAYS);
            p.setVisible(false);
            p.setManaged(false);
            body.getChildren().add(p);
        });
        content.setVisible(true);
        content.setManaged(true);
        seg = Ui.segmented(panes.size() > 1 ? List.of("规则库", "条款检索", "知识关系图") : List.of("规则库"), i -> {
            for (int k = 0; k < panes.size(); k++) {
                panes.get(k).setVisible(k == i);
                panes.get(k).setManaged(k == i);
            }
        });
        fillSummary();
        if (kb != null) {
            table.setItems(FXCollections.observableArrayList(kb.rules()));
            table.getSelectionModel().select(0);
        } else {
            detail.getChildren().setAll(Ui.label("知识库加载失败：" + loadError, "status-critical"));
        }
        String sub = lib == null ? "规范条款＋近年研究＋真实数据回测" : "规则 " + lib.rules().rules().size() + " 条 · 条款 "
                + lib.corpus().all().size() + " 个 · 处置预案 " + lib.playbooks().size() + " 个 · 关系 " + lib.graph().edges().size()
                + " 条；分级、持续时间、趋势、多测点组合、工况抑制、数据质量";
        return AppShell.page(Ui.pageHeader("安全监控知识库", sub, seg), body);
    }

    private void fillSummary() {
        if (kb == null) {
            return;
        }
        long stable = kb.rules().stream().filter(r -> r.rule().status().equals("stable")).count();
        long test = kb.rules().stream().filter(r -> r.rule().status().equals("test")).count();
        kRules.setText(kb.rules().size() + "（" + stable + "/" + test + "/" + (kb.rules().size() - stable - test) + "）");
        long all = tests.values().stream().mapToLong(List::size).sum();
        long ok = tests.values().stream().flatMap(List::stream).filter(RuleTester.Result::passed).count();
        kTests.setText(ok + " / " + all);
        kBack.setText(report == null ? "—" : String.format("%.2f", report.alertsPer10MinAvg()));
    }

    /** 切到条款检索并执行查询（截图用）。 */
    void showSearch(String q) {
        if (searchView != null) {
            Ui.selectSegment(seg, 1);
            searchView.search(q);
        }
    }

    /** 切到关系图并以某节点为中心（截图用）。 */
    void showGraph(String nodeId) {
        if (graphView != null) {
            Ui.selectSegment(seg, 2);
            graphView.focus(nodeId);
        }
    }

    /** 选中某条规则（截图用）。 */
    void select(String id) {
        table.getItems().stream().filter(r -> r.id().equals(id)).findFirst().ifPresent(r -> {
            table.getSelectionModel().select(r);
            table.scrollTo(r);
        });
    }

    private void showRule(KnowledgeBase.CompiledRule cr) {
        detail.getChildren().clear();
        if (cr == null) {
            return;
        }
        KbModel.Rule r = cr.rule();
        detail.getChildren().add(Ui.label(r.id() + "  " + r.name(), "card-title"));
        FlowPane pills = new FlowPane(8, 6, Ui.pill(statusName(r.status()) + "（" + r.status() + "）", statusTone(r.status())), Ui.pill("v" + r.version(), Ui.Tone.GRAY),
                Ui.pill(r.type(), Ui.Tone.BLUE));
        detail.getChildren().add(pills);
        StringBuilder scope = new StringBuilder();
        if (r.scope().each() != null) {
            scope.append("每个").append(r.scope().each().kind().equals("METHANE") ? "甲烷" : r.scope().each().kind()).append("测点")
                    .append(r.scope().each().locations() == null ? "" : "（" + String.join("、", r.scope().each().locations()) + "）");
        }
        if (r.scope().roles() != null) {
            scope.append(scope.isEmpty() ? "" : "，同一区域内的 ").append(String.join("、", r.scope().roles().stream()
                    .map(x -> kb.ontology().roles().get(x).desc()).toList()));
        }
        section("适用范围", scope.toString());
        StringBuilder lv = new StringBuilder();
        for (KnowledgeBase.CompiledLevel l : cr.levels()) {
            lv.append("【").append(l.level()).append("】").append(l.whenText());
            if (l.onDelayMs() > 0) {
                lv.append("，持续 ").append(l.onDelayMs() / 1000).append("s");
            }
            if (l.offDelayMs() > 0) {
                lv.append("，关延时 ").append(l.offDelayMs() / 1000).append("s");
            }
            lv.append('\n');
        }
        if (r.suppress() != null) {
            lv.append("【抑制】").append(r.suppress()).append(" → ").append(r.suppressNote());
        }
        section("条件", lv.toString().strip());
        if (r.params() != null && !r.params().isEmpty()) {
            StringBuilder p = new StringBuilder();
            r.params().forEach((k, v) -> p.append("$").append(k).append(" = ").append(v.value()).append(" ").append(v.unit())
                    .append("：").append(v.basis()).append('\n'));
            section("参数与取值理由", p.toString().strip());
        }
        section("原因与后果", r.rationale().cause() + "；" + r.rationale().consequence());
        section("处置（响应时间：" + r.rationale().responseTime() + "）", r.rationale().action());
        StringBuilder refs = new StringBuilder();
        for (KbModel.Reference ref : r.references()) {
            KbModel.Source s = kb.sources().get(ref.source());
            refs.append("• ").append(s.title()).append(ref.clause() == null ? "" : " " + ref.clause()).append("［")
                    .append(s.verify()).append("］\n");
            if (lib != null) {
                for (ClauseCorpus.Cite c : lib.cites(ref)) {
                    var cl = lib.corpus().get(c.clauseId());
                    String item = cl.item(c.sub());
                    String text = item.isEmpty() ? cl.text().replace('\n', ' ') : item;
                    refs.append("   原文").append(cl.label()).append(c.sub()).append("：")
                            .append(text.length() > 150 ? text.substring(0, 150) + "…" : text).append('\n');
                }
            }
        }
        section("出处（条款原文由条款文本库解析）", refs.toString().strip());
        if (graphView != null) {
            Button g = new Button("在关系图中查看");
            g.setOnAction(e -> {
                Ui.selectSegment(seg, 2);
                graphView.focus("R:" + r.id());
            });
            detail.getChildren().add(g);
        }
        if (lib != null) {
            StringBuilder pb = new StringBuilder();
            for (KbModel.Playbook p : lib.playbooksFor(null, null, r.id())) {
                pb.append("【").append(p.name()).append("】\n");
                int i = 1;
                for (KbLibrary.ResolvedStep st : lib.resolve(p)) {
                    pb.append(i++).append(". ").append(st.step().who()).append("：").append(st.step().text());
                    List<String> cs = st.cites().stream().map(c -> {
                        var cl = lib.corpus().get(c.clauseId());
                        return KbSearchView.label(lib.source(cl.source())) + cl.label() + c.sub();
                    }).toList();
                    pb.append("（依据 ").append(String.join("；", cs)).append("）\n");
                }
            }
            if (!pb.isEmpty()) {
                section("处置预案", pb.toString().strip());
            }
        }
        if (r.falsePositives() != null) {
            section("可能的误报", "• " + String.join("\n• ", r.falsePositives()));
        }
        if (r.changeLog() != null) {
            section("变更记录", r.changeLog());
        }
        StringBuilder ts = new StringBuilder();
        for (RuleTester.Result t : tests.getOrDefault(r.id(), List.of())) {
            ts.append(t.passed() ? "✓ " : "✕ ").append(t.test()).append("：期望 ").append(t.expected().isEmpty() ? "不触发" : t.expected())
                    .append(t.passed() ? "" : "，" + t.message()).append('\n');
        }
        section("回归样例", ts.isEmpty() ? "无" : ts.toString().strip());
        KbBacktest.RuleStat b = back.get(r.id());
        if (b != null && report != null) {
            StringBuilder bs = new StringBuilder(String.format("%s（%.1f 天）：告警 %d 次，%.2f 次/天，抖动 %d，瞬现 %d，累计 %.1f 小时，级别 %s",
                    report.period(), report.days(), b.alerts(), b.perDay(), b.chattering(), b.fleeting(), b.activeHours(), b.byMaxLevel()));
            if (!b.note().isEmpty()) {
                bs.append("\n").append(b.note());
            }
            b.examples().stream().limit(4).forEach(e -> bs.append("\n• ").append(e));
            section("真实数据回测", bs.toString());
        }
    }

    private void section(String title, String text) {
        Label h = Ui.label(title, "field-label");
        Label t = Ui.label(text, "card-sub");
        t.setWrapText(true);
        t.setMinHeight(Region.USE_PREF_SIZE);
        VBox box = new VBox(3, h, t);
        detail.getChildren().add(box);
    }

    @Override
    public void refresh() {
        ctx.api.run(() -> {
            ApiClient act = ctx.api.active();
            return act == null ? null : act.call(Packet.of("KB_ALERTS").put("since", 0)).orThrow();
        }, p -> {
            if (p == null) {
                return;
            }
            List<JsonNode> items = new ArrayList<>();
            p.list("items").forEach(items::add);
            items.sort((x, y) -> Long.compare(y.path("start").asLong(), x.path("start").asLong()));
            alerts.setItems(FXCollections.observableArrayList(items));
            kLive.setText(String.valueOf(items.stream().filter(n -> n.path("end").asLong() == 0
                    && !Tables.text(n, "level").equals("非真实报警")).count()));
        });
    }

    private static Ui.Tone tone(String level) {
        return switch (level) {
            case "紧急核查", "断电" -> Ui.Tone.RED;
            case "报警", "预警" -> Ui.Tone.AMBER;
            case "非真实报警" -> Ui.Tone.GRAY;
            default -> Ui.Tone.BLUE;
        };
    }

    private static Ui.Tone statusTone(String s) {
        return switch (s) {
            case "stable", "稳定" -> Ui.Tone.GREEN;
            case "test", "测试" -> Ui.Tone.BLUE;
            case "experimental", "实验" -> Ui.Tone.AMBER;
            default -> Ui.Tone.GRAY;
        };
    }

    /** 状态的中文名（生命周期同 Sigma：实验 → 测试 → 稳定 → 废弃）。 */
    private static String statusName(String s) {
        return switch (s) {
            case "stable" -> "稳定";
            case "test" -> "测试";
            case "experimental" -> "实验";
            default -> "废弃";
        };
    }

    private static TableColumn<KnowledgeBase.CompiledRule, String> col(String t, double w,
                                                                        Function<KnowledgeBase.CompiledRule, String> f) {
        TableColumn<KnowledgeBase.CompiledRule, String> c = new TableColumn<>(t);
        c.setPrefWidth(w);
        c.setCellValueFactory(d -> new SimpleStringProperty(f.apply(d.getValue())));
        return c;
    }

    private static TableColumn<KnowledgeBase.CompiledRule, String> pill(String t, double w,
                                                                         Function<KnowledgeBase.CompiledRule, String> f) {
        TableColumn<KnowledgeBase.CompiledRule, String> c = col(t, w, f);
        c.setCellFactory(x -> new TableCell<>() {
            @Override
            protected void updateItem(String v, boolean empty) {
                super.updateItem(v, empty);
                setText(null);
                Node g = empty || v == null ? null : Ui.pill(v, statusTone(v));
                setGraphic(g);
                setAlignment(Pos.CENTER_LEFT);
            }
        });
        return c;
    }
}
