package cn.edu.cumt.kjeval.eval.twin;

import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.RelayConfig;
import cn.edu.cumt.kjeval.kj.model.RemoteRule;
import cn.edu.cumt.kjeval.kj.model.WindLock;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 影子分站（规则孪生）：根据中心站收到的实时数据，按《煤矿安全规程》(2025)表19 门限、故障闭锁、风电闭锁与异地断电规则，
 * 独立推算每个断电器“应有”的状态，与实际断电器及馈电状态比对。不一致持续超过容差即给出孪生告警
 * （控制失效：应断未断；误动作：应供电却断电；馈电不符：断电器与馈电状态不一致）。
 * 容差取 2 个巡检周期 + 2s，用于覆盖分站动作与中心站轮询之间的时差。
 */
public final class ShadowLogic {
    /** 一个断电器的核验结论。 */
    public record Finding(int region, String relay, String relayName, boolean expectedPower, boolean actualPower,
                          boolean feed, List<String> reasons, long mismatchSince, String alert) {
        public boolean consistent() {
            return alert == null;
        }
    }

    private final MineConfig mine;
    private final long toleranceMs;
    private final Set<String> latched = new HashSet<>();
    private final Map<String, Long> mismatchSince = new HashMap<>();

    public ShadowLogic(MineConfig mine) {
        this.mine = mine;
        this.toleranceMs = 2 * mine.pollMs() + 2000;
    }

    public long toleranceMs() {
        return toleranceMs;
    }

    /** 用一次 SNAPSHOT 的 regions 数组更新影子状态并返回各断电器的核验结论。 */
    public List<Finding> update(JsonNode regions, long now) {
        Map<Integer, JsonNode> byId = new HashMap<>();
        regions.forEach(r -> byId.put(r.get("region").asInt(), r));
        Map<String, Set<String>> want = new HashMap<>();
        for (RegionConfig rc : mine.regions()) {
            JsonNode r = byId.get(rc.id());
            if (r == null || !r.path("online").asBoolean()) {
                continue;
            }
            Map<String, double[]> pv = values(r);
            for (PointConfig p : rc.points()) {
                double[] v = pv.get(p.id());
                if (v == null) {
                    continue;
                }
                boolean fault = (((int) v[1]) & 0x80) != 0;
                String key = rc.id() + ":" + p.id();
                if (p.thresholds() != null && p.thresholds().cuts() && !fault) {
                    if (v[0] >= p.thresholds().cut()) {
                        latched.add(key);
                    } else if (v[0] < p.thresholds().restore()) {
                        latched.remove(key);
                    }
                }
                for (String rid : p.cutRelays()) {
                    if (latched.contains(key)) {
                        want.computeIfAbsent(rc.id() + ":" + rid, k -> new LinkedHashSet<>())
                                .add(p.name() + " 达到断电浓度（表19）");
                    }
                    if (p.faultLock() && fault) {
                        want.computeIfAbsent(rc.id() + ":" + rid, k -> new LinkedHashSet<>()).add(p.name() + " 故障闭锁");
                    }
                }
            }
            WindLock w = rc.windLock();
            if (w != null) {
                double[] fan = pv.get(w.fanPoint());
                if (fan != null && fan[0] < 0.5) {
                    for (String rid : w.cutRelays()) {
                        want.computeIfAbsent(rc.id() + ":" + rid, k -> new LinkedHashSet<>()).add("局部通风机停转（风电闭锁）");
                    }
                }
            }
        }
        for (RemoteRule rule : mine.remoteRules()) {
            if (latched.contains(rule.sensorRegion() + ":" + rule.sensorPoint())) {
                want.computeIfAbsent(rule.relayRegion() + ":" + rule.relayId(), k -> new LinkedHashSet<>())
                        .add("异地断电规则 " + rule.id());
            }
        }
        List<Finding> out = new ArrayList<>();
        for (RegionConfig rc : mine.regions()) {
            JsonNode r = byId.get(rc.id());
            if (r == null || !r.path("online").asBoolean()) {
                continue;
            }
            for (JsonNode k : r.get("relays")) {
                String rid = k.get("id").asText();
                RelayConfig cfg = rc.relays().get(rc.relayIndex(rid));
                if (cfg.fanRelay()) {
                    continue;
                }
                String key = rc.id() + ":" + rid;
                Set<String> reasons = want.getOrDefault(key, Set.of());
                boolean expected = reasons.isEmpty();
                boolean actual = k.path("power").asBoolean();
                boolean feed = k.path("feed").asBoolean();
                String problem = null;
                if (expected != actual) {
                    problem = expected ? "误动作：按规则应供电，实际断电" : "控制失效：按规则应断电，实际仍供电";
                } else if (actual != feed) {
                    problem = "馈电不符：断电器" + (actual ? "供电" : "断电") + "，馈电" + (feed ? "有电" : "无电");
                }
                String alert = null;
                long since = 0;
                if (problem != null) {
                    since = mismatchSince.computeIfAbsent(key, x -> now);
                    if (now - since >= toleranceMs) {
                        alert = problem;
                    }
                } else {
                    mismatchSince.remove(key);
                }
                out.add(new Finding(rc.id(), rid, cfg.name(), expected, actual, feed, List.copyOf(reasons), since, alert));
            }
        }
        return out;
    }

    private static Map<String, double[]> values(JsonNode region) {
        Map<String, double[]> m = new HashMap<>();
        for (JsonNode p : region.get("points")) {
            JsonNode v = p.get("value");
            m.put(p.get("id").asText(), new double[]{v == null || v.isNull() ? Double.NaN : v.asDouble(), p.path("status").asInt()});
        }
        return m;
    }
}
