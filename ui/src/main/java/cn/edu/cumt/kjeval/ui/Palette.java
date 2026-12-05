package cn.edu.cumt.kjeval.ui;

import javafx.scene.paint.Color;

/**
 * 画布绘图用的颜色，与样式表 kjeval.css 保持一致。
 * 系列色按固定顺序取用：品牌蓝、橙、青（三色两两通过色盲区分校验）；状态色只用于通过/失败，且总与图标、文字同时出现。
 */
public final class Palette {
    public static final Color SURFACE = Color.web("#FFFFFF");
    public static final Color PAGE = Color.web("#F8FAFC");
    public static final Color INK = Color.web("#0F172A");
    public static final Color INK_2 = Color.web("#475569");
    public static final Color INK_MUTED = Color.web("#94A3B8");
    public static final Color GRID = Color.web("#F1F5F9");
    public static final Color BORDER = Color.web("#E2E8F0");
    public static final Color[] SERIES = {Color.web("#2563EB"), Color.web("#EB6834"), Color.web("#1BAF7A")};
    public static final Color GOOD = Color.web("#059669");
    public static final Color AMBER = Color.web("#D97706");
    public static final Color CRITICAL = Color.web("#DC2626");
    public static final Color CRITICAL_SOFT = Color.web("#FEF2F2");
    public static final Color CRITICAL_BORDER = Color.web("#FECACA");

    private Palette() {
    }
}
