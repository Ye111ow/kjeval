package cn.edu.cumt.kjeval.eval.lock;

import cn.edu.cumt.kjeval.common.Args;
import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.kj.model.MineConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;

/**
 * 闭锁全覆盖测试命令行。
 * 用法：LockCli --config config/mine-dev.json [--cases L18-T0-CH4,...] [--ledger runtime/ledger/lock-tests.json]
 * [--out 结果.json] [--list true]
 */
public final class LockCli {
    private static final DateTimeFormatter D = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());

    private LockCli() {
    }

    public static void main(String[] args) throws Exception {
        Args a = Args.parse(args);
        MineConfig mine = Json.read(Path.of(a.get("config", "config/mine-dev.json")), MineConfig.class);
        List<LockMatrix.LockCase> all = LockMatrix.generate(mine);
        LockLedger ledger = new LockLedger(Path.of(a.get("ledger", "runtime/ledger/lock-tests.json")));
        if (Boolean.parseBoolean(a.get("list", "false"))) {
            for (LockLedger.Status s : ledger.status(all, System.currentTimeMillis())) {
                System.out.printf("%-16s %-6s 周期%3d天  %-6s %s%n", s.lockCase().id(), s.lockCase().kind().label,
                        s.lockCase().periodDays(), s.state(), s.lockCase().describe());
            }
            return;
        }
        List<String> pick = a.has("cases") ? Arrays.asList(a.get("cases").split(",")) : List.of();
        List<LockMatrix.LockCase> cases = all.stream().filter(k -> pick.isEmpty() || pick.contains(k.id())).toList();
        System.out.println("闭锁全覆盖测试：共 " + cases.size() + " 条用例（由配置中的测点—断电器关联关系生成）");
        List<LockMatrix.CaseResult> results = LockMatrix.runAll(mine, cases, System.out::println, r -> {
            try {
                ledger.append(r, cases.stream().filter(k -> k.id().equals(r.id())).findFirst().orElseThrow(), "KJEval 自动测试");
            } catch (Exception e) {
                System.out.println("台账写入失败：" + e.getMessage());
            }
        });
        System.out.println();
        long ok = results.stream().filter(LockMatrix.CaseResult::passed).count();
        for (LockMatrix.CaseResult r : results) {
            System.out.printf("  %-16s %-4s %-6s 断电 %s  复电 %s  %s%n", r.id(), r.passed() ? "合格" : "不合格", r.kind(),
                    r.cutMs() < 0 ? "未动作" : r.cutMs() + "ms", r.restoreMs() < 0 ? "未复电" : r.restoreMs() + "ms", r.description());
        }
        System.out.println("  合格 " + ok + " / " + results.size() + "，台账：" + ledger.file().toAbsolutePath() + "，时间 "
                + D.format(Instant.now()));
        if (a.has("out")) {
            Path out = Path.of(a.get("out"));
            Files.createDirectories(out.toAbsolutePath().getParent());
            Files.writeString(out, Json.pretty(results));
        }
    }
}
