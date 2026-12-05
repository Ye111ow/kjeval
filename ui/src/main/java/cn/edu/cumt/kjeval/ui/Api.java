package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Net;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.eval.harness.ApiClient;
import cn.edu.cumt.kjeval.eval.link.LinkFaultService;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.Topology;
import javafx.application.Platform;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** 界面后台通信层：中心站主机 A/B、链路故障服务的查询与控制，请求在后台线程执行，结果回到界面线程。 */
public final class Api {
    private final MineConfig mine;
    private final ApiClient centerA;
    private final ApiClient centerB;
    private final ApiClient link;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ui-io");
        t.setDaemon(true);
        return t;
    });
    private final Consumer<String> onError;
    /** 各主机上的会话令牌（主备两台分别登录，切换后不必重新登录）。 */
    private final Map<ApiClient, String> tokens = new ConcurrentHashMap<>();
    private volatile String userName = "";
    private volatile String userRole = "";

    public Api(MineConfig mine, Consumer<String> onError) {
        this.mine = mine;
        Topology t = mine.topology();
        Net.setLocalNode(t.consoleHost());
        this.centerA = new ApiClient(t.centerHost('A'), t.centerApiPort('A'));
        this.centerB = new ApiClient(t.centerHost('B'), t.centerApiPort('B'));
        this.link = new ApiClient(LinkFaultService.apiHost(mine), LinkFaultService.API_PORT);
        this.onError = onError;
    }

    public MineConfig mine() {
        return mine;
    }

    public ApiClient centerA() {
        return centerA;
    }

    public ApiClient centerB() {
        return centerB;
    }

    public ApiClient link() {
        return link;
    }

    /** 当前工作主机，没有则返回 null（在后台线程调用）。 */
    public ApiClient active() {
        for (ApiClient c : List.of(centerA, centerB)) {
            Packet p = c.tryCall(Packet.of("STATUS"));
            if (p != null && p.isOk() && p.node("active").asBoolean()) {
                return c;
            }
        }
        return null;
    }

    /**
     * 登录（AQ 6201 第5.6.1条）：在主机 A、B 上分别登录并保存会话令牌。两台都失败时抛出异常（含中心站给出的原因）。
     * 在后台线程调用。
     */
    public String login(String username, String password) throws IOException {
        String err = "中心站不可达";
        tokens.clear();
        for (ApiClient c : List.of(centerA, centerB)) {
            Packet p = c.tryCall(Packet.of("LOGIN").put("username", username).put("password", password));
            if (p != null && p.isOk()) {
                tokens.put(c, p.str("token", ""));
                userName = p.str("name", username);
                userRole = p.str("role", "");
            } else if (p != null) {
                err = p.str("message", err);
            }
        }
        if (tokens.isEmpty()) {
            userName = "";
            userRole = "";
            throw new IOException(err);
        }
        return userName + "（" + userRole + "）";
    }

    public void logout() {
        tokens.forEach((c, t) -> c.tryCall(Packet.of("LOGOUT").put("token", t)));
        tokens.clear();
        userName = "";
        userRole = "";
    }

    /** 给受保护的写操作附上该主机的会话令牌。 */
    public Packet auth(ApiClient c, Packet p) {
        String t = c == null ? null : tokens.get(c);
        return t == null ? p : p.put("token", t);
    }

    public boolean loggedIn() {
        return !tokens.isEmpty();
    }

    public String user() {
        return userName.isEmpty() ? "" : userName + "（" + userRole + "）";
    }

    public <T> void run(Callable<T> work, Consumer<T> ok) {
        io.submit(() -> {
            try {
                T v = work.call();
                Platform.runLater(() -> {
                    try {
                        ok.accept(v);
                    } catch (RuntimeException e) {
                        // 被测系统重启或应答不完整时，本次刷新跳过，下次刷新再显示
                        onError.accept("界面刷新跳过：" + (e.getMessage() == null ? e.toString() : e.getMessage()));
                    }
                });
            } catch (Exception e) {
                Platform.runLater(() -> onError.accept(e.getMessage() == null ? e.toString() : e.getMessage()));
            }
        });
    }
}
