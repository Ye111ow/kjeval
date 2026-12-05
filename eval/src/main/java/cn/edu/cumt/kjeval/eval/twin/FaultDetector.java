package cn.edu.cumt.kjeval.eval.twin;

import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.RemoteRule;
import cn.edu.cumt.kjeval.kj.protocol.Status;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 按故障目录从中心站数据中判定当前存在的故障，供巷道三维孪生显示反馈。
 * 输入均为中心站接口或链路故障服务的原始应答：SNAPSHOT 的 regions、链路 STATUS 的 links、KB_ALERTS 的 items、两台主机是否可达。
 * 检测器本身不做网络访问，便于单元测试。
 */
public final class FaultDetector {
    /** 一处故障。target 为测点号、断电器号、"ST"（分站）、"LINK"（链路）或主机 "A"/"B"。 */
    public record Hit(FaultCatalog.Fault fault, int region, String target, String targetName, String evidence) {
        public int rank() {
            return switch (fault.level()) {
                case "critical" -> 0;
                case "warning" -> 1;
                default -> 2;
            };
        }
    }

    /** 一次判定的输入。 */
    public record Input(JsonNode regions, JsonNode links, JsonNode kbAlerts, boolean hostAUp, boolean hostBUp) {
    }

    private static final Pattern SELF = Pattern.compile("self=(\\w+)");

    private final FaultCatalog catalog;
    private final MineConfig mine;

    public FaultDetector(FaultCatalog catalog, MineConfig mine) {
        this.catalog = catalog;
        this.mine = mine;
    }

    public List<Hit> detect(Input in) {
        List<Hit> out = new ArrayList<>();
        for (FaultCatalog.Fault f : catalog.all()) {
            switch (f.type()) {
                case "POINT_ALARM" -> pointAlarm(f, in, out);
                case "WIND_RANGE" -> wind(f, in, out);
                case "POINT_STATUS" -> pointStatus(f, in, out);
                case "RELAY_CUT_BY_METHANE" -> relayCut(f, in, out);
                case "FAN_STOPPED" -> fanStopped(f, in, out);
                case "FAN_LOCKED" -> relays(in, (r, k) -> {
                    if (k.path("fanLocked").asBoolean()) {
                        out.add(new Hit(f, r.path("region").asInt(), k.path("id").asText(), k.path("name").asText(), "局部通风机已闭锁"));
                    }
                });
                case "FEED_MISMATCH" -> relays(in, (r, k) -> {
                    if (r.path("online").asBoolean() && k.path("power").asBoolean() != k.path("feed").asBoolean()) {
                        out.add(new Hit(f, r.path("region").asInt(), k.path("id").asText(), k.path("name").asText(),
                                "断电器" + (k.path("power").asBoolean() ? "供电" : "断电") + "，馈电" + (k.path("feed").asBoolean() ? "有电" : "无电")));
                    }
                });
                case "STATION_OFFLINE" -> {
                    for (JsonNode r : iter(in.regions())) {
                        if (!r.path("online").asBoolean()) {
                            out.add(new Hit(f, r.path("region").asInt(), "ST", "分站" + r.path("station").asText(), "中心站连续 3 次轮询无应答"));
                        }
                    }
                }
                case "LINK" -> link(f, in, out);
                case "HOST_DOWN" -> {
                    if (!in.hostAUp()) {
                        out.add(new Hit(f, 0, "A", "中心站主机 A", "查询接口无应答"));
                    }
                    if (!in.hostBUp()) {
                        out.add(new Hit(f, 0, "B", "中心站主机 B", "查询接口无应答"));
                    }
                }
                case "KB_RULE" -> kb(f, in, out);
                default -> throw new IllegalStateException("未实现的判定方式 " + f.type() + "（" + f.id() + "）");
            }
        }
        out.sort(Comparator.comparingInt(Hit::rank).thenComparing(h -> h.fault().id()));
        return out;
    }

    // ------------------------------------------------------------------ 测点

    private static boolean usable(JsonNode p) {
        int st = p.path("status").asInt();
        return (st & (Status.SENSOR_FAULT | Status.OVER_RANGE)) == 0 && p.path("value").isNumber()
                && !Double.isNaN(p.path("value").asDouble());
    }

    private static void pointAlarm(FaultCatalog.Fault f, Input in, List<Hit> out) {
        String kind = f.param("kind");
        double limit = f.num("limit", Double.NaN);
        for (JsonNode r : iter(in.regions())) {
            for (JsonNode p : r.path("points")) {
                if (!kind.equals(p.path("kind").asText()) || !usable(p)) {
                    continue;
                }
                double v = p.path("value").asDouble();
                double th = p.path("alarm").isNumber() ? p.path("alarm").asDouble() : limit;
                boolean alarm = (p.path("status").asInt() & Status.ALARM) != 0 || !Double.isNaN(th) && v >= th;
                if (alarm) {
                    out.add(new Hit(f, r.path("region").asInt(), p.path("id").asText(), p.path("name").asText(),
                            String.format("%s %.2f %s，报警门限 %s", p.path("location").asText(), v, p.path("unit").asText(),
                                    Double.isNaN(th) ? "—" : String.valueOf(th))));
                }
            }
        }
    }

    private static void wind(FaultCatalog.Fault f, Input in, List<Hit> out) {
        double min = f.num("min", 0.25);
        double max = f.num("max", 6);
        for (JsonNode r : iter(in.regions())) {
            for (JsonNode p : r.path("points")) {
                if (!"风速".equals(p.path("kind").asText()) || !usable(p)) {
                    continue;
                }
                double v = p.path("value").asDouble();
                if (v < min || v > max) {
                    out.add(new Hit(f, r.path("region").asInt(), p.path("id").asText(), p.path("name").asText(),
                            String.format("%s 风速 %.2f m/s，允许 %.2f～%.0f m/s", p.path("location").asText(), v, min, max)));
                }
            }
        }
    }

    private static void pointStatus(FaultCatalog.Fault f, Input in, List<Hit> out) {
        int bit = bit(f.param("bit"));
        int except = f.param("exceptBit") == null ? 0 : bit(f.param("exceptBit"));
        for (JsonNode r : iter(in.regions())) {
            for (JsonNode p : r.path("points")) {
                int st = p.path("status").asInt();
                if ((st & bit) != 0 && (st & except) == 0) {
                    out.add(new Hit(f, r.path("region").asInt(), p.path("id").asText(), p.path("name").asText(),
                            p.path("location").asText() + "，状态：" + p.path("statusText").asText()));
                }
            }
        }
    }

    private static int bit(String name) {
        return switch (name) {
            case "SENSOR_FAULT" -> Status.SENSOR_FAULT;
            case "OVER_RANGE" -> Status.OVER_RANGE;
            case "CALIBRATE" -> Status.CALIBRATE;
            case "ALARM" -> Status.ALARM;
            default -> throw new IllegalArgumentException("未知状态位 " + name);
        };
    }

    /** 断电器断电，且本区域甲烷测点或异地断电规则的源测点达到断电浓度。 */
    private void relayCut(FaultCatalog.Fault f, Input in, List<Hit> out) {
        relays(in, (r, k) -> {
            if (k.path("power").asBoolean()) {
                return;
            }
            int region = r.path("region").asInt();
            List<String> why = new ArrayList<>();
            for (JsonNode p : r.path("points")) {
                if ("甲烷".equals(p.path("kind").asText()) && usable(p) && p.path("cut").isNumber()
                        && p.path("value").asDouble() >= p.path("cut").asDouble()) {
                    why.add(String.format("%s %.2f%%≥%.1f%%", p.path("id").asText(), p.path("value").asDouble(), p.path("cut").asDouble()));
                }
            }
            for (RemoteRule rule : mine.remoteRules()) {
                if (rule.relayRegion() == region && rule.relayId().equals(k.path("id").asText())) {
                    JsonNode p = point(in, rule.sensorRegion(), rule.sensorPoint());
                    if (p != null && usable(p) && p.path("cut").isNumber() && p.path("value").asDouble() >= p.path("cut").asDouble()) {
                        why.add(String.format("异地断电：区域%d %s %.2f%%", rule.sensorRegion(), rule.sensorPoint(), p.path("value").asDouble()));
                    }
                }
            }
            if (!why.isEmpty()) {
                out.add(new Hit(f, region, k.path("id").asText(), k.path("name").asText(), String.join("；", why)));
            }
        });
    }

    private static void fanStopped(FaultCatalog.Fault f, Input in, List<Hit> out) {
        for (JsonNode r : iter(in.regions())) {
            for (JsonNode p : r.path("points")) {
                if ("局部通风机开停".equals(p.path("kind").asText()) && usable(p) && p.path("value").asDouble() < 0.5) {
                    out.add(new Hit(f, r.path("region").asInt(), p.path("id").asText(), p.path("name").asText(), "开停传感器显示停止"));
                }
            }
        }
    }

    private static void link(FaultCatalog.Fault f, Input in, List<Hit> out) {
        String field = f.param("field");
        for (JsonNode l : iter(in.links())) {
            JsonNode v = l.path(field);
            boolean on = v.isBoolean() ? v.asBoolean() : v.asDouble() > 0;
            if (on) {
                String ev = switch (field) {
                    case "latencyMs" -> "时延 " + v.asLong() + " ms ±" + l.path("jitterMs").asLong() + " ms";
                    case "bandwidthBps" -> "限速 " + v.asLong() + " bit/s";
                    case "pendingFaults" -> "待注入报文故障 " + v.asLong() + " 条";
                    default -> "链路故障服务状态：" + field;
                };
                out.add(new Hit(f, l.path("region").asInt(), "LINK", "区域" + l.path("region").asInt() + " 分站链路", ev));
            }
        }
    }

    private static void kb(FaultCatalog.Fault f, Input in, List<Hit> out) {
        String prefix = f.param("prefix");
        boolean generic = "KB-".equals(prefix);
        for (JsonNode a : iter(in.kbAlerts())) {
            String rule = a.path("rule").asText();
            if (a.path("end").asLong() != 0 || !rule.startsWith(prefix)) {
                continue;
            }
            // 通用项不重复显示已有专门故障类型的规则：突出（F19）和甲烷分级（与 F01/F02 相同）
            if (generic && (rule.startsWith("KB-OUT") || rule.equals("KB-CH4-001"))) {
                continue;
            }
            Matcher m = SELF.matcher(a.path("binding").asText());
            out.add(new Hit(f, a.path("region").asInt(), m.find() ? m.group(1) : "ST", rule + " " + a.path("name").asText(),
                    a.path("level").asText() + "：" + a.path("evidence").asText()));
        }
    }

    // ------------------------------------------------------------------ 工具

    private interface RelayVisitor {
        void visit(JsonNode region, JsonNode relay);
    }

    private static void relays(Input in, RelayVisitor v) {
        for (JsonNode r : iter(in.regions())) {
            for (JsonNode k : r.path("relays")) {
                v.visit(r, k);
            }
        }
    }

    private static JsonNode point(Input in, int region, String id) {
        for (JsonNode r : iter(in.regions())) {
            if (r.path("region").asInt() == region) {
                for (JsonNode p : r.path("points")) {
                    if (p.path("id").asText().equals(id)) {
                        return p;
                    }
                }
            }
        }
        return null;
    }

    private static Iterable<JsonNode> iter(JsonNode n) {
        return n == null ? List.of() : n;
    }
}
