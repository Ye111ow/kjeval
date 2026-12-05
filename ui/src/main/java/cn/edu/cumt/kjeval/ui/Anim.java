package cn.edu.cumt.kjeval.ui;

import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.ParallelTransition;
import javafx.animation.Timeline;
import javafx.animation.TranslateTransition;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.layout.StackPane;
import javafx.util.Duration;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 克制的界面动效：数字滚动、页面淡入、呼吸点。 */
public final class Anim {
    private static final Pattern LEAD_INT = Pattern.compile("^(\\d+)(.*)$");

    private Anim() {
    }

    /** 文本以整数开头时，从旧值滚动到新值（400ms）；否则直接替换。 */
    public static void number(Label label, String text) {
        String old = label.getText() == null ? "" : label.getText();
        if (old.equals(text)) {
            return;
        }
        Matcher a = LEAD_INT.matcher(old);
        Matcher b = LEAD_INT.matcher(text);
        if (!a.matches() || !b.matches()) {
            label.setText(text);
            return;
        }
        int from = Integer.parseInt(a.group(1));
        int to = Integer.parseInt(b.group(1));
        String tail = b.group(2);
        if (from == to) {
            label.setText(text);
            return;
        }
        SimpleDoubleProperty v = new SimpleDoubleProperty(from);
        v.addListener((o, x, y) -> label.setText(Math.round(y.doubleValue()) + tail));
        new Timeline(new KeyFrame(Duration.millis(400), new KeyValue(v, to, Interpolator.EASE_OUT))).play();
    }

    /** 页面切换：淡入并上移 8px。 */
    public static void enter(Node n) {
        n.setOpacity(0);
        n.setTranslateY(8);
        FadeTransition f = new FadeTransition(Duration.millis(220), n);
        f.setToValue(1);
        TranslateTransition t = new TranslateTransition(Duration.millis(220), n);
        t.setToY(0);
        t.setInterpolator(Interpolator.EASE_OUT);
        new ParallelTransition(f, t).play();
    }

    /** 呼吸点：表示“实时”或“在线”。 */
    public static StackPane liveDot(Color color) {
        Circle halo = new Circle(7, color.deriveColor(0, 1, 1, 0.25));
        Circle dot = new Circle(4, color);
        StackPane p = new StackPane(halo, dot);
        p.setMinSize(16, 16);
        p.setMaxSize(16, 16);
        Timeline t = new Timeline(
                new KeyFrame(Duration.ZERO, new KeyValue(halo.scaleXProperty(), 0.6), new KeyValue(halo.scaleYProperty(), 0.6),
                        new KeyValue(halo.opacityProperty(), 0.9)),
                new KeyFrame(Duration.millis(1400), new KeyValue(halo.scaleXProperty(), 1.4, Interpolator.EASE_OUT),
                        new KeyValue(halo.scaleYProperty(), 1.4, Interpolator.EASE_OUT), new KeyValue(halo.opacityProperty(), 0)));
        t.setCycleCount(Timeline.INDEFINITE);
        t.play();
        return p;
    }
}
