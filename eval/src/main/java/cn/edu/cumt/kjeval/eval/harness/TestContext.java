package cn.edu.cumt.kjeval.eval.harness;

import cn.edu.cumt.kjeval.common.Net;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.eval.link.LinkFaultService;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.SensorKind;
import cn.edu.cumt.kjeval.kj.model.Topology;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** 测评上下文：持有到被测系统各部分的客户端，并提供建立基线、控制链路、查询中心站等常用操作。 */
public final class TestContext implements AutoCloseable {
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    /** 建立基线时甲烷测点注入的安全浓度（%CH4）。 */
    public static final double SAFE_CH4 = 0.30;

    private final MineConfig mine;
    private final Topology topo;
    private final Map<Integer, StationProbe> probes = new HashMap<>();
    private final ApiClient centerA;
    private final ApiClient centerB;
    private final ApiClient link;
    private final Consumer<String> progress;
    private List<String> steps = new ArrayList<>();

    public TestContext(MineConfig mine, Consumer<String> progress) {
        this.mine = mine;
        this.topo = mine.topology();
        this.progress = progress;
        Net.setLocalNode(topo.consoleHost());
        this.centerA = new ApiClient(topo.centerHost('A'), topo.centerApiPort('A'));
        this.centerB = new ApiClient(topo.centerHost('B'), topo.centerApiPort('B'));
        this.link = new ApiClient(LinkFaultService.apiHost(mine), LinkFaultService.API_PORT);
    }

    public MineConfig mine() {
        return mine;
    }

    public List<String> endpoints() {
        List<String> out = new ArrayList<>();
        out.add("中心站主机A 查询接口 " + centerA.endpoint());
        out.add("中心站主机B 查询接口 " + centerB.endpoint());
        out.add("链路故障服务 " + link.endpoint());
        for (RegionConfig r : mine.regions()) {
            out.add("区域" + r.id() + " 分站 " + topo.stationHost(r.id()) + ":" + topo.stationDataPort(r.id())
                    + "（测试接口 " + topo.stationTestPort(r.id()) + "），链路代理 " + topo.linkHost(r.id()) + ":"
                    + topo.linkPort(r.id()));
        }
        return out;
    }

    public StationProbe probe(int region) throws IOException {
        StationProbe p = probes.get(region);
        if (p == null) {
            p = new StationProbe(region, topo.stationHost(region), topo.stationTestPort(region));
            p.start();
            probes.put(region, p);
        }
        return p;
    }

    // ---------- 步骤记录 ----------

    public void beginItem() {
        steps = new ArrayList<>();
    }

    public List<String> steps() {
        return steps;
    }

    public void step(String text) {
        String line = LocalTime.now().format(TS) + "  " + text;
        steps.add(line);
        progress.accept("    " + line);
    }

    // ---------- 基线 ----------

    /** 把区域内全部甲烷测点注入安全浓度（标校状态），并等待各断电器供电、馈电状态也恢复为有电。 */
    public boolean baseline(int region, long timeoutMs) throws IOException {
        StationProbe p = probe(region);
        p.clear();
        RegionConfig r = mine.region(region);
        for (PointConfig pc : r.points()) {
            if (pc.kind() == SensorKind.METHANE) {
                p.inject(pc.id(), SAFE_CH4);
            }
        }
        if (r.windLock() != null) {
            p.call(Packet.of("FAN").put("on", "true"));
        }
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            boolean all = true;
            for (var rel : p.state().node("state").get("relays")) {
                all &= rel.get("power").asBoolean() && rel.get("feed").asBoolean();
            }
            if (all) {
                return true;
            }
            sleep(200);
        }
        return false;
    }

    // ---------- 中心站 ----------

    /** 当前工作主机的客户端；都不可用时返回 null。 */
    public ApiClient activeCenter() {
        for (ApiClient c : List.of(centerA, centerB)) {
            Packet p = c.tryCall(Packet.of("STATUS"));
            if (p != null && p.isOk() && p.node("active").asBoolean()) {
                return c;
            }
        }
        return null;
    }

    public ApiClient centerA() {
        return centerA;
    }

    public ApiClient centerB() {
        return centerB;
    }

    public JsonNode stationStatus(ApiClient center, int region) throws IOException {
        for (JsonNode s : center.call(Packet.of("STATUS")).orThrow().node("stations")) {
            if (s.get("region").asInt() == region) {
                return s;
            }
        }
        throw new IllegalArgumentException("中心站没有区域 " + region);
    }

    /** 中心站显示的某测点当前值。 */
    public double centerValue(ApiClient center, int region, String point) throws IOException {
        for (JsonNode r : center.call(Packet.of("SNAPSHOT")).orThrow().node("regions")) {
            if (r.get("region").asInt() == region) {
                for (JsonNode p : r.get("points")) {
                    if (point.equals(p.get("id").asText())) {
                        return p.get("value").asDouble();
                    }
                }
            }
        }
        return Double.NaN;
    }

    public List<JsonNode> alarms(ApiClient center, long since) throws IOException {
        List<JsonNode> out = new ArrayList<>();
        center.call(Packet.of("ALARMS").put("since", since)).orThrow().node("items").forEach(out::add);
        return out;
    }

    // ---------- 链路 ----------

    public void link(String op, int region, Map<String, Object> args) throws IOException {
        Packet p = Packet.of(op).put("region", region);
        if (args != null) {
            args.forEach((k, v) -> p.put(k, String.valueOf(v)));
        }
        link.call(p).orThrow();
    }

    public void linkClear(int region) throws IOException {
        link("CLEAR", region, null);
    }

    public boolean linkAvailable() {
        return link.tryCall(Packet.of("STATUS")) != null;
    }

    /** 等待中心站认定分站在线（或离线），返回达成时刻，超时返回 -1。 */
    public long awaitOnline(ApiClient center, int region, boolean online, long timeoutMs) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            Packet p = center.tryCall(Packet.of("STATUS"));
            if (p != null && p.isOk()) {
                for (JsonNode s : p.node("stations")) {
                    if (s.get("region").asInt() == region && s.get("online").asBoolean() == online) {
                        return System.currentTimeMillis();
                    }
                }
            }
            sleep(100);
        }
        return -1;
    }

    public static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        probes.values().forEach(StationProbe::close);
        centerA.close();
        centerB.close();
        link.close();
    }
}
