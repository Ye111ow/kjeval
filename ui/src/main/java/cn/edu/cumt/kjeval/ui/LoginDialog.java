package cn.edu.cumt.kjeval.ui;

import javafx.application.Platform;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;

import java.util.Optional;

/** 登录与口令确认对话框（AQ 6201 第5.6.1条：参数设置、控制等应使用密码操作）。 */
final class LoginDialog {
    private LoginDialog() {
    }

    /** 返回 {用户名, 口令}；取消时为空。 */
    static Optional<String[]> ask(String title, String header, String user, boolean userEditable) {
        Dialog<String[]> d = new Dialog<>();
        d.setTitle(title);
        d.setHeaderText(header);
        TextField u = new TextField(user == null ? "" : user);
        u.setEditable(userEditable);
        u.setPromptText("用户名");
        PasswordField p = new PasswordField();
        p.setPromptText("口令");
        GridPane g = new GridPane();
        g.setHgap(10);
        g.setVgap(10);
        g.addRow(0, Ui.label("用户名", "form-label"), u);
        g.addRow(1, Ui.label("口令", "form-label"), p);
        d.getDialogPane().setContent(g);
        d.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        d.setResultConverter(b -> b == ButtonType.OK ? new String[]{u.getText().strip(), p.getText()} : null);
        Platform.runLater(() -> (userEditable ? u : p).requestFocus());
        return d.showAndWait();
    }
}
