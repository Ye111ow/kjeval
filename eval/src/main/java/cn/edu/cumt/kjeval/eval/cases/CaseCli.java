package cn.edu.cumt.kjeval.eval.cases;

import cn.edu.cumt.kjeval.common.Args;
import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.eval.cases.CaseRunner.Case;
import cn.edu.cumt.kjeval.eval.cases.CaseRunner.Outcome;
import cn.edu.cumt.kjeval.eval.cases.CaseRunner.Row;
import cn.edu.cumt.kjeval.kj.model.MineConfig;

import java.awt.Desktop;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Scanner;

/**
 * 验收案例命令行版（桌面端“验收案例”页功能相同）。案例定义与执行见 {@link CaseRunner}。
 * <p>用法：CaseCli（显示菜单）；CaseCli 3（直接运行案例 3）；CaseCli all（依次运行全部案例）；
 * 可选 --mode lab（用指派地址运行，须先配置地址）、--hardware config/hw-dev.json（接入硬件配置）、--browser false（不自动打开浏览器）。
 * 结束后停止被测系统。
 */
public final class CaseCli {
    private static final String LINE = "=".repeat(72);
    private static final String THIN = "-".repeat(72);

    private final String mode;
    private final boolean browser;
    private final String hardware;
    private final MineConfig mine;

    CaseCli(String mode, boolean browser, String hardware) throws Exception {
        this.mode = mode;
        this.browser = browser;
        this.hardware = hardware;
        this.mine = Json.read(Path.of("config", "mine-" + mode + ".json"), MineConfig.class);
    }

    public static void main(String[] args) throws Exception {
        String pick = args.length > 0 && !args[0].startsWith("--") ? args[0].toLowerCase(Locale.ROOT) : null;
        Args a = Args.parse(pick == null ? args : Arrays.copyOfRange(args, 1, args.length));
        CaseCli cli = new CaseCli(a.get("mode", "dev"), a.flag("browser", true), a.get("hardware", System.getenv("HARDWARE")));
        if (pick != null) {
            cli.runPick(pick);
            return;
        }
        Scanner in = new Scanner(System.in);
        while (true) {
            cli.menu();
            System.out.print("请输入案例编号后回车（A 全部运行，0 退出）：");
            if (!in.hasNextLine()) {
                return;
            }
            String s = in.nextLine().trim().toLowerCase(Locale.ROOT);
            if (s.equals("0") || s.equals("q")) {
                return;
            }
            cli.runPick(s);
            System.out.println();
            System.out.print("按回车返回菜单……");
            if (!in.hasNextLine()) {
                return;
            }
            in.nextLine();
        }
    }

    void menu() {
        System.out.println();
        System.out.println(LINE);
        System.out.println("  KJEval 验收案例（" + mode + " 模式）。桌面端“验收案例”页功能相同。");
        System.out.println("  每个案例会自动启动被测系统、执行测评、与预期比对，结果保存为网页并自动打开。");
        System.out.println(THIN);
        for (Case c : CaseRunner.CASES) {
            System.out.printf("  %s  %s（约 %d 分钟）%n", c.no(), c.title(), c.minutes());
        }
        System.out.println("  A  依次运行全部案例（约 " + CaseRunner.totalMinutes() + " 分钟）");
        System.out.println("  0  退出");
        System.out.println(LINE);
    }

    void runPick(String pick) throws Exception {
        List<Case> run = pick.equals("a") || pick.equals("all") ? CaseRunner.CASES
                : CaseRunner.CASES.stream().filter(c -> c.no().equals(pick)).toList();
        if (run.isEmpty()) {
            System.out.println("没有这个案例：" + pick);
            return;
        }
        CaseRunner runner = new CaseRunner(mode, mine, hardware, s -> System.out.println("    " + s));
        List<Outcome> done = new ArrayList<>();
        try {
            for (Case c : run) {
                header(c);
                Outcome o = runner.run(c);
                print(o);
                done.add(o);
            }
        } finally {
            runner.stop();
        }
        Path index = runner.writeIndex(done);
        System.out.println();
        System.out.println(LINE);
        for (Outcome o : done) {
            System.out.println("  案例 " + o.c().no() + "  " + (o.asExpected() ? "[与预期一致]  " : "[与预期不符]  ") + o.c().title());
        }
        System.out.println("  验收记录：" + index.toAbsolutePath());
        System.out.println(LINE);
        open(done.size() == 1 ? runner.dir().resolve(done.get(0).html()) : index);
    }

    private static void header(Case c) {
        System.out.println();
        System.out.println(LINE);
        System.out.println("  案例 " + c.no() + "  " + c.title());
        System.out.println(THIN);
        wrap("  要验证什么：", c.purpose());
        System.out.println("  缺陷系统：故意打开缺陷“" + c.defectName() + "”");
        System.out.println("  预期结果：" + c.expect());
        System.out.println("  大约用时：" + c.minutes() + " 分钟");
        System.out.println(THIN);
    }

    private static void print(Outcome o) {
        System.out.println();
        System.out.println("  比对结果：");
        for (Row r : o.rows()) {
            System.out.println("  " + r.label());
            wrap("     判定准则：", r.criterion());
            wrap("     依据：", r.basis());
            System.out.println("     正常系统：" + (r.normalPass() ? "通过    " : "不通过  ") + "实测 " + r.normal());
            System.out.println("     缺陷系统：" + (r.defectPass() ? "通过    " : "不通过  ") + "实测 " + r.defect());
            System.out.println("     结论：" + (r.ok() ? "与预期一致（正常系统通过，缺陷被查出）" : "与预期不符"));
        }
        System.out.println(THIN);
        System.out.println("  结论：" + (o.asExpected() ? "[与预期一致] " : "[与预期不符] ") + o.summary() + "。");
    }

    /** 按命令行宽度折行输出（每行约 72 格，汉字占两格），续行与首行文字对齐，不拆开英文单词和数字。 */
    private static void wrap(String head, String text) {
        int indent = width(head);
        int max = Math.max(20, 72 - indent);
        String pad = " ".repeat(indent);
        int start = 0;
        boolean first = true;
        while (start < text.length()) {
            int w = 0;
            int end = start;
            while (end < text.length() && w + width(text.charAt(end)) <= max) {
                w += width(text.charAt(end));
                end++;
            }
            if (end < text.length()) {
                int back = end;
                while (back > start && ascii(text.charAt(back - 1)) && ascii(text.charAt(back))) {
                    back--;
                }
                if (back > start) {
                    end = back;
                }
            }
            System.out.println((first ? head : pad) + text.substring(start, end));
            first = false;
            start = end;
        }
    }

    private static int width(char ch) {
        return ch < 0x2E80 ? 1 : 2;      // 汉字和全角标点在命令行中占两格
    }

    private static int width(String s) {
        int w = 0;
        for (char ch : s.toCharArray()) {
            w += width(ch);
        }
        return w;
    }

    private static boolean ascii(char ch) {
        return ch > ' ' && ch < 0x7F;
    }

    private void open(Path file) {
        if (!browser) {
            return;
        }
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(file.toAbsolutePath().toUri());
                return;
            }
            String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
            List<String> cmd = os.contains("win") ? List.of("cmd", "/c", "start", "", file.toAbsolutePath().toString())
                    : os.contains("mac") ? List.of("open", file.toAbsolutePath().toString())
                    : List.of("xdg-open", file.toAbsolutePath().toString());
            new ProcessBuilder(cmd).start();
        } catch (Exception e) {
            System.out.println("  无法自动打开浏览器，请手动打开：" + file.toAbsolutePath());
        }
    }
}
