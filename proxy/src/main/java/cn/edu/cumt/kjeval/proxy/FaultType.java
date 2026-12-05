package cn.edu.cumt.kjeval.proxy;

/**
 * 故障类型。按触发方式分三组：
 * 消息触发（在第 N 条消息上生效）、时间触发（连接建立后第 atMs 毫秒生效）、整条连接生效。
 * 说明：应用层代理无法让 TCP 真正丢包，STALL 模拟的是丢包重传在应用层表现出的停顿。
 */
public enum FaultType {
    // 消息触发
    SPLIT("消息内切分"),
    HEADER_CUT("长度头切断"),
    BYTEWISE("逐字节慢发"),
    CORRUPT("误码（翻转 1 位）"),
    COALESCE("多条消息合并发送"),
    TRUNCATE("截断后断开"),
    DISCONNECT_AFTER("消息后正常断开"),
    RESET_AFTER("消息后连接重置"),
    // 时间触发
    STALL("链路停顿"),
    FREEZE("连接冻结（半开）"),
    RESET("连接重置"),
    CLOSE("正常断开"),
    HALF_CLOSE("半关闭"),
    // 整条连接
    LATENCY("延迟抖动"),
    THROTTLE("带宽限制");

    private final String label;

    FaultType(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public boolean messageTriggered() {
        return ordinal() <= RESET_AFTER.ordinal();
    }

    public boolean timeTriggered() {
        return ordinal() >= STALL.ordinal() && ordinal() <= HALF_CLOSE.ordinal();
    }

    public boolean connectionWide() {
        return this == LATENCY || this == THROTTLE;
    }
}
