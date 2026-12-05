package cn.edu.cumt.kjeval.kj.center;

import cn.edu.cumt.kjeval.common.AccessPolicy;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.common.Wire;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * 中心站查询接口服务器：每个连接一个虚拟线程，循环读取平台报文（4 字节长度＋JSON），按操作名查路由表处理。
 * 只读操作不限来源；写操作（报警处置、测试钩子）先按来源地址白名单检查，执行与拒绝都写审计事件。
 * 启用用户管理后（AQ 6201—2019 第5.6.1条），受保护的写操作还须携带有效会话令牌且角色有权；遥控断电/复电须再次输入口令；
 * 每次受保护操作（含被拒绝的）都写入历史库的操作记录。
 */
final class ApiServer implements AutoCloseable {
    private final AccessPolicy access;
    private final Events events;
    private final Map<String, Function<Packet, Packet>> routes = new ConcurrentHashMap<>();
    private final Set<String> writeOps = ConcurrentHashMap.newKeySet();
    private volatile boolean running = true;
    private ServerSocket server;
    private volatile UserStore users;
    private volatile Historian hist;
    /** 需要登录授权的写操作。 */
    static final Set<String> PROTECTED = Set.of("HANDLE", "DEVICE_RECORD", "REMOTE_CONTROL", "BACKUP");

    void users(UserStore u, Historian h) {
        this.users = u;
        this.hist = h;
        route("LOGIN", this::login);
        route("LOGOUT", r -> {
            UserStore us = users;
            if (us != null) {
                us.logout(r.str("token", null));
            }
            return Packet.ok();
        });
        route("WHOAMI", r -> {
            UserStore us = users;
            UserStore.Session se = us == null ? null : us.session(r.str("token", null), System.currentTimeMillis());
            return se == null ? Packet.ok().put("auth", us != null).put("login", false)
                    : Packet.ok().put("auth", true).put("login", true).put("username", se.username()).put("name", se.name())
                    .put("role", se.role()).putObject("permissions", UserStore.ROLES.get(se.role()));
        });
    }

    private Packet login(Packet r) {
        UserStore us = users;
        if (us == null) {
            return Packet.error("中心站未启用用户管理（--users）");
        }
        String u = r.str("username", "");
        try {
            UserStore.Session se = us.login(u, r.str("password", ""), System.currentTimeMillis());
            oplog(u, se.role(), "LOGIN", "", "登录", true, r);
            return Packet.ok().put("token", se.token()).put("username", se.username()).put("name", se.name()).put("role", se.role())
                    .put("expires", se.expires()).putObject("permissions", UserStore.ROLES.get(se.role()));
        } catch (IllegalArgumentException e) {
            oplog(u, "", "LOGIN", "", e.getMessage(), false, r);
            events.add("审计", 0, "登录失败：" + u + "（" + e.getMessage() + "）");
            return Packet.error(e.getMessage());
        }
    }

    private void oplog(String user, String role, String op, String target, String detail, boolean ok, Packet r) {
        Historian h = hist;
        if (h != null) {
            h.op(user, role, op, target, detail, ok, r.str("_from", ""));
        }
    }

    ApiServer(AccessPolicy access, Events events) {
        this.access = access;
        this.events = events;
    }

    /** 注册只读操作。 */
    ApiServer route(String op, Function<Packet, Packet> handler) {
        routes.put(op, handler);
        return this;
    }

    /** 注册写操作（受来源地址白名单控制并审计）。 */
    ApiServer writeRoute(String op, Function<Packet, Packet> handler) {
        writeOps.add(op);
        return route(op, handler);
    }

    /** 实际监听端口（启动时传 0 由系统分配，测试用）。 */
    int port() {
        return server == null ? -1 : server.getLocalPort();
    }

    void start(String host, int port) throws IOException {
        server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(InetAddress.getByName(host), port), 32);
        Thread.ofVirtual().name("api-accept").start(this::acceptLoop);
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket s = server.accept();
                Thread.ofVirtual().name("api-conn").start(() -> serve(s));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void serve(Socket s) {
        try (s; DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
             DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()))) {
            while (running) {
                Packet req = Wire.read(in);
                Packet resp;
                try {
                    resp = dispatch(req, s.getInetAddress());
                } catch (RuntimeException e) {
                    resp = Packet.error(String.valueOf(e.getMessage()));
                }
                Wire.write(out, resp);
            }
        } catch (IOException ignored) {
            // 客户端断开
        }
    }

    private Packet dispatch(Packet req, InetAddress from) {
        Function<Packet, Packet> h = routes.get(req.op());
        if (h == null) {
            return Packet.error("不支持的操作：" + req.op());
        }
        if (writeOps.contains(req.op())) {
            if (!access.allows(from)) {
                events.add("审计", 0, "拒绝来自 " + from.getHostAddress() + " 的 " + req.op() + " 操作（不在白名单 " + access + "）");
                return Packet.error("来源地址 " + from.getHostAddress() + " 无权执行 " + req.op());
            }
            events.add("审计", 0, req.op() + " 操作来自 " + from.getHostAddress());
        }
        req.put("_from", from.getHostAddress());
        UserStore us = users;
        if (us != null && PROTECTED.contains(req.op())) {
            UserStore.Session se = us.session(req.str("token", null), System.currentTimeMillis());
            String target = req.str("device", req.str("relay", String.valueOf(req.num("id", 0))));
            if (se == null) {
                oplog("", "", req.op(), target, "未登录或会话已过期", false, req);
                return Packet.error("请先登录（" + req.op() + " 需要操作权限）");
            }
            if (!UserStore.permits(se.role(), req.op())) {
                oplog(se.username(), se.role(), req.op(), target, "角色无权执行", false, req);
                events.add("审计", 0, se.name() + "（" + se.role() + "）无权执行 " + req.op());
                return Packet.error("角色“" + se.role() + "”无权执行 " + req.op());
            }
            if (req.op().equals("REMOTE_CONTROL") && !us.verify(se.username(), req.str("password", null))) {
                oplog(se.username(), se.role(), req.op(), target, "控制口令确认失败", false, req);
                return Packet.error("遥控操作须再次输入口令确认，口令不正确");
            }
            req.put("_user", se.username()).put("_name", se.name()).put("_role", se.role());
            Packet resp = h.apply(req);
            oplog(se.username(), se.role(), req.op(), target, summary(req) + (resp.isOk() ? "" : "；失败：" + resp.str("message", "")),
                    resp.isOk(), req);
            return resp;
        }
        return h.apply(req);
    }

    private static String summary(Packet r) {
        return switch (r.op()) {
            case "HANDLE" -> "处置报警 #" + r.num("id", 0) + "：" + r.str("cause", "") + "；" + r.str("measure", "");
            case "DEVICE_RECORD" -> "设备 " + r.str("device", "") + " " + r.str("kind", "") + "：" + r.str("content", "");
            case "REMOTE_CONTROL" -> "区域 " + r.num("region", 0) + " 断电器 " + r.str("relay", "") + (r.flag("cut") ? " 遥控断电" : " 遥控复电")
                    + "，原因：" + r.str("reason", "");
            default -> r.op();
        };
    }

    @Override
    public void close() throws IOException {
        running = false;
        if (server != null) {
            server.close();
        }
    }
}
