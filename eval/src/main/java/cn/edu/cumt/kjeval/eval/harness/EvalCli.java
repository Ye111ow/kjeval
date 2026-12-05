package cn.edu.cumt.kjeval.eval.harness;

import cn.edu.cumt.kjeval.common.Args;
import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.kj.model.MineConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/**
 * 测评命令行。用法：EvalCli --config config/mine-dev.json [--items E1,E2,...] [--out runtime/report.json] [--strict true]
 */
public final class EvalCli {
    public static void main(String[] args) throws Exception {
        Args a = Args.parse(args);
        MineConfig mine = Json.read(Path.of(a.get("config", "config/mine-dev.json")), MineConfig.class);
        List<String> items = a.has("items") ? Arrays.asList(a.get("items").split(",")) : List.of();
        EvalReport r = new Harness(mine, System.out::println).run(items);
        System.out.println();
        System.out.println(r.title() + "  被测：" + r.target() + "  " + r.profile());
        for (ItemResult i : r.items()) {
            System.out.printf("  %-4s %-4s %-6s %s —— %s%n", i.id(), i.passed() ? "通过" : "不通过", i.category(), i.name(),
                    i.measured());
        }
        System.out.println("  通过 " + r.passed() + " / " + r.total() + "，用时 " + r.durationMs() / 1000 + "s");
        if (a.has("out")) {
            Path out = Path.of(a.get("out"));
            Files.createDirectories(out.toAbsolutePath().getParent());
            Files.writeString(out, Json.pretty(r));
            System.out.println("  报告已写入 " + out);
        }
        if (a.flag("strict", false) && r.passed() < r.total()) {
            System.exit(1);   // 持续集成中有测评项不通过即判失败
        }
    }
}
