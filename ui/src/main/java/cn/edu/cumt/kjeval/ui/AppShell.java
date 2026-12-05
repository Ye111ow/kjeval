package cn.edu.cumt.kjeval.ui;

import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/** 应用外壳：左侧导航栏（品牌、导航项、连接信息卡）+ 右侧页面区。 */
public final class AppShell extends BorderPane {
    private final VBox nav = new VBox(4);
    private final StackPane pages = new StackPane();
    private final ToggleGroup group = new ToggleGroup();
    private final List<ToggleButton> items = new ArrayList<>();
    private final Label connTitle = Ui.label("调度中心", "conn-title");
    private final Label connText = Ui.label("未连接", "conn-text");
    private IntConsumer onSwitch = i -> { };
    private final Label userText = Ui.label("未登录（只读）", "conn-text");
    private final Button userBtn = new Button("登录");
    private final Button alarmBtn = new Button();
    private final Timeline flash = new Timeline(
            new KeyFrame(Duration.ZERO, e -> alarmBtn.setOpacity(1)),
            new KeyFrame(Duration.millis(500), e -> alarmBtn.setOpacity(0.35)),
            new KeyFrame(Duration.millis(1000), e -> alarmBtn.setOpacity(1)));

    public AppShell(String role) {
        Label mark = new Label("KJ");
        mark.getStyleClass().add("brand-mark");
        VBox names = new VBox(1, Ui.label("KJEval", "brand-title"), Ui.label("矿井监控通信可靠性" + role, "brand-sub"));
        HBox brand = new HBox(10, mark, names);
        brand.setAlignment(Pos.CENTER_LEFT);
        connText.setWrapText(true);
        HBox live = new HBox(6, Anim.liveDot(Color.web("#059669")), Ui.label("实时连接", "conn-live"));
        live.setAlignment(Pos.CENTER_LEFT);
        VBox conn = new VBox(4, live, connTitle, connText);
        conn.getStyleClass().add("conn-card");
        Region spacer = new Region();
        ScrollPane navScroll = new ScrollPane(nav);
        navScroll.setFitToWidth(true);
        navScroll.getStyleClass().add("nav-scroll");
        navScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox.setVgrow(navScroll, Priority.ALWAYS);
        spacer.setMinHeight(8);
        userBtn.getStyleClass().add("btn-small");
        HBox userRow = new HBox(8, userText, Ui.grow(), userBtn);
        userRow.setAlignment(Pos.CENTER_LEFT);
        VBox user = new VBox(4, Ui.label("当前用户", "conn-title"), userRow);
        user.getStyleClass().add("conn-card");
        VBox.setMargin(user, new Insets(0, 0, 8, 0));
        alarmBtn.getStyleClass().add("alarm-light");
        alarmBtn.setMaxWidth(Double.MAX_VALUE);
        alarmBtn.setVisible(false);
        alarmBtn.setManaged(false);
        VBox.setMargin(alarmBtn, new Insets(0, 0, 8, 0));
        flash.setCycleCount(Animation.INDEFINITE);
        VBox side = new VBox(brand, navScroll, spacer, alarmBtn, user, conn);
        side.getStyleClass().add("sidebar");
        setLeft(side);
        setCenter(pages);
    }

    public void setOnSwitch(IntConsumer onSwitch) {
        this.onSwitch = onSwitch;
    }

    /** 在导航栏中加入分组标题。 */
    public void addSection(String name) {
        nav.getChildren().add(Ui.label(name, "nav-section"));
    }

    /** icon 为 Feather 图标编码，如 fth-grid。 */
    public void addPage(String icon, String name, Node page) {
        org.kordamp.ikonli.javafx.FontIcon i = new org.kordamp.ikonli.javafx.FontIcon(icon);
        i.setIconSize(17);
        i.getStyleClass().add("nav-icon");
        ToggleButton b = new ToggleButton(name, i);
        b.getStyleClass().setAll("nav-item");
        b.setToggleGroup(group);
        b.setMaxWidth(Double.MAX_VALUE);
        int index = items.size();
        b.setOnAction(e -> select(index));
        items.add(b);
        nav.getChildren().add(b);
        page.setVisible(items.size() == 1);
        pages.getChildren().add(page);
        if (items.size() == 1) {
            b.setSelected(true);
        }
    }

    public void select(int index) {
        items.get(index).setSelected(true);
        for (int k = 0; k < pages.getChildren().size(); k++) {
            Node p = pages.getChildren().get(k);
            boolean show = k == index;
            if (show && !p.isVisible()) {
                Anim.enter(p);
            }
            p.setVisible(show);
        }
        onSwitch.accept(index);
    }

    /**
     * 光报警（AQ 6201 第5.6.12.2条）：有报警对象时显示红色闪烁按钮；鸣响时按钮文字提示“点击消音”（第5.6.12.1条）。
     */
    public void setAlarm(int count, boolean ringing, Runnable onSilence) {
        boolean on = count > 0;
        alarmBtn.setVisible(on);
        alarmBtn.setManaged(on);
        alarmBtn.setText("⚠ 报警 " + count + " 处" + (ringing ? " · 点击消音" : " · 已消音"));
        alarmBtn.setOnAction(e -> onSilence.run());
        if (on && ringing) {
            flash.play();
        } else {
            flash.stop();
            alarmBtn.setOpacity(1);
        }
    }

    /** 用户区：显示当前用户，按钮登录或注销。 */
    public void setUser(String label, Runnable onClick) {
        userText.setText(label == null || label.isEmpty() ? "未登录（只读）" : label);
        userBtn.setText(label == null || label.isEmpty() ? "登录" : "注销");
        userBtn.setOnAction(e -> onClick.run());
    }

    public void setConnection(String title, String text) {
        connTitle.setText(title);
        connText.setText(text);
    }

    /** 标准页面容器：标题行 + 内容，内容区域可伸展。 */
    public static VBox page(Node header, Node body) {
        VBox p = new VBox(header, body);
        p.getStyleClass().add("page");
        VBox.setVgrow(body, Priority.ALWAYS);
        return p;
    }
}
