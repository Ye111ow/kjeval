package cn.edu.cumt.kjeval.ui;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.function.IntConsumer;

/** 界面构件：卡片、胶囊标签、统计卡、页面标题、分段切换、负载条。样式见 kjeval.css。 */
public final class Ui {
    /** 胶囊色调。 */
    public enum Tone { GREEN, AMBER, RED, BLUE, GRAY }

    private Ui() {
    }

    /**
     * 节点是否真正显示在屏幕上：窗口在显示，且它和所有父容器都可见。
     * 页面切换只把其他页面设为不可见，动画画布据此判断是否需要重绘，避免隐藏的页面在后台持续绘制。
     */
    public static boolean showing(Node n) {
        if (n.getScene() == null || n.getScene().getWindow() == null || !n.getScene().getWindow().isShowing()) {
            return false;
        }
        for (Node p = n; p != null; p = p.getParent()) {
            if (!p.isVisible()) {
                return false;
            }
        }
        return true;
    }

    /** 帧间隔下限（纳秒）：软件绘制的三维视图限制在约 30 帧/秒。 */
    public static final long FRAME_NS = 33_000_000L;

    public static Label label(String text, String style) {
        Label l = new Label(text);
        l.getStyleClass().add(style);
        return l;
    }

    public static Region grow() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        return r;
    }

    public static VBox card(String title, String sub, Node... content) {
        VBox box = new VBox();
        box.getStyleClass().add("card");
        if (title != null) {
            VBox head = new VBox(2, label(title, "card-title"));
            if (sub != null) {
                head.getChildren().add(label(sub, "card-sub"));
            }
            box.getChildren().add(head);
        }
        box.getChildren().addAll(content);
        return box;
    }

    /** 带右侧操作区的卡片标题。 */
    public static HBox cardHead(String title, String sub, Node... actions) {
        VBox t = new VBox(2, label(title, "card-title"));
        if (sub != null) {
            t.getChildren().add(label(sub, "card-sub"));
        }
        HBox h = new HBox(10, t, grow());
        h.getChildren().addAll(actions);
        h.setAlignment(Pos.CENTER_LEFT);
        return h;
    }

    public static Label pill(String text, Tone tone) {
        Label l = new Label(text);
        l.getStyleClass().addAll("pill", "pill-" + tone.name().toLowerCase());
        return l;
    }

    public static void setPill(Label l, String text, Tone tone) {
        l.setText(text);
        l.getStyleClass().removeIf(s -> s.startsWith("pill-"));
        l.getStyleClass().add("pill-" + tone.name().toLowerCase());
    }

    public static Label chip(String text) {
        return label(text, "chip");
    }

    /** 统计卡：左侧图标，右侧大号数字和说明。 */
    public static HBox stat(String icon, Tone tone, Label value, String name) {
        org.kordamp.ikonli.javafx.FontIcon fi = new org.kordamp.ikonli.javafx.FontIcon(icon);
        fi.setIconSize(20);
        StackPane i = new StackPane(fi);
        i.getStyleClass().addAll("stat-icon", "icon-" + tone.name().toLowerCase());
        value.getStyleClass().add("stat-value");
        HBox h = new HBox(14, i, new VBox(2, value, label(name, "stat-label")));
        h.setAlignment(Pos.CENTER_LEFT);
        h.getStyleClass().addAll("card", "stat");
        h.setStyle("-fx-padding: 16 20 16 20;");
        HBox.setHgrow(h, Priority.ALWAYS);
        h.setMaxWidth(Double.MAX_VALUE);
        return h;
    }

    public static HBox pageHeader(String title, String sub, Node... actions) {
        VBox t = new VBox(4, label(title, "page-title"), label(sub, "page-sub"));
        HBox h = new HBox(10, t, grow());
        h.getChildren().addAll(actions);
        h.setAlignment(Pos.CENTER_LEFT);
        return h;
    }

    /** 分段切换：选中第 i 项时调用 onSelect(i)。 */
    public static HBox segmented(List<String> items, IntConsumer onSelect) {
        HBox box = new HBox();
        box.getStyleClass().add("segmented");
        box.setMaxWidth(Region.USE_PREF_SIZE);
        ToggleGroup g = new ToggleGroup();
        for (int i = 0; i < items.size(); i++) {
            ToggleButton b = new ToggleButton(items.get(i));
            b.getStyleClass().setAll("seg-item");
            b.setToggleGroup(g);
            int idx = i;
            b.setOnAction(e -> {
                if (!b.isSelected()) {
                    b.setSelected(true);
                }
                onSelect.accept(idx);
            });
            box.getChildren().add(b);
        }
        ((ToggleButton) box.getChildren().get(0)).setSelected(true);
        return box;
    }

    public static void selectSegment(HBox seg, int i) {
        ToggleButton b = (ToggleButton) seg.getChildren().get(i);
        b.setSelected(true);
        b.fire();
    }

    /** 负载条：已用 used / 总量 total。 */
    public static StackPane meter(double used, double total) {
        Region track = new Region();
        track.getStyleClass().add("meter-track");
        track.setMaxWidth(Double.MAX_VALUE);
        Region fill = new Region();
        fill.getStyleClass().add("meter-fill");
        StackPane p = new StackPane(track, fill);
        StackPane.setAlignment(fill, Pos.CENTER_LEFT);
        fill.maxWidthProperty().bind(p.widthProperty().multiply(total <= 0 ? 0 : Math.min(1, used / total)));
        fill.setVisible(used > 0);
        return p;
    }
}
