package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.eval.lock.LockLedger;
import cn.edu.cumt.kjeval.eval.lock.LockMatrix;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 闭锁测试台账页：用例由矿井配置中的测点—断电器关联关系自动生成（甲烷电闭锁、故障闭锁、风电闭锁、异地断电），
 * 可一键全部执行或执行选中用例；每次执行写入台账，按《煤矿安全规程》(2025)第531条的测试周期计算下次应测日期。
 */
final class LockPage implements Page {
    private static final DateTimeFormatter D = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter MD = DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneId.systemDefault());

    private final MineConfig mine;
    private final Label toast;
    private final List<LockMatrix.LockCase> cases;
    private LockLedger ledger;
    private final Map<String, LockMatrix.CaseResult> lastRun = new HashMap<>();
    private final Label kCases = new Label("-");
    private final Label kOk = new Label("-");
    private final Label kDue = new Label("-");
    private final Label kBad = new Label("-");
    private final TableView<LockLedger.Status> table = new TableView<>();
    private final TextArea log = new TextArea();
    private final Label detailTitle = Ui.label("测试记录", "card-title");
    private final Button runAll = new Button("执行全部用例");
    private final Button runSel = new Button("执行选中");
    private volatile boolean running;

    LockPage(MineConfig mine, Path ledgerFile, Label toast) {
        this.mine = mine;
        this.toast = toast;
        this.cases = LockMatrix.generate(mine);
        try {
            this.ledger = new LockLedger(ledgerFile);
        } catch (Exception e) {
            toast.setText("台账读取失败：" + e.getMessage());
        }
    }

    @Override
    public VBox view() {
        HBox stats = new HBox(16, Ui.stat("fth-list", Ui.Tone.BLUE, kCases, "闭锁用例（按关联关系生成）"),
                Ui.stat("fth-check-circle", Ui.Tone.GREEN, kOk, "周期内测试合格"),
                Ui.stat("fth-calendar", Ui.Tone.AMBER, kDue, "即将到期 / 已逾期"),
                Ui.stat("fth-x-octagon", Ui.Tone.RED, kBad, "未测试 / 上次不合格"));
        table.getColumns().addAll(List.of(
                col("用例", 104, s -> s.lockCase().id()),
                col("类型", 96, s -> s.lockCase().kind().label),
                col("逻辑关系", 216, s -> s.lockCase().describe()),
                col("周期", 58, s -> s.lockCase().periodDays() + "天"),
                col("上次测试", 92, s -> s.last() == null ? "—" : MD.format(Instant.ofEpochMilli(s.last().at()))),
                col("断电用时", 66, s -> s.last() == null || s.last().cutMs() < 0 ? "—" : s.last().cutMs() + "ms"),
                col("下次应测", 98, s -> s.nextDue() == 0 ? "—" : DAY.format(Instant.ofEpochMilli(s.nextDue()))),
                pill("状态", 72, LockLedger.Status::state)));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> showDetail(b));
        VBox list = Ui.card(null, null, Ui.cardHead("闭锁测试台账",
                "测试周期：甲烷电闭锁、故障闭锁、异地断电 15 天；风电闭锁（会使局扇停电）半年"), table);
        VBox.setVgrow(table, Priority.ALWAYS);
        HBox.setHgrow(list, Priority.ALWAYS);
        log.setEditable(false);
        log.setWrapText(true);
        Label how = Ui.label("测试方法：注入超过断电浓度的值（相当于通标准气样）或模拟传感器断线、局扇停转，"
                + "计时从注入起到最后一台关联断电器断电止（参考陈向飞《工矿自动化》2022,48(6)）；判定准则：就地 ≤2s，异地 ≤40s，且能自动复电。", "card-sub");
        how.setWrapText(true);
        VBox detail = Ui.card(null, null, detailTitle, how, log);
        VBox.setVgrow(log, Priority.ALWAYS);
        detail.setPrefWidth(310);
        detail.setMinWidth(300);
        HBox body = new HBox(16, list, detail);
        VBox content = new VBox(16, stats, body);
        VBox.setVgrow(body, Priority.ALWAYS);
        runAll.getStyleClass().add("btn-primary");
        runAll.setOnAction(e -> run(cases));
        runSel.setOnAction(e -> {
            LockLedger.Status s = table.getSelectionModel().getSelectedItem();
            if (s != null) {
                run(List.of(s.lockCase()));
            }
        });
        refresh();
        return AppShell.page(Ui.pageHeader("闭锁测试台账",
                "《煤矿安全规程》(2025)第531条：甲烷电闭锁和风电闭锁功能每半个月至少测试1次；可能造成局部通风机停电的，每半年至少测试1次",
                runSel, runAll), content);
    }

    @Override
    public void refresh() {
        if (ledger == null) {
            return;
        }
        List<LockLedger.Status> st = ledger.status(cases, System.currentTimeMillis());
        LockLedger.Status sel = table.getSelectionModel().getSelectedItem();
        table.setItems(FXCollections.observableArrayList(st));
        if (sel != null) {
            st.stream().filter(s -> s.lockCase().id().equals(sel.lockCase().id())).findFirst()
                    .ifPresent(s -> table.getSelectionModel().select(s));
        }
        long ok = st.stream().filter(s -> s.state().equals("正常")).count();
        long due = st.stream().filter(s -> s.state().equals("即将到期") || s.state().equals("已逾期")).count();
        long bad = st.stream().filter(s -> s.state().equals("未测试") || s.state().equals("上次不合格")).count();
        Anim.number(kCases, String.valueOf(st.size()));
        Anim.number(kOk, String.valueOf(ok));
        Anim.number(kDue, String.valueOf(due));
        Anim.number(kBad, String.valueOf(bad));
    }

    boolean running() {
        return running;
    }

    void runAll() {
        run(cases);
    }

    void selectFirst() {
        if (!table.getItems().isEmpty()) {
            table.getSelectionModel().select(0);
        }
    }

    private void run(List<LockMatrix.LockCase> list) {
        if (running || ledger == null) {
            return;
        }
        running = true;
        runAll.setDisable(true);
        runSel.setDisable(true);
        log.clear();
        Thread.ofPlatform().daemon().name("lock-matrix").start(() -> {
            try {
                LockMatrix.runAll(mine, list, line -> Platform.runLater(() -> log.appendText(line + "\n")), r -> {
                    try {
                        LockMatrix.LockCase k = list.stream().filter(x -> x.id().equals(r.id())).findFirst().orElseThrow();
                        ledger.append(r, k, "KJEval 自动测试");
                    } catch (Exception e) {
                        Platform.runLater(() -> toast.setText("台账写入失败：" + e.getMessage()));
                    }
                    Platform.runLater(() -> {
                        lastRun.put(r.id(), r);
                        refresh();
                    });
                });
            } catch (Exception e) {
                Platform.runLater(() -> log.appendText("执行中止：" + e.getMessage() + "\n"));
            } finally {
                Platform.runLater(() -> {
                    running = false;
                    runAll.setDisable(false);
                    runSel.setDisable(false);
                    refresh();
                });
            }
        });
    }

    private void showDetail(LockLedger.Status s) {
        if (s == null || running) {
            return;
        }
        LockMatrix.LockCase k = s.lockCase();
        detailTitle.setText(k.id() + " · " + k.kind().label);
        StringBuilder sb = new StringBuilder();
        sb.append("逻辑关系：").append(k.describe()).append("\n依据：").append(k.basis()).append("\n测试周期：")
                .append(k.periodDays()).append(" 天\n");
        if (s.last() != null) {
            sb.append("\n最近一次：").append(D.format(Instant.ofEpochMilli(s.last().at()))).append("，")
                    .append(s.last().passed() ? "合格" : "不合格").append("，断电 ")
                    .append(s.last().cutMs() < 0 ? "未动作" : s.last().cutMs() + "ms").append("，复电 ")
                    .append(s.last().restoreMs() < 0 ? "未复电" : s.last().restoreMs() + "ms").append("，累计测试 ")
                    .append(s.tests()).append(" 次\n");
        }
        LockMatrix.CaseResult r = lastRun.get(k.id());
        if (r != null) {
            sb.append("\n本次测试记录：\n").append(String.join("\n", r.steps()));
        }
        log.setText(sb.toString());
    }

    private static TableColumn<LockLedger.Status, String> col(String title, double w, Function<LockLedger.Status, String> f) {
        TableColumn<LockLedger.Status, String> c = new TableColumn<>(title);
        c.setPrefWidth(w);
        c.setCellValueFactory(d -> new SimpleStringProperty(f.apply(d.getValue())));
        return c;
    }

    private static TableColumn<LockLedger.Status, String> pill(String title, double w, Function<LockLedger.Status, String> f) {
        TableColumn<LockLedger.Status, String> c = col(title, w, f);
        c.setCellFactory(x -> new TableCell<>() {
            @Override
            protected void updateItem(String v, boolean empty) {
                super.updateItem(v, empty);
                if (empty || v == null) {
                    setGraphic(null);
                    setText(null);
                    return;
                }
                Ui.Tone tone = switch (v) {
                    case "正常" -> Ui.Tone.GREEN;
                    case "即将到期", "已逾期" -> Ui.Tone.AMBER;
                    case "未测试" -> Ui.Tone.GRAY;
                    default -> Ui.Tone.RED;
                };
                setGraphic(Ui.pill(v, tone));
                setText(null);
            }
        });
        return c;
    }
}
