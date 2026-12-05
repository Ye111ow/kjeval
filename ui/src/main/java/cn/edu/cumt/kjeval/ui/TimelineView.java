package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.proxy.Direction;
import cn.edu.cumt.kjeval.proxy.ProxyEvent;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.ScrollPane;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.scene.text.TextAlignment;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 消息时序回放：把代理记录的事件画成时序图。三条生命线依次是客户端一侧、故障代理、服务端一侧；
 * 代理向服务端写出的数据画成蓝色箭头，向客户端写出的画成橙色箭头，注入的故障在代理生命线上用红色标记并附文字。
 */
public final class TimelineView extends ScrollPane {
    private static final int MAX_EVENTS = 400;
    private static final double ROW = 22;
    private final Canvas canvas = new Canvas(760, 200);
    private List<ProxyEvent> events = List.of();
    private String leftName = "客户端";
    private String rightName = "服务端";

    public TimelineView() {
        setContent(canvas);
        setFitToWidth(true);
        setStyle("-fx-background: #FFFFFF; -fx-background-color: #FFFFFF;");
        widthProperty().addListener((o, a, b) -> draw());
    }

    private long startEpoch;

    /** startEpochMillis 为事件相对时间的起点（epoch 毫秒），用于显示实际时刻；为 0 时显示相对毫秒。 */
    public void show(List<ProxyEvent> events, boolean serverRole, long startEpochMillis) {
        this.startEpoch = startEpochMillis;
        show(events, serverRole);
    }

    public void show(List<ProxyEvent> events, boolean serverRole) {
        this.events = events == null ? List.of() : events.subList(0, Math.min(events.size(), MAX_EVENTS));
        this.leftName = serverRole ? "地面中心站" : "被测客户端";
        this.rightName = serverRole ? "井下分站" : "参考服务端";
        draw();
    }

    private void draw() {
        double w = Math.max(640, getWidth() - 16);
        double h = 70 + events.size() * ROW + 20;
        canvas.setWidth(w);
        canvas.setHeight(h);
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.setFill(Palette.SURFACE);
        g.fillRect(0, 0, w, h);
        double xl = 150;
        double xp = w * 0.55;
        double xr = w - 120;
        g.setTextBaseline(VPos.CENTER);
        g.setTextAlign(TextAlignment.CENTER);
        g.setFont(Font.font(null, FontWeight.BOLD, 12));
        String[] names = {leftName, "故障代理", rightName};
        double[] xs = {xl, xp, xr};
        for (int i = 0; i < 3; i++) {
            g.setFill(i == 1 ? Color.web("#EFF6FF") : Palette.PAGE);
            g.fillRoundRect(xs[i] - 68, 6, 136, 28, 12, 12);
            g.setStroke(i == 1 ? Color.web("#BFDBFE") : Palette.BORDER);
            g.setLineWidth(1);
            g.strokeRoundRect(xs[i] - 68, 6, 136, 28, 12, 12);
            g.setFill(i == 1 ? Palette.SERIES[0] : Palette.INK);
            g.fillText(names[i], xs[i], 20);
            g.setStroke(Palette.GRID);
            g.setLineWidth(1);
            g.setLineDashes(4, 4);
            g.strokeLine(xs[i], 32, xs[i], h - 10);
            g.setLineDashes((double[]) null);
        }
        if (events.isEmpty()) {
            g.setFill(Palette.INK_2);
            g.setFont(Font.font(12));
            g.fillText("该场景没有记录到代理事件", w / 2, 60);
            return;
        }
        // 图例
        g.setFont(Font.font(11));
        g.setTextAlign(TextAlignment.LEFT);
        legend(g, 8, 46, Palette.SERIES[0], "代理→分站（轮询/控制）");
        legend(g, 168, 46, Palette.SERIES[1], "代理→中心站（数据/应答）");
        g.setFill(Palette.CRITICAL);
        g.fillText("⚡ 注入的链路故障", 340, 46);
        double y = 70;
        for (ProxyEvent e : events) {
            g.setTextAlign(TextAlignment.LEFT);
            g.setFont(Font.font(10.5));
            g.setFill(Palette.INK_MUTED);
            String when = startEpoch > 0 ? LocalTime.ofInstant(Instant.ofEpochMilli(startEpoch + e.tMicros() / 1000),
                    ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm:ss.SSS"))
                    : String.format("%8.1fms", e.tMicros() / 1000.0);
            g.fillText(when + "  #" + e.conn(), 4, y);
            switch (e.kind()) {
                case "WRITE" -> {
                    boolean up = e.direction() == Direction.UP;
                    double from = xp;
                    double to = up ? xr : xl;
                    Color c = up ? Palette.SERIES[0] : Palette.SERIES[1];
                    arrow(g, from, to, y, c);
                    String label = e.bytes() + "B " + frameName(e.preview()) + (e.note() == null ? "" : "  [" + e.note() + "]");
                    g.setFont(Font.font(10.5));
                    g.setFill(Palette.INK);
                    g.setTextAlign(TextAlignment.CENTER);
                    g.fillText(label, (from + to) / 2, y - 7);
                }
                case "FAULT" -> {
                    String text = "⚡ " + clip(e.note(), 60);
                    Font f = Font.font(null, FontWeight.BOLD, 11);
                    Text probe = new Text(text);
                    probe.setFont(f);
                    double tw = Math.min(w - xp - 20, probe.getLayoutBounds().getWidth() + 18);
                    g.setFill(Palette.CRITICAL_SOFT);
                    g.fillRoundRect(xp + 8, y - 9, tw, 18, 18, 18);
                    g.setStroke(Palette.CRITICAL_BORDER);
                    g.setLineWidth(1);
                    g.strokeRoundRect(xp + 8, y - 9, tw, 18, 18, 18);
                    g.setFill(Palette.CRITICAL);
                    g.fillOval(xp - 5, y - 5, 10, 10);
                    g.setFont(Font.font(null, FontWeight.BOLD, 11));
                    g.setTextAlign(TextAlignment.LEFT);
                    g.fillText(text, xp + 16, y);
                }
                default -> {
                    g.setFill(Palette.INK_2);
                    g.setFont(Font.font(11));
                    g.setTextAlign(TextAlignment.LEFT);
                    String what = switch (e.kind()) {
                        case "OPEN" -> "建立连接";
                        case "CLOSE" -> "关闭";
                        default -> "异常";
                    };
                    g.fillRect(xp - 3, y - 3, 6, 6);
                    g.fillText(what + (e.note() == null ? "" : "：" + clip(e.note(), 50)), xp + 10, y);
                }
            }
            y += ROW;
        }
    }

    private static void legend(GraphicsContext g, double x, double y, Color c, String text) {
        g.setStroke(c);
        g.setLineWidth(2);
        g.strokeLine(x, y, x + 16, y);
        g.setFill(Palette.INK_2);
        g.fillText(text, x + 20, y);
    }

    private static void arrow(GraphicsContext g, double from, double to, double y, Color c) {
        g.setStroke(c);
        g.setFill(c);
        g.setLineWidth(2);
        g.strokeLine(from, y, to, y);
        double dir = Math.signum(to - from);
        g.fillPolygon(new double[]{to, to - dir * 8, to - dir * 8}, new double[]{y, y - 4, y + 4}, 3);
    }

    /** KJ 帧（55 aa 开头）显示帧类型，其他数据显示预览。 */
    static String frameName(String preview) {
        if (preview != null && preview.startsWith("55 aa")) {
            String[] t = preview.split(" ");
            if (t.length > 5) {
                String name = switch (t[4]) {
                    case "01" -> "轮询";
                    case "81" -> "实时数据";
                    case "02" -> "控制命令";
                    case "82" -> "控制确认";
                    case "03" -> "续传请求";
                    case "83" -> "续传数据";
                    case "04" -> "对时";
                    case "84" -> "对时应答";
                    default -> "帧0x" + t[4];
                };
                return name + "·分站" + Integer.parseInt(t[5], 16);
            }
            return "帧片段";
        }
        return preview == null || preview.isEmpty() ? "" : "片段 " + clip(preview, 20);
    }

    private static String clip(String s, int n) {
        if (s == null) {
            return "";
        }
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }
}
