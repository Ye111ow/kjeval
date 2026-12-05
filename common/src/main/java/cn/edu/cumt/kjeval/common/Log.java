package cn.edu.cumt.kjeval.common;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.logging.ConsoleHandler;
import java.util.logging.FileHandler;
import java.util.logging.Formatter;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * 日志（基于 java.util.logging）：一行一条，带时间和级别；同时输出到控制台和滚动文件
 * runtime/logs/组件名-序号.log（单个 1MB，保留 5 个）。各进程启动时调用 {@link #init(String)}。
 */
public final class Log {
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault());
    private static final Logger LOG = Logger.getLogger("kjeval");

    static {
        LOG.setUseParentHandlers(false);
        ConsoleHandler c = new ConsoleHandler();
        c.setFormatter(new Line());
        c.setLevel(Level.ALL);
        LOG.addHandler(c);
    }

    private Log() {
    }

    /** 打开滚动日志文件（组件名如 center-A、station-18、link）。 */
    public static synchronized void init(String component) {
        try {
            Path dir = Path.of("runtime", "logs");
            Files.createDirectories(dir);
            Handler f = new FileHandler(dir.resolve(component + "-%g.log").toString(), 1 << 20, 5, true);
            f.setFormatter(new Line());
            f.setEncoding("UTF-8");
            LOG.addHandler(f);
        } catch (IOException e) {
            LOG.warning("日志文件打开失败，只输出到控制台：" + e.getMessage());
        }
    }

    public static void info(String msg) {
        LOG.info(msg);
    }

    public static void warn(String msg) {
        LOG.warning(msg);
    }

    /** 一行格式：[时间] [级别] 消息。 */
    private static final class Line extends Formatter {
        @Override
        public String format(LogRecord r) {
            String level = r.getLevel() == Level.WARNING ? "警告" : r.getLevel() == Level.SEVERE ? "错误" : "信息";
            return "[" + TS.format(Instant.ofEpochMilli(r.getMillis())) + "] [" + level + "] " + r.getMessage()
                    + System.lineSeparator();
        }
    }
}
