package cn.edu.cumt.kjeval.ui;

import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.util.Duration;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 截图脚本：按顺序执行界面操作，等待数据加载后把整个窗口保存为 PNG，用于报告配图。
 * 在没有桌面的环境中配合 Monocle 无头渲染使用。
 */
public final class Shots {
    private record Step(Runnable action, long waitMs, String file) {
    }

    private final Scene scene;
    private final File dir;
    private final List<Step> steps = new ArrayList<>();

    public Shots(Scene scene, String dir) {
        this.scene = scene;
        this.dir = new File(dir);
        this.dir.mkdirs();
    }

    public Shots step(Runnable action, long waitMs, String file) {
        steps.add(new Step(action, waitMs, file));
        return this;
    }

    public void run() {
        next(0);
    }

    private void next(int i) {
        if (i >= steps.size()) {
            Platform.exit();
            System.exit(0);
            return;
        }
        Step s = steps.get(i);
        if (s.action() != null) {
            s.action().run();
        }
        PauseTransition p = new PauseTransition(Duration.millis(s.waitMs()));
        p.setOnFinished(e -> {
            if (s.file() != null) {
                save(scene.snapshot(null), new File(dir, s.file()));
            }
            next(i + 1);
        });
        p.play();
    }

    static void save(WritableImage img, File f) {
        int w = (int) img.getWidth();
        int h = (int) img.getHeight();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        PixelReader pr = img.getPixelReader();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                out.setRGB(x, y, pr.getArgb(x, y));
            }
        }
        try {
            ImageIO.write(out, "png", f);
            System.out.println("已保存截图 " + f.getPath());
        } catch (IOException e) {
            System.err.println("截图保存失败：" + e.getMessage());
        }
    }
}
