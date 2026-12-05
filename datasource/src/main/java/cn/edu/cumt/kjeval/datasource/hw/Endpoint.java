package cn.edu.cumt.kjeval.datasource.hw;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 设备通信地址（统一 URI 写法，参照 OpenRemote Agent、PLC4X 连接串）：
 * <ul>
 *   <li>modbus-tcp://172.22.17.33:5502 —— Modbus TCP 网关、I/O 模块或支持 Modbus TCP 的分站；</li>
 *   <li>modbus-rtu:///dev/ttyUSB0?baud=9600&amp;parity=N —— RS485 串口直连（Windows 写 modbus-rtu://COM3?baud=9600）。</li>
 * </ul>
 * 驱动按 scheme 选择，新增协议只需实现 {@link Driver} 并在 {@link Drivers} 注册。
 */
public record Endpoint(String scheme, String host, int port, String path, Map<String, String> params) {
    public static Endpoint parse(String s) {
        if (s == null || s.isBlank()) {
            throw new IllegalArgumentException("设备地址为空");
        }
        URI u = URI.create(s.strip());
        if (u.getScheme() == null) {
            throw new IllegalArgumentException("设备地址缺少协议：" + s);
        }
        Map<String, String> q = new LinkedHashMap<>();
        if (u.getQuery() != null) {
            for (String kv : u.getQuery().split("&")) {
                int i = kv.indexOf('=');
                q.put(i < 0 ? kv : kv.substring(0, i), i < 0 ? "" : kv.substring(i + 1));
            }
        }
        String path = u.getPath() == null || u.getPath().isEmpty() ? u.getHost() : u.getPath();
        if (u.getScheme().equals("modbus-rtu") && u.getHost() != null && (u.getPath() == null || u.getPath().isEmpty())) {
            path = u.getHost();
        }
        return new Endpoint(u.getScheme(), u.getHost(), u.getPort(), path, Map.copyOf(q));
    }

    public String param(String k, String def) {
        return params.getOrDefault(k, def);
    }

    @Override
    public String toString() {
        return scheme.equals("modbus-tcp") ? scheme + "://" + host + ":" + (port < 0 ? 502 : port)
                : scheme + "://" + path + (params.isEmpty() ? "" : "?" + params);
    }
}
