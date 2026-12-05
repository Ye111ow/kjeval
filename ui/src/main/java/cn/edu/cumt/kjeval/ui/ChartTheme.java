package cn.edu.cumt.kjeval.ui;

import javafx.scene.paint.Color;

/** 画布图表的配色：桌面端用浅色，智慧大屏用深色。系列色在深色底上取更亮的同色相。 */
public record ChartTheme(Color surface, Color ink, Color ink2, Color muted, Color grid, Color border, Color[] series) {
    public static final ChartTheme LIGHT = new ChartTheme(Palette.SURFACE, Palette.INK, Palette.INK_2, Palette.INK_MUTED,
            Palette.GRID, Palette.BORDER, Palette.SERIES);
    public static final ChartTheme DARK = new ChartTheme(Color.web("#0F1B33"), Color.web("#E2E8F0"), Color.web("#CBD5E1"),
            Color.web("#7B8BA8"), Color.web("#1A2945"), Color.web("#2A3B5C"),
            new Color[]{Color.web("#60A5FA"), Color.web("#FB923C"), Color.web("#34D399")});
}
