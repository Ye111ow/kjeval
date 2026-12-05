package cn.edu.cumt.kjeval.eval;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.kj.center.DemoAccounts;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * 仿真监控系统启停（跨平台，Windows 下由 bin\kj-system.cmd 调用，功能与 bin/kj-system.sh 相同）。
 * 用法：SystemCli start [dev|lab] [缺陷参数] [硬件配置，如 config/hw-dev.json]；SystemCli stop；SystemCli status
 * 启动顺序：各区域分站 → 链路故障服务 → 中心站主机 A（工作）→ 主机 B（备用）；进程号写入 runtime/*.pid。
 */
public final class SystemCli {
    private static final Path RUNTIME = Path.of("runtime");

    private SystemCli() {
    }

    public static void main(String[] args) throws Exception {
        String action = args.length > 0 ? args[0] : "start";
        switch (action) {
            case "stop" -> {
                int n = stopAll();
                System.out.println("已停止 " + n + " 个进程");
            }
            case "status" -> status();
            default -> {
                String mode = args.length > 1 ? args[1] : "dev";
                String defects = args.length > 2 ? args[2] : "none";
                String hardware = args.length > 3 ? args[3] : System.getenv("HARDWARE");
                start(mode, defects, hardware);
            }
        }
    }

    /** 启动仿真监控系统（先结束 runtime/*.pid 中记录的旧进程）。 */
    public static void start(String mode, String defects, String hardware) throws Exception {
        Path users = DemoAccounts.initialize();
        stopAll();
        Path cfg = Path.of("config", "mine-" + mode + ".json");
        MineConfig mine = Json.read(cfg, MineConfig.class);
        Files.createDirectories(RUNTIME.resolve("logs"));
        boolean hw = hardware != null && !hardware.isBlank();
        if (hw) {
            launch("iosim", "cn.edu.cumt.kjeval.datasource.hw.IoStationCli", hardware);
            Thread.sleep(2000);
        }
        for (RegionConfig r : mine.regions()) {
            List<String> a = new ArrayList<>(List.of("--config", cfg.toString(), "--region", String.valueOf(r.id()), "--defects",
                    defects, "--test-hooks", "true"));
            if (hw) {
                a.addAll(List.of("--hardware", hardware));
            }
            launch("station-" + r.id(), "cn.edu.cumt.kjeval.kj.station.Substation", a.toArray(String[]::new));
        }
        launch("link", "cn.edu.cumt.kjeval.eval.link.LinkFaultService", "--config", cfg.toString());
        Thread.sleep(2000);
        for (String role : List.of("A", "B")) {
            List<String> a = new ArrayList<>(List.of("--config", cfg.toString(), "--role", role, "--defects", defects,
                    "--test-hooks", "true", "--users", users.toString(),
                    "--seal-pub", "runtime/keys/seal-pub.pem", "--seal-keygen", "true"));
            if (hw) {
                a.addAll(List.of("--hardware", hardware));
            }
            launch("center-" + role, "cn.edu.cumt.kjeval.kj.center.CenterStation", a.toArray(String[]::new));
            Thread.sleep(2000);
        }
        Thread.sleep(2000);
        System.out.println("仿真监控系统已启动（" + mode + "，缺陷：" + defects + "），日志在 runtime/logs/");
    }

    private static void launch(String name, String main, String... args) throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        cmd.add("-Dfile.encoding=UTF-8");
        cmd.addAll(jvmOptions(name));
        cmd.add("-cp");
        cmd.add(System.getProperty("java.class.path"));
        cmd.add(main);
        cmd.addAll(List.of(args));
        File log = RUNTIME.resolve("logs").resolve(name + ".out").toFile();
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(log).start();
        Files.writeString(RUNTIME.resolve(name + ".pid"), String.valueOf(p.pid()));
        System.out.println("启动 " + name + "（进程 " + p.pid() + "）");
    }

    /**
     * 各进程的堆上限与垃圾回收器：不设上限时 JVM 按物理内存的 1/4 放大堆，7 个进程合计可达 2 GB；
     * 串行回收器线程少，适合这种多个小进程同机运行的演示环境。可用环境变量 KJ_JVM_OPTS 整体覆盖。
     */
    static List<String> jvmOptions(String name) {
        String override = System.getenv("KJ_JVM_OPTS");
        if (override != null && !override.isBlank()) {
            return List.of(override.trim().split("\\s+"));
        }
        String heap = name.startsWith("center") ? "-Xmx320m" : name.startsWith("station") ? "-Xmx96m" : name.equals("link") ? "-Xmx128m" : "-Xmx64m";
        return List.of(heap, "-XX:+UseSerialGC");
    }

    /** 结束 runtime/*.pid 中记录的全部进程，返回结束的个数。 */
    public static int stopAll() throws IOException {
        if (!Files.isDirectory(RUNTIME)) {
            return 0;
        }
        int n = 0;
        try (Stream<Path> s = Files.list(RUNTIME)) {
            for (Path f : s.filter(x -> x.toString().endsWith(".pid")).toList()) {
                try {
                    long pid = Long.parseLong(Files.readString(f).trim());
                    if (ProcessHandle.of(pid).map(ProcessHandle::destroy).orElse(false)) {
                        n++;
                    }
                } catch (NumberFormatException ignored) {
                    // 无效的进程号文件
                }
                Files.deleteIfExists(f);
            }
        }
        if (n > 0) {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return n;
    }

    private static void status() throws IOException {
        if (!Files.isDirectory(RUNTIME)) {
            System.out.println("未启动");
            return;
        }
        try (Stream<Path> s = Files.list(RUNTIME)) {
            for (Path f : s.filter(x -> x.toString().endsWith(".pid")).sorted().toList()) {
                long pid = Long.parseLong(Files.readString(f).trim());
                boolean alive = ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
                System.out.println(f.getFileName().toString().replace(".pid", "") + "  进程 " + pid + "  " + (alive ? "运行中" : "已退出"));
            }
        }
    }
}
