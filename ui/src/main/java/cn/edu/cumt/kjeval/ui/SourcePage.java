package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.Table19;
import cn.edu.cumt.kjeval.kj.model.Thresholds;
import javafx.beans.property.SimpleStringProperty;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/** 数据来源与规则：每个测点的数据出处与判定依据，以及表 19 门限。 */
final class SourcePage implements Page {
    private final MineConfig mine;

    SourcePage(MineConfig mine) {
        this.mine = mine;
    }

    @Override
    public VBox view() {
        TableView<String[]> map = new TableView<>();
        String[] heads = {"区域", "测点", "设置地点", "数据来源绑定", "报警/断电/复电", "依据"};
        double[] widths = {150, 190, 140, 160, 130, 360};
        for (int i = 0; i < heads.length; i++) {
            final int k = i;
            TableColumn<String[], String> c = new TableColumn<>(heads[i]);
            c.setPrefWidth(widths[i]);
            c.setCellValueFactory(d -> new SimpleStringProperty(d.getValue()[k]));
            map.getColumns().add(c);
        }
        for (RegionConfig r : mine.regions()) {
            for (PointConfig p : r.points()) {
                Thresholds t = p.thresholds();
                map.getItems().add(new String[]{r.id() + " " + r.name(), p.id() + " " + p.name(), p.location(), p.source(),
                        t == null ? "—" : t.alarm() + " / " + (t.cut() == null ? "—" : t.cut()) + " / "
                                + (t.restore() == null ? "—" : "<" + t.restore()), t == null ? "" : t.basis()});
            }
        }
        map.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        StringBuilder sb = new StringBuilder();
        sb.append("① 公开数据集：Kozielski M., Sikora M., Wróbel Ł. Methane 数据集（波兰上西里西亚煤矿，1s 采样），Mendeley Data，")
                .append("DOI 10.17632/yd7vw4c5mk.1，CC BY 4.0；数据论文 Data in Brief 39 (2021) 107457。\n")
                .append("   截取 2014-04-12 04:00–08:00（采煤机持续割煤），区域18 的测点与论文图1 原始位置一一对应；区域19、20 为演示映射。\n")
                .append("② 参数化模拟：一氧化碳（基线约6ppm，报警门限24ppm 依据规程第541条）、局部通风机开停（由测试接口设定），界面与报告均标注“模拟值”。\n")
                .append("③ 硬件接入：按设备模板经 Modbus 接入（j2mod；TCP 已联调，RTU 驱动未接设备测试）；没有实物时由仿真 I/O 站提供真实的 Modbus 报文。\n")
                .append("④ 测试注入：模拟通标准气样，注入值带“标校”状态位（138号文表7 bit2）。\n\n")
                .append("门限：《煤矿安全规程》（2025年版，应急管理部令第17号，2026-02-01施行）第536条表19：\n");
        Table19.rows().forEach((k, v) -> sb.append("   ").append(k).append("：报警≥").append(v.alarm())
                .append(v.cut() == null ? "（不断电）" : "，断电≥" + v.cut() + "，复电<" + v.restore()).append('\n'));
        TextArea text = new TextArea(sb.toString());
        text.setEditable(false);
        text.setWrapText(true);
        text.setPrefRowCount(14);
        VBox body = new VBox(16, Ui.card(null, null, Ui.cardHead("测点映射", "每个测点的数据来源与判定依据"), map),
                Ui.card(null, null, Ui.label("数据来源与依据", "card-title"), text));
        VBox.setVgrow(body.getChildren().get(0), Priority.ALWAYS);
        return AppShell.page(Ui.pageHeader("数据来源与规则", "所有演示数据都有出处；没有实测来源的量一律标注为模拟值"), body);
    }
}
