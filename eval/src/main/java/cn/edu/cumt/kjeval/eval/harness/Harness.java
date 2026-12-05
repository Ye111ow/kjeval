package cn.edu.cumt.kjeval.eval.harness;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** 测评调度：按顺序执行所选测评项，汇总为检测报告。双机切换（E13）会终止主机A，固定放在最后。 */
public final class Harness {
    private final MineConfig mine;
    private final Consumer<String> progress;

    public Harness(MineConfig mine, Consumer<String> progress) {
        this.mine = mine;
        this.progress = progress;
    }

    public EvalReport run(List<String> selected) {
        long t0 = System.currentTimeMillis();
        String started = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        List<TestItems.Item> items = new ArrayList<>();
        for (TestItems.Item i : TestItems.all(mine)) {
            if (selected == null || selected.isEmpty() || selected.contains(i.id())) {
                items.add(i);
            }
        }
        items.sort((a, b) -> Boolean.compare(a.id().equals("E13"), b.id().equals("E13")));
        List<ItemResult> results = new ArrayList<>();
        String profile = "未知";
        List<String> provenance = new ArrayList<>();
        List<String> endpoints;
        try (TestContext c = new TestContext(mine, progress)) {
            endpoints = c.endpoints();
            ApiClient center = c.activeCenter();
            if (center != null) {
                Packet st = center.tryCall(Packet.of("STATUS"));
                JsonNode d = st == null ? null : Json.tree(st.str("defects", "{}"));
                profile = d == null ? "未知" : describeDefects(d);
            }
            try {
                for (JsonNode p : c.probe(18).state().node("state").get("provenance")) {
                    provenance.add(p.asText());
                }
            } catch (Exception e) {
                provenance.add("无法读取分站数据来源：" + e.getMessage());
            }
            for (TestItems.Item i : items) {
                progress.accept("[" + i.id() + "] " + i.name() + " 开始");
                c.beginItem();
                long s = System.currentTimeMillis();
                ItemResult r;
                try {
                    TestItems.Outcome o = i.runner().run(c);
                    r = new ItemResult(i.id(), i.name(), i.category(), i.basis(), i.criterion(), o.measured(), o.value(),
                            o.passed(), List.copyOf(c.steps()), s, System.currentTimeMillis() - s);
                } catch (Exception e) {
                    c.step("测评中止：" + e.getMessage());
                    r = new ItemResult(i.id(), i.name(), i.category(), i.basis(), i.criterion(), "测评中止：" + e.getMessage(),
                            Double.NaN, false, List.copyOf(c.steps()), s, System.currentTimeMillis() - s);
                }
                progress.accept("[" + i.id() + "] " + (r.passed() ? "通过" : "不通过") + "：" + r.measured());
                results.add(r);
            }
        }
        Map<String, int[]> cat = new LinkedHashMap<>();
        for (ItemResult r : results) {
            int[] v = cat.computeIfAbsent(r.category(), k -> new int[2]);
            v[0] += r.passed() ? 1 : 0;
            v[1]++;
        }
        Map<String, Double> byCat = new LinkedHashMap<>();
        cat.forEach((k, v) -> byCat.put(k, Math.round(1000.0 * v[0] / v[1]) / 10.0));
        int passed = (int) results.stream().filter(ItemResult::passed).count();
        return new EvalReport("矿井安全监控系统通信可靠性检测报告", mine.systemModel() + "（" + mine.mineName() + "，"
                + mine.regions().size() + " 个分站，巡检周期 " + mine.pollMs() + "ms）", profile, mine.mode(), endpoints,
                provenance, started, System.currentTimeMillis() - t0, results, byCat, passed, results.size());
    }

    static String describeDefects(JsonNode d) {
        Map<String, String> names = Map.of("noLocalControl", "分站不做就地控制", "noResume", "不支持断线续传",
                "naiveFraming", "中心站分帧错误", "noReadTimeout", "轮询无读超时", "slowFailover", "主备切换过慢",
                "noTimeSync", "分站不执行对时", "dropOnBadFrame", "坏帧即断链", "noHistSync", "历史库不做主备同步");
        List<String> on = new ArrayList<>();
        names.forEach((k, v) -> {
            if (d.path(k).asBoolean()) {
                on.add(v);
            }
        });
        return on.isEmpty() ? "合规配置" : "缺陷配置：" + String.join("、", on);
    }
}
