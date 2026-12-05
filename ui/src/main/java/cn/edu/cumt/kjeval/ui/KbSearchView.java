package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.kj.kb.ClauseCorpus;
import cn.edu.cumt.kjeval.kj.kb.KbGraph;
import cn.edu.cumt.kjeval.kj.kb.KbLibrary;
import cn.edu.cumt.kjeval.kj.kb.KbModel;
import cn.edu.cumt.kjeval.kj.kb.TextIndex;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 条款检索：输入现场说法或条号，返回带出处、条号、核实级别和高亮摘要的条款；右侧显示条款全文（命中词高亮）及其关联：
 * 引用它的规则、以它为依据的处置预案与测评项、条文中提到的地点和测点类型。
 */
final class KbSearchView {
    private static final List<String> EXAMPLES = List.of("局扇停了恢复通风前检查什么", "回风隅角甲烷超过多少断电",
            "监控系统出现CO报警以后怎么处理", "规程第528条", "系统时钟误差允许多大");
    private final KbLibrary lib;
    private final Consumer<String> openRule;
    private final Consumer<String> openGraph;
    private final TextField query = new TextField();
    private final ComboBox<String> source = new ComboBox<>();
    private final ComboBox<String> type = new ComboBox<>();
    private final ListView<TextIndex.Hit> results = new ListView<>();
    private final Label banner = Ui.label("", "kb-banner");
    private final Label summary = Ui.label("", "card-sub");
    private final VBox detail = new VBox(10);
    private final Map<String, String> sourceIds = new LinkedHashMap<>();
    private Set<String> terms = Set.of();

    KbSearchView(KbLibrary lib, Consumer<String> openRule, Consumer<String> openGraph) {
        this.lib = lib;
        this.openRule = openRule;
        this.openGraph = openGraph;
    }

    VBox view() {
        query.setPromptText("用现场说法提问，或输入条号：如“局扇停了恢复通风前检查什么”“规程第193条”“5.7.17”");
        query.setOnAction(e -> run());
        HBox.setHgrow(query, Priority.ALWAYS);
        sourceIds.put("全部出处", null);
        for (KbModel.Source s : lib.rules().sources().values()) {
            if (lib.corpus().covers(s.id())) {
                sourceIds.put(label(s), s.id());
            }
        }
        source.getItems().setAll(sourceIds.keySet());
        source.setValue("全部出处");
        source.setPrefWidth(230);
        type.getItems().setAll("条款", "规则", "处置预案", "全部");
        type.setValue("条款");
        Button go = new Button("检索");
        go.getStyleClass().add("btn-primary");
        go.setOnAction(e -> run());
        HBox bar = new HBox(10, query, source, type, go);
        bar.setAlignment(Pos.CENTER_LEFT);
        FlowPane ex = new FlowPane(8, 6);
        ex.getChildren().add(Ui.label("试试：", "card-sub"));
        for (String q : EXAMPLES) {
            Label chip = Ui.chip(q);
            chip.setOnMouseClicked(e -> search(q));
            chip.setStyle("-fx-cursor: hand;");
            ex.getChildren().add(chip);
        }
        banner.setWrapText(true);
        banner.setManaged(false);
        banner.setVisible(false);
        results.setCellFactory(v -> new HitCell());
        results.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> show(b));
        results.setPlaceholder(Ui.label("输入问题后回车", "card-sub"));
        VBox left = Ui.card(null, null, Ui.cardHead("检索结果", "BM25＋字二元组＋领域词典；条号直达；覆盖不足时提示依据不足"),
                summary, banner, results);
        VBox.setVgrow(results, Priority.ALWAYS);
        HBox.setHgrow(left, Priority.ALWAYS);
        left.setMinHeight(0);
        results.setMinHeight(0);
        ScrollPane sp = new ScrollPane(detail);
        sp.setFitToWidth(true);
        detail.setPadding(new Insets(2, 8, 8, 2));
        VBox right = Ui.card(null, null, sp);
        VBox.setVgrow(sp, Priority.ALWAYS);
        right.setPrefWidth(560);
        right.setMinWidth(500);
        right.setMinHeight(0);
        sp.setMinHeight(0);
        HBox body = new HBox(16, left, right);
        body.setMinHeight(0);
        VBox box = new VBox(12, Ui.card(null, null, bar, ex), body);
        VBox.setVgrow(body, Priority.ALWAYS);
        detail.getChildren().setAll(Ui.label("条款文本库：" + lib.corpus().all().size() + " 个条款块，来自 "
                + lib.corpus().digests().size() + " 份条款资料。检索在本机完成。", "card-sub"));
        return box;
    }

    /** 执行一次检索（截图与演示用）。 */
    void search(String q) {
        query.setText(q);
        run();
    }

    private void run() {
        String q = query.getText() == null ? "" : query.getText().strip();
        if (q.isEmpty()) {
            return;
        }
        String t = switch (type.getValue()) {
            case "规则" -> "规则";
            case "处置预案" -> "处置";
            case "全部" -> null;
            default -> "条款";
        };
        long t0 = System.nanoTime();
        TextIndex.Result r = lib.index().search(q, 12, t == null ? null : Set.of(t), sourceIds.get(source.getValue()));
        double ms = (System.nanoTime() - t0) / 1e6;
        terms = lib.index().highlightTerms(q);
        summary.setText(r.hits().size() + " 条结果，用时 " + String.format("%.1f", ms) + " ms");
        banner.setText(r.note());
        banner.setVisible(!r.grounded() && !r.hits().isEmpty());
        banner.setManaged(banner.isVisible());
        results.getItems().setAll(r.hits());
        if (!r.hits().isEmpty()) {
            results.getSelectionModel().select(0);
        } else {
            detail.getChildren().setAll(Ui.label("没有找到相关内容", "card-sub"));
        }
    }

    private void show(TextIndex.Hit h) {
        detail.getChildren().clear();
        if (h == null) {
            return;
        }
        String id = h.doc().id();
        switch (h.doc().type()) {
            case "条款" -> showClause(lib.corpus().get(id));
            case "规则" -> {
                detail.getChildren().add(Ui.label(h.doc().head(), "card-title"));
                section("原因、后果与处置", h.doc().text());
                Button b = new Button("在规则库中打开");
                b.setOnAction(e -> openRule.accept(id));
                Button g = new Button("在关系图中查看");
                g.setOnAction(e -> openGraph.accept("R:" + id));
                detail.getChildren().add(new HBox(8, b, g));
            }
            default -> {
                KbModel.Playbook p = lib.playbooks().stream().filter(x -> x.id().equals(id)).findFirst().orElseThrow();
                detail.getChildren().add(Ui.label(p.name(), "card-title"));
                for (KbLibrary.ResolvedStep s : lib.resolve(p)) {
                    StringBuilder sb = new StringBuilder(s.step().text());
                    for (ClauseCorpus.Cite c : s.cites()) {
                        sb.append("\n  依据：").append(cite(c));
                    }
                    section(s.step().who(), sb.toString());
                }
                Button g = new Button("在关系图中查看");
                g.setOnAction(e -> openGraph.accept("P:" + id));
                detail.getChildren().add(g);
            }
        }
    }

    private void showClause(ClauseCorpus.Clause c) {
        KbModel.Source s = lib.source(c.source());
        detail.getChildren().add(Ui.label(label(s) + " " + c.label() + (c.title().isEmpty() ? "" : "  " + c.title()), "card-title"));
        FlowPane pills = new FlowPane(8, 6, Ui.pill("核实：" + s.verify(), verifyTone(s.verify())), Ui.pill(c.id(), Ui.Tone.GRAY));
        if (s.date() != null) {
            pills.getChildren().add(Ui.pill(s.date(), Ui.Tone.GRAY));
        }
        detail.getChildren().add(pills);
        if (!c.path().isEmpty()) {
            detail.getChildren().add(Ui.label(String.join(" › ", c.path()), "card-sub"));
        }
        TextFlow full = highlight(c.text(), terms, 14);
        full.setLineSpacing(4);
        detail.getChildren().add(full);
        Map<String, List<String>> groups = new LinkedHashMap<>();
        for (KbGraph.Edge e : lib.graph().around("C:" + c.id())) {
            if (e.rel().equals("出自")) {
                continue;
            }
            boolean out = e.from().equals("C:" + c.id());
            KbGraph.Node n = lib.graph().get(out ? e.to() : e.from());
            String key = switch (n.type()) {
                case "规则" -> "引用本条的规则";
                case "预案" -> "以本条为依据的处置预案";
                case "测评项" -> "以本条为依据的测评项";
                default -> "条文提到的" + n.type();
            };
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(n.label() + (e.note().isEmpty() || n.type().equals("地点")
                    || n.type().equals("测点类型") ? "" : "（" + e.note() + "）"));
        }
        groups.forEach((k, v) -> section(k, "• " + String.join("\n• ", v.stream().distinct().toList())));
        section("出处", s.title() + (s.docNo() == null ? "" : "，" + s.docNo()) + (s.url() == null ? "" : "\n" + s.url())
                + (s.local() == null ? "" : "\n本地副本：" + s.local()) + (s.note() == null ? "" : "\n说明：" + s.note()));
        Button g = new Button("在关系图中查看");
        g.setOnAction(e -> openGraph.accept("C:" + c.id()));
        detail.getChildren().add(g);
    }

    private String cite(ClauseCorpus.Cite c) {
        ClauseCorpus.Clause cl = lib.corpus().get(c.clauseId());
        return label(lib.source(cl.source())) + " " + cl.label() + c.sub();
    }

    private void section(String title, String text) {
        Label h = Ui.label(title, "field-label");
        Label t = Ui.label(text, "card-sub");
        t.setWrapText(true);
        t.setMinHeight(Region.USE_PREF_SIZE);
        detail.getChildren().add(new VBox(3, h, t));
    }

    static String label(KbModel.Source s) {
        return switch (s.id()) {
            case "GZ2025" -> "《煤矿安全规程》(2025)";
            case "AQ6201P" -> "AQ 6201 报批稿";
            case "AQ1029" -> "AQ 1029-2019";
            case "FT2019" -> "《防治煤与瓦斯突出细则》";
            case "FMH2021" -> "《煤矿防灭火细则》";
            default -> s.id().startsWith("N") ? "矿山安监局 " + s.date() + " 通知" : s.id();
        };
    }

    private static Ui.Tone verifyTone(String v) {
        return switch (v) {
            case "原文" -> Ui.Tone.GREEN;
            case "转述" -> Ui.Tone.AMBER;
            default -> Ui.Tone.GRAY;
        };
    }

    /** 把 text 中出现的 terms 标成蓝色粗体。 */
    static TextFlow highlight(String text, Set<String> terms, double size) {
        String low = TextIndex.norm(text);
        boolean[] mark = new boolean[text.length()];
        for (String t : terms) {
            if (t.isEmpty()) {
                continue;
            }
            int p = low.indexOf(t);
            while (p >= 0) {
                for (int i = p; i < p + t.length() && i < mark.length; i++) {
                    mark[i] = true;
                }
                p = low.indexOf(t, p + 1);
            }
        }
        TextFlow f = new TextFlow();
        int i = 0;
        while (i < text.length()) {
            int j = i;
            while (j < text.length() && mark[j] == mark[i]) {
                j++;
            }
            Text piece = new Text(text.substring(i, j));
            piece.setFont(Font.font(null, mark[i] ? FontWeight.BOLD : FontWeight.NORMAL, size));
            piece.setFill(mark[i] ? Palette.SERIES[0] : Palette.INK);
            f.getChildren().add(piece);
            i = j;
        }
        return f;
    }

    private final class HitCell extends ListCell<TextIndex.Hit> {
        @Override
        protected void updateItem(TextIndex.Hit h, boolean empty) {
            super.updateItem(h, empty);
            setText(null);
            if (empty || h == null) {
                setGraphic(null);
                return;
            }
            VBox box = new VBox(4);
            box.setPadding(new Insets(6, 4, 6, 4));
            String id = h.doc().id();
            HBox head = new HBox(8);
            head.setAlignment(Pos.CENTER_LEFT);
            if (h.doc().type().equals("条款")) {
                ClauseCorpus.Clause c = lib.corpus().get(id);
                KbModel.Source s = lib.source(c.source());
                Label t = Ui.label(label(s) + " " + c.label() + (c.title().isEmpty() ? "" : " " + c.title()), "field-label");
                head.getChildren().addAll(t, Ui.pill(s.verify(), verifyTone(s.verify())));
                if (h.exact()) {
                    head.getChildren().add(Ui.pill("条号定位", Ui.Tone.BLUE));
                }
                box.getChildren().add(head);
                if (!c.path().isEmpty()) {
                    box.getChildren().add(Ui.label(String.join(" › ", c.path()), "card-sub"));
                }
            } else {
                head.getChildren().addAll(Ui.label(h.doc().head(), "field-label"),
                        Ui.pill(h.doc().type().equals("规则") ? "规则" : "处置预案", Ui.Tone.AMBER));
                box.getChildren().add(head);
            }
            TextFlow snip = new TextFlow();
            String sn = h.snippet();
            int at = 0;
            List<int[]> marks = new ArrayList<>(h.marks());
            marks.sort(Comparator.comparingInt(x -> x[0]));
            for (int[] m : marks) {
                if (m[0] > at) {
                    snip.getChildren().add(text(sn.substring(at, m[0]), false));
                }
                snip.getChildren().add(text(sn.substring(m[0], m[1]), true));
                at = m[1];
            }
            if (at < sn.length()) {
                snip.getChildren().add(text(sn.substring(at), false));
            }
            snip.setPrefWidth(Math.max(200, getListView().getWidth() - 40));
            box.getChildren().add(snip);
            if (h.doc().type().equals("条款")) {
                List<KbGraph.Node> rules = lib.graph().neighbors("C:" + id, "规则");
                if (!rules.isEmpty()) {
                    FlowPane fp = new FlowPane(6, 4);
                    fp.getChildren().add(Ui.label("被规则引用：", "card-sub"));
                    rules.forEach(n -> fp.getChildren().add(Ui.chip(n.id().substring(2))));
                    box.getChildren().add(fp);
                }
            }
            setGraphic(box);
        }

        private Text text(String s, boolean bold) {
            Text t = new Text(s);
            t.setFont(Font.font(null, bold ? FontWeight.BOLD : FontWeight.NORMAL, 13));
            t.setFill(bold ? Palette.SERIES[0] : Palette.INK_2);
            return t;
        }
    }
}
