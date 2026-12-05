package cn.edu.cumt.kjeval.eval.link;

import cn.edu.cumt.kjeval.common.AccessPolicy;
import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.common.Log;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.common.Wire;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.Topology;
import cn.edu.cumt.kjeval.proxy.Direction;
import cn.edu.cumt.kjeval.proxy.EventRecorder;
import cn.edu.cumt.kjeval.proxy.FaultEvent;
import cn.edu.cumt.kjeval.proxy.FaultPlan;
import cn.edu.cumt.kjeval.proxy.FaultProxy;
import cn.edu.cumt.kjeval.proxy.FaultType;
import cn.edu.cumt.kjeval.proxy.Framers;
import cn.edu.cumt.kjeval.proxy.ProxyEvent;
import com.fasterxml.jackson.databind.node.ArrayNode;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 链路故障服务：在每个区域的“分站—中心站”链路上架设故障注入代理（lab 模式监听 172.22.N.2:5100，
 * 转发到 172.22.N.10:5100），并提供控制接口，供测评引擎和界面在运行中注入断线、冻结（半开）、停顿、延迟抖动，
 * 链路限速（模拟 RS485 等低速总线），以及按帧的拆包、粘包、逐字节、截断等消息级故障。
 * 控制接口地址：dev 127.0.0.1:7300；lab 172.22.17.31:7300（部署在测评执行节点上）。
 */
public final class LinkFaultService implements AutoCloseable {
    private final MineConfig mine;
    private final Map<Integer, FaultProxy> proxies = new TreeMap<>();
    private final Map<Integer, EventRecorder> recorders = new HashMap<>();
    private ServerSocket api;
    /** 控制接口来源地址白名单：注入故障只允许测评网段或本机发起。 */
    private final AccessPolicy access;

    public LinkFaultService(MineConfig mine) {
        this.mine = mine;
        this.access = AccessPolicy.forMode(mine.topology().lab());
    }

    public static String apiHost(MineConfig mine) {
        return mine.topology().lab() ? Topology.CORE + ".31" : "127.0.0.1";
    }

    public static final int API_PORT = 7300;

    public void start() throws IOException {
        Topology t = mine.topology();
        for (RegionConfig r : mine.regions()) {
            EventRecorder rec = new EventRecorder();
            FaultProxy p = new FaultProxy(t.linkHost(r.id()), t.linkPort(r.id()), t.stationHost(r.id()),
                    t.stationDataPort(r.id()), Framers.fromSpec("kj"), FaultPlan.none(), rec).start();
            proxies.put(r.id(), p);
            recorders.put(r.id(), rec);
            Log.info("链路代理 区域" + r.id() + "：" + t.linkHost(r.id()) + ":" + t.linkPort(r.id()) + " → "
                    + t.stationHost(r.id()) + ":" + t.stationDataPort(r.id()));
        }
        api = new ServerSocket();
        api.setReuseAddress(true);
        api.bind(new InetSocketAddress(InetAddress.getByName(apiHost(mine)), API_PORT), 16);
        Log.info("链路故障服务控制接口：" + apiHost(mine) + ":" + API_PORT);
        Thread.ofVirtual().name("link-accept").start(this::loop);
    }

    private void loop() {
        while (true) {
            try {
                Socket s = api.accept();
                Thread.ofVirtual().name("link-conn").start(() -> serve(s));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void serve(Socket s) {
        if (!access.allows(s.getInetAddress())) {
            Log.info("审计：拒绝来自 " + s.getInetAddress().getHostAddress() + " 的控制连接（白名单 " + access + "）");
            try {
                s.close();
            } catch (IOException ignored) {
                // 已关闭
            }
            return;
        }
        try (s; DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()))) {
            while (true) {
                Packet req = Wire.read(in);
                Packet resp;
                try {
                    resp = handle(req);
                } catch (RuntimeException e) {
                    resp = Packet.error(String.valueOf(e.getMessage()));
                }
                Wire.write(out, resp);
            }
        } catch (IOException ignored) {
            // 客户端断开
        }
    }

    private FaultProxy proxy(Packet req) {
        FaultProxy p = proxies.get((int) req.num("region", 0));
        if (p == null) {
            throw new IllegalArgumentException("没有区域 " + req.num("region", 0) + " 的链路");
        }
        return p;
    }

    private Packet handle(Packet req) {
        switch (req.op()) {
            case "STATUS" -> {
                ArrayNode a = Json.MAPPER.createArrayNode();
                proxies.forEach((r, p) -> a.addObject().put("region", r).put("down", p.isDown()).put("frozen", p.isFrozen())
                        .put("connections", p.liveConnections()).put("latencyMs", p.latencyMs()).put("jitterMs", p.jitterMs())
                        .put("stalled", p.isStalled()).put("pendingFaults", p.pendingMessageFaults()).put("bandwidthBps", p.bandwidthBps()));
                return Packet.ok().putNode("links", a);
            }
            case "DOWN" -> proxy(req).setDown(Boolean.parseBoolean(req.str("on", "true")));
            case "FREEZE" -> proxy(req).setFrozen(Boolean.parseBoolean(req.str("on", "true")));
            case "STALL" -> proxy(req).stall(req.num("ms", 1000));
            case "LATENCY" -> proxy(req).setLatency(req.num("ms", 0), req.num("jitter", 0));
            case "BANDWIDTH" -> proxy(req).setBandwidth(req.num("bps", 0));
            case "BANDWIDTH_ALL" -> proxies.values().forEach(p -> p.setBandwidth(req.num("bps", 0)));
            case "MSG_FAULT" -> {
                FaultType type = FaultType.valueOf(req.str("type"));
                Direction dir = Direction.valueOf(req.str("direction", "DOWN"));
                FaultEvent e = new FaultEvent(type, dir, 0, 0, 0, (int) req.num("offset", 0), req.num("delayMs", 0), 0,
                        (int) req.num("count", 2), 0, 0);
                proxy(req).messageFault(e, (int) req.num("messages", 1));
            }
            case "CLEAR" -> proxy(req).clearRuntime();
            case "EVENTS" -> {
                EventRecorder rec = recorders.get((int) req.num("region", 0));
                long since = req.num("since", 0);
                List<ProxyEvent> ev = rec.snapshot().stream()
                        .filter(e -> rec.startEpochMillis() + e.tMicros() / 1000 >= since).toList();
                return Packet.ok().put("start", rec.startEpochMillis()).putObject("events", ev);
            }
            default -> {
                return Packet.error("不支持的操作：" + req.op());
            }
        }
        return Packet.ok().put("t", System.currentTimeMillis());
    }

    @Override
    public void close() throws IOException {
        proxies.values().forEach(FaultProxy::close);
        if (api != null) {
            api.close();
        }
    }

    /** 用法：LinkFaultService --config config/mine-dev.json */
    public static void main(String[] args) throws Exception {
        String cfg = args.length > 1 ? args[1] : "config/mine-dev.json";
        Log.init("link");
        LinkFaultService s = new LinkFaultService(Json.read(Path.of(cfg), MineConfig.class));
        s.start();
        Thread.currentThread().join();
    }
}
