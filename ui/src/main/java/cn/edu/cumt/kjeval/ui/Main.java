package cn.edu.cumt.kjeval.ui;

import javafx.application.Application;

/** 测评平台桌面端入口（类路径方式启动 JavaFX 时，入口类不能直接继承 Application）。 */
public final class Main {
    public static void main(String[] args) {
        Application.launch(KjEvalApp.class, args);
    }
}
