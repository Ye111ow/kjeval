package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.eval.harness.ApiClient;
import cn.edu.cumt.kjeval.eval.harness.UploadValidator;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;

import java.io.File;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * 联网上传：工作主机按 138 号文生成的文件列表与内容、各类文件生成周期统计、合规检查；
 * 也可选择在用 KJ 系统的上传目录做非侵入式分析。
 */
final class UploadPage implements Page {
    private final AppContext ctx;
    private final TableView<Path> fileTable = new TableView<>();
    private final TextArea fileView = new TextArea();
    private final TextArea validView = new TextArea();
    private final TableView<UploadValidator.TypeStats> typeTable = new TableView<>();
    private final Label uploadHead = Ui.label("", "card-sub");
    private Path uploadDir;
    /** 非侵入式分析时选择的外部目录（如在用 KJ 系统的上传目录）；为空时分析本平台工作主机的上传目录。 */
    private Path externalDir;

    UploadPage(AppContext ctx) {
        this.ctx = ctx;
    }

    @Override
    public void refresh() {
        refreshUpload(false);
    }

    /** 选中第一个包含报警记录的 YCBJ 文件（截图用）。 */
    void selectYcbjWithRecords() {
        for (Path f : fileTable.getItems()) {
            if (f.toString().contains("_YCBJ_") && readGbk(f).split("～").length > 2) {
                fileTable.getSelectionModel().select(f);
                return;
            }
        }
    }

    @Override
    public VBox view() {
        TableColumn<Path, String> name = new TableColumn<>("文件");
        name.setPrefWidth(380);
        name.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().getFileName().toString()));
        TableColumn<Path, String> type = new TableColumn<>("类型");
        type.setPrefWidth(90);
        type.setCellValueFactory(d -> new SimpleStringProperty(typeName(d.getValue().getFileName().toString())));
        fileTable.getColumns().addAll(List.of(name, type));
        fileTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        fileTable.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> showFile(b));
        VBox files = Ui.card(null, null, Ui.cardHead("上传文件", "工作主机生成的联网上传文件（GBK 编码）"), fileTable);
        VBox.setVgrow(fileTable, Priority.ALWAYS);
        files.setPrefWidth(500);
        files.setMinWidth(460);
        fileView.setEditable(false);
        fileView.setWrapText(true);
        validView.setEditable(false);
        validView.setWrapText(true);
        validView.setPrefRowCount(6);
        String[][] req = {{"CDDY", "启动或变更时"}, {"SSSJ", "≤10s"}, {"KGBH", "≤60s"}, {"YCBJ", "≤30s"},
                {"WFSJ", "每 5 分钟"}, {"LJSJ", "≤30s"}};
        Function<String, String> reqOf = t -> Arrays.stream(req).filter(r -> r[0].equals(t))
                .map(r -> r[1]).findFirst().orElse("");
        TableColumn<UploadValidator.TypeStats, String> tType = new TableColumn<>("文件类型");
        tType.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().type() + " " + typeName("_" + d.getValue().type() + "_")));
        TableColumn<UploadValidator.TypeStats, String> tCount = new TableColumn<>("文件数");
        tCount.setCellValueFactory(d -> new SimpleStringProperty(String.valueOf(d.getValue().files())));
        TableColumn<UploadValidator.TypeStats, String> tGap = new TableColumn<>("生成间隔 最小/平均/最大");
        tGap.setCellValueFactory(d -> new SimpleStringProperty(d.getValue().maxGap() < 0 ? "—（仅 1 个）"
                : d.getValue().minGap() + " / " + String.format("%.1f", d.getValue().avgGap()) + " / " + d.getValue().maxGap() + " s"));
        TableColumn<UploadValidator.TypeStats, String> tReq = new TableColumn<>("138号文要求");
        tReq.setCellValueFactory(d -> new SimpleStringProperty(reqOf.apply(d.getValue().type())));
        tType.setPrefWidth(120);
        tCount.setPrefWidth(56);
        tGap.setPrefWidth(160);
        tReq.setPrefWidth(110);
        tReq.setMinWidth(100);
        typeTable.getColumns().addAll(List.of(tType, tCount, tGap, tReq));
        typeTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        typeTable.setPrefHeight(200);
        typeTable.setMinHeight(170);
        VBox view = Ui.card(null, null, Ui.cardHead("文件内容", "按记录分行显示（原文以“～”分隔记录，以“||”结束）"), fileView,
                Ui.label("生成周期统计", "card-title"), typeTable,
                Ui.label("合规检查（安监总厅规划〔2016〕138号）", "card-title"), validView);
        VBox.setVgrow(fileView, Priority.ALWAYS);
        HBox.setHgrow(view, Priority.ALWAYS);
        files.getChildren().add(1, uploadHead);
        uploadHead.setWrapText(true);
        Button check = new Button("重新检查");
        check.getStyleClass().add("btn-primary");
        check.setOnAction(e -> refreshUpload(true));
        Button other = new Button("分析其他目录…");
        other.setOnAction(e -> {
            DirectoryChooser dc = new DirectoryChooser();
            dc.setTitle("选择 KJ 系统联网上传文件目录（非侵入式分析）");
            File f = dc.showDialog(ctx.stage);
            if (f != null) {
                externalDir = f.toPath();
                refreshUpload(true);
            }
        });
        Button mineDir = new Button("本平台上传目录");
        mineDir.setOnAction(e -> {
            externalDir = null;
            refreshUpload(true);
        });
        return AppShell.page(Ui.pageHeader("联网上传",
                "CDDY 测点定义、SSSJ 实时数据、KGBH 开关量变化、YCBJ 报警异常、WFSJ 五分钟数据；也可分析在用 KJ 系统的上传目录",
                mineDir, other, check), new HBox(16, files, view));
    }
    private static String typeName(String f) {
        for (String[] t : new String[][]{{"CDDY", "测点定义"}, {"SSSJ", "实时数据"}, {"KGBH", "开关量变化"}, {"YCBJ", "报警异常"},
                {"WFSJ", "五分钟数据"}, {"LJSJ", "累计量"}}) {
            if (f.contains("_" + t[0] + "_")) {
                return t[1];
            }
        }
        return "";
    }
    void refreshUpload(boolean validate) {
        ctx.api.run(() -> {
            if (externalDir != null) {
                return externalDir.toString();
            }
            ApiClient act = ctx.api.active();
            return act == null ? null : act.call(Packet.of("UPLOAD_DIR")).orThrow().str("dir");
        }, dir -> {
            if (dir == null) {
                return;
            }
            uploadDir = Path.of(dir);
            uploadHead.setText((externalDir == null ? "本平台工作主机上传目录：" : "非侵入式分析，外部目录：") + shown(uploadDir));
            try (Stream<Path> s = Files.list(uploadDir)) {
                List<Path> files = s.filter(f -> f.toString().endsWith(".TXT")).sorted((x, y) -> y.getFileName().toString()
                        .compareTo(x.getFileName().toString())).toList();
                Path sel = fileTable.getSelectionModel().getSelectedItem();
                fileTable.setItems(FXCollections.observableArrayList(files));
                if (sel != null) {
                    fileTable.getSelectionModel().select(sel);
                }
            } catch (Exception e) {
                ctx.toast.setText("读取上传目录失败：" + e.getMessage());
            }
            if (validate) {
                try {
                    UploadValidator.Result r = UploadValidator.validate(uploadDir, ctx.mine);
                    validView.setText(((r.violations() == 0 ? "✓ 合规" : "✕ 发现 " + r.violations() + " 处不合规") + "\n"
                            + String.join("\n", r.notes())).replace(uploadDir.toString(), shown(uploadDir).toString()));
                    typeTable.setItems(FXCollections.observableArrayList(r.types()));
                } catch (Exception e) {
                    validView.setText("检查失败：" + e.getMessage());
                }
            }
        });
    }
    private static Path shown(Path p) {
        Path base = Path.of("").toAbsolutePath();
        Path abs = p.toAbsolutePath();
        return abs.startsWith(base) ? base.relativize(abs) : p;
    }
    private static String readGbk(Path f) {
        try {
            return new String(Files.readAllBytes(f), Charset.forName("GBK"));
        } catch (Exception e) {
            return "";
        }
    }
    private void showFile(Path f) {
        if (f == null) {
            return;
        }
        try {
            String text = new String(Files.readAllBytes(f), Charset.forName("GBK"));
            fileView.setText(text.replace("～", "～\n"));
        } catch (Exception e) {
            fileView.setText("读取失败：" + e.getMessage());
        }
    }
}
