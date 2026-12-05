package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.kj.protocol.Status;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 测评过程回放：把检测报告中某个测评项的测试记录（“时刻＋操作或观测”）逐步还原为被测系统状态，
 * 供巷道三维孪生显示。每一步在上一步状态上修改：链路断开/恢复、测点注入值、传感器断线、断电器断电/复电、馈电卡滞、局扇启停与闭锁。
 * 解析只依据测试记录的文字，测试记录由测评引擎在执行时写入，回放不重新执行测评。
 */
final class TestReplay {
    /** 回放的一步：时刻、原文、该步之后的分站数据与链路状态。 */
    record Step(LocalTime t, String text, ArrayNode regions, ArrayNode links) {
    }

    private static final Pattern LINE = Pattern.compile("^(\\d{2}:\\d{2}:\\d{2}\\.\\d{3})\\s+(.*)$");
    private static final Pattern SET = Pattern.compile("(T\\d+)\\s*=\\s*([\\d.]+)%");
    private static final Pattern DROP = Pattern.compile("(?:(T\\d+)\\s*)?(?:降到|回落到)\\s*([\\d.]+)%");
    private static final Pattern LINK_DOWN = Pattern.compile("区域(\\d+)链路断开");
    private static final Pattern CUT = Pattern.compile("(K\\d+)\\s*(?:断电)");
    private static final Pattern RESTORE = Pattern.compile("(K\\d+)\\s*(?:自动)?复电");
    private static final Pattern SENSOR_FAULT = Pattern.compile("传感器\\s*(T\\d+)\\s*断线");

    private TestReplay() {
    }

    /**
     * @param base   实时数据的 regions（作为初始状态，断电器、链路、局扇先复位为正常）
     * @param steps  测评项的测试记录
     * @param region 测评项所在区域（未写明测点时默认用该区域的第一个甲烷测点）
     */
    static List<Step> build(JsonNode base, JsonNode steps, String defaultPoint) {
        ArrayNode regions = base == null ? Json.MAPPER.createArrayNode() : (ArrayNode) base.deepCopy();
        for (JsonNode r : regions) {
            ((ObjectNode) r).put("online", true);
            for (JsonNode k : r.path("relays")) {
                ((ObjectNode) k).put("power", true).put("feed", true).put("fanLocked", false);
            }
            for (JsonNode p : r.path("points")) {
                ObjectNode o = (ObjectNode) p;
                if ("甲烷".equals(p.path("kind").asText())) {
                    o.put("value", 0.3);
                }
                if ("局部通风机开停".equals(p.path("kind").asText())) {
                    o.put("value", 1.0);
                }
                o.put("status", 0).put("statusText", "正常");
            }
        }
        ArrayNode links = Json.MAPPER.createArrayNode();
        for (JsonNode r : regions) {
            links.addObject().put("region", r.path("region").asInt()).put("down", false).put("frozen", false).put("latencyMs", 0)
                    .put("bandwidthBps", 0).put("pendingFaults", 0);
        }
        boolean feedStuck = false;
        String last = defaultPoint;
        List<Step> out = new ArrayList<>();
        for (JsonNode s : steps) {
            String line = s.isTextual() ? s.asText() : s.path("text").asText();
            Matcher m = LINE.matcher(line);
            if (!m.matches()) {
                continue;
            }
            LocalTime t = LocalTime.parse(m.group(1));
            String text = m.group(2);
            Matcher x = LINK_DOWN.matcher(text);
            if (x.find()) {
                link(links, Integer.parseInt(x.group(1))).put("down", true);
                region(regions, Integer.parseInt(x.group(1))).put("online", false);
            }
            if (text.contains("恢复链路")) {
                for (JsonNode l : links) {
                    ((ObjectNode) l).put("down", false);
                }
                regions.forEach(r -> ((ObjectNode) r).put("online", true));
            }
            if (text.contains("全部甲烷测点注入")) {
                Matcher v = Pattern.compile("注入\\s*([\\d.]+)%").matcher(text);
                if (v.find()) {
                    for (JsonNode r : regions) {
                        for (JsonNode p : r.path("points")) {
                            if ("甲烷".equals(p.path("kind").asText())) {
                                setPoint((ObjectNode) p, Double.parseDouble(v.group(1)));
                            }
                        }
                    }
                }
            }
            x = SET.matcher(text);
            while (x.find()) {
                last = x.group(1);
                setPoint(point(regions, last), Double.parseDouble(x.group(2)));
            }
            x = DROP.matcher(text);
            if (x.find()) {
                if (x.group(1) != null) {
                    last = x.group(1);
                }
                setPoint(point(regions, last), Double.parseDouble(x.group(2)));
            }
            if (text.contains("恢复安全浓度")) {
                setPoint(point(regions, last), 0.3);
            }
            x = SENSOR_FAULT.matcher(text);
            if (x.find()) {
                last = x.group(1);
                ObjectNode p = point(regions, last);
                if (p != null) {
                    p.put("status", Status.SENSOR_FAULT).put("statusText", "传感器故障");
                }
            }
            if (text.contains("传感器恢复")) {
                ObjectNode p = point(regions, last);
                if (p != null) {
                    setPoint(p, 0.3);
                }
            }
            if (text.contains("馈电传感器卡滞")) {
                feedStuck = true;
            }
            if (text.contains("停止局部通风机")) {
                ObjectNode p = point(regions, "JF1");
                if (p != null) {
                    p.put("value", 0.0);
                }
            }
            if (text.contains("被拒绝") || text.contains("已被闭锁")) {
                ObjectNode k = relay(regions, "K3");
                if (k != null) {
                    k.put("fanLocked", true);
                }
            }
            if (text.contains("启动成功")) {
                ObjectNode p = point(regions, "JF1");
                if (p != null) {
                    p.put("value", 1.0);
                }
                ObjectNode k = relay(regions, "K3");
                if (k != null) {
                    k.put("fanLocked", false);
                }
            }
            x = CUT.matcher(text);
            while (x.find()) {
                if (text.contains("仍保持")) {
                    continue;
                }
                ObjectNode k = relay(regions, x.group(1));
                if (k != null) {
                    k.put("power", false).put("feed", feedStuck);
                }
            }
            x = RESTORE.matcher(text);
            while (x.find()) {
                ObjectNode k = relay(regions, x.group(1));
                if (k != null) {
                    k.put("power", true).put("feed", true);
                }
            }
            out.add(new Step(t, text, regions.deepCopy(), links.deepCopy()));
        }
        return out;
    }

    private static void setPoint(ObjectNode p, double v) {
        if (p == null) {
            return;
        }
        p.put("value", v);
        boolean alarm = p.path("alarm").isNumber() && v >= p.path("alarm").asDouble();
        p.put("status", alarm ? Status.ALARM : 0).put("statusText", alarm ? "报警" : "正常");
    }

    private static ObjectNode region(ArrayNode regions, int id) {
        for (JsonNode r : regions) {
            if (r.path("region").asInt() == id) {
                return (ObjectNode) r;
            }
        }
        return Json.MAPPER.createObjectNode();
    }

    private static ObjectNode link(ArrayNode links, int id) {
        for (JsonNode l : links) {
            if (l.path("region").asInt() == id) {
                return (ObjectNode) l;
            }
        }
        return links.addObject().put("region", id);
    }

    private static ObjectNode point(ArrayNode regions, String id) {
        for (JsonNode r : regions) {
            for (JsonNode p : r.path("points")) {
                if (p.path("id").asText().equals(id)) {
                    return (ObjectNode) p;
                }
            }
        }
        return null;
    }

    private static ObjectNode relay(ArrayNode regions, String id) {
        for (JsonNode r : regions) {
            for (JsonNode k : r.path("relays")) {
                if (k.path("id").asText().equals(id)) {
                    return (ObjectNode) k;
                }
            }
        }
        return null;
    }
}
