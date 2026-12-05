package cn.edu.cumt.kjeval.ui;

import com.fasterxml.jackson.databind.JsonNode;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** 以 JSON 行为数据的表格工具。 */
public final class Tables {
    private Tables() {
    }

    public static TableColumn<JsonNode, String> col(String title, double width, String key) {
        return col(title, width, n -> text(n, key));
    }

    public static TableColumn<JsonNode, String> col(String title, double width, Function<JsonNode, String> f) {
        TableColumn<JsonNode, String> c = new TableColumn<>(title);
        c.setPrefWidth(width);
        c.setCellValueFactory(d -> new SimpleStringProperty(f.apply(d.getValue())));
        return c;
    }

    /** 状态列：单元格内显示胶囊标签（图标 + 文字 + 颜色），mapper 返回文字，tone 决定色调。 */
    public static TableColumn<JsonNode, String> pillCol(String title, double width, Function<JsonNode, String> f,
                                                         Function<String, Ui.Tone> tone) {
        TableColumn<JsonNode, String> c = col(title, width, f);
        c.setCellFactory(x -> new TableCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(null);
                setGraphic(empty || item == null || item.isEmpty() ? null : Ui.pill(item, tone.apply(item)));
            }
        });
        return c;
    }

    /** 提交/任务状态的胶囊色调。 */
    public static Ui.Tone statusTone(String label) {
        if (label.contains("完成") || label.contains("在线") || label.contains("驳回")) {
            return Ui.Tone.GREEN;
        }
        if (label.contains("异常") || label.contains("离线") || label.contains("已确认")) {
            return Ui.Tone.RED;
        }
        if (label.contains("待确认")) {
            return Ui.Tone.AMBER;
        }
        if (label.contains("评测中") || label.contains("派发")) {
            return Ui.Tone.BLUE;
        }
        return Ui.Tone.GRAY;
    }

    public static String text(JsonNode n, String key) {
        JsonNode v = n.get(key);
        return v == null || v.isNull() ? "" : v.asText();
    }

    /** 刷新数据时保持原来的选中行（按 id 字段匹配）。 */
    public static void setItems(TableView<JsonNode> t, JsonNode items, String idKey) {
        String selected = t.getSelectionModel().getSelectedItem() == null ? null
                : text(t.getSelectionModel().getSelectedItem(), idKey);
        List<JsonNode> list = new ArrayList<>();
        if (items != null) {
            items.forEach(list::add);
        }
        t.setItems(FXCollections.observableArrayList(list));
        if (selected != null) {
            for (JsonNode n : list) {
                if (selected.equals(text(n, idKey))) {
                    t.getSelectionModel().select(n);
                    break;
                }
            }
        }
    }

    public static String statusLabel(String status) {
        return switch (status == null ? "" : status) {
            case "DONE" -> "✓ 已完成";
            case "FAILED" -> "✕ 异常";
            case "RUNNING" -> "◐ 评测中";
            case "DISPATCHED" -> "◐ 已派发";
            default -> "○ 排队中";
        };
    }
}
