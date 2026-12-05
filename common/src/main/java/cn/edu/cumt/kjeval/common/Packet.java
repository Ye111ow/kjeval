package cn.edu.cumt.kjeval.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * 平台通信协议的一个报文：JSON 头部（必含 op 字段）加可选的二进制载荷。
 * 线路格式见 {@link Wire}。
 */
public final class Packet {
    private final ObjectNode header;
    private final byte[] body;

    public Packet(ObjectNode header, byte[] body) {
        this.header = header;
        this.body = body == null ? new byte[0] : body;
    }

    public static Packet of(String op) {
        ObjectNode h = Json.MAPPER.createObjectNode();
        h.put("op", op);
        return new Packet(h, null);
    }

    public static Packet ok() {
        return of("OK");
    }

    public static Packet error(String message) {
        return of("ERR").put("message", message);
    }

    public String op() {
        return header.path("op").asText();
    }

    public boolean isOk() {
        return "OK".equals(op());
    }

    public Packet put(String key, String value) {
        header.put(key, value);
        return this;
    }

    public Packet put(String key, long value) {
        header.put(key, value);
        return this;
    }

    public Packet put(String key, boolean value) {
        header.put(key, value);
        return this;
    }

    public Packet put(String key, double value) {
        header.put(key, value);
        return this;
    }

    public Packet putNode(String key, JsonNode value) {
        header.set(key, value);
        return this;
    }

    public Packet putObject(String key, Object value) {
        header.set(key, Json.MAPPER.valueToTree(value));
        return this;
    }

    public Packet withBody(byte[] data) {
        return new Packet(header, data);
    }

    public String str(String key) {
        JsonNode n = header.get(key);
        return n == null || n.isNull() ? null : n.asText();
    }

    public String str(String key, String def) {
        String v = str(key);
        return v == null ? def : v;
    }

    public long num(String key, long def) {
        JsonNode n = header.get(key);
        return n == null || n.isNull() ? def : n.asLong();
    }

    public boolean flag(String key) {
        JsonNode n = header.get(key);
        return n != null && n.asBoolean();
    }

    public JsonNode node(String key) {
        return header.get(key);
    }

    /** 数组字段；缺少该字段（例如对端未启用相应功能、或正在重启）时返回空数组，便于直接遍历。 */
    public JsonNode list(String key) {
        JsonNode n = header.get(key);
        return n != null && n.isArray() ? n : Json.MAPPER.createArrayNode();
    }

    public ObjectNode header() {
        return header;
    }

    public byte[] body() {
        return body;
    }

    /** 失败时抛出异常，便于客户端代码链式使用。 */
    public Packet orThrow() {
        if (!isOk()) {
            throw new IllegalStateException(str("message", "请求失败"));
        }
        return this;
    }

    @Override
    public String toString() {
        return header + (body.length > 0 ? " +" + body.length + "B" : "");
    }
}
