package cn.edu.cumt.kjeval.proxy;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 一个故障事件。未用到的参数取默认值 0。
 *
 * @param type       故障类型
 * @param direction  作用方向，默认 UP（客户端到服务端）
 * @param connection 作用于第几条连接（从 1 开始），0 表示所有连接
 * @param message    消息触发类故障作用于该方向上的第几条消息（从 1 开始）
 * @param atMs       时间触发类故障在连接建立后多少毫秒生效
 * @param offset     切分位置、截断保留的字节数，或 CORRUPT 翻转的字节位置（0 为随机）
 * @param delayMs    切分片段之间、逐字节发送之间的间隔，或 LATENCY 的基础延迟
 * @param jitterMs   LATENCY 的抖动幅度
 * @param count      COALESCE 合并的消息条数
 * @param durationMs STALL 的持续时间
 * @param rate       THROTTLE 的速率，字节每秒
 */
@JsonInclude(JsonInclude.Include.NON_DEFAULT)
public record FaultEvent(FaultType type, Direction direction, int connection, int message, long atMs,
                         int offset, long delayMs, long jitterMs, int count, long durationMs, long rate) {

    public FaultEvent {
        if (type == null) {
            throw new IllegalArgumentException("故障类型不能为空");
        }
        if (direction == null) {
            direction = Direction.UP;
        }
    }

    public static FaultEvent split(int message, int offset, long delayMs) {
        return new FaultEvent(FaultType.SPLIT, Direction.UP, 1, message, 0, offset, delayMs, 0, 0, 0, 0);
    }

    public static FaultEvent headerCut(int message, int offset, long delayMs) {
        return new FaultEvent(FaultType.HEADER_CUT, Direction.UP, 1, message, 0, offset, delayMs, 0, 0, 0, 0);
    }

    public static FaultEvent bytewise(int message, long delayMs) {
        return new FaultEvent(FaultType.BYTEWISE, Direction.UP, 1, message, 0, 0, delayMs, 0, 0, 0, 0);
    }

    public static FaultEvent coalesce(int message, int count) {
        return new FaultEvent(FaultType.COALESCE, Direction.UP, 1, message, 0, 0, 0, 0, count, 0, 0);
    }

    public static FaultEvent timed(FaultType type, int connection, long atMs, long durationMs) {
        return new FaultEvent(type, Direction.UP, connection, 0, atMs, 0, 0, 0, 0, durationMs, 0);
    }

    public FaultEvent withDirection(Direction d) {
        return new FaultEvent(type, d, connection, message, atMs, offset, delayMs, jitterMs, count, durationMs, rate);
    }

    public FaultEvent withConnection(int c) {
        return new FaultEvent(type, direction, c, message, atMs, offset, delayMs, jitterMs, count, durationMs, rate);
    }

    public boolean appliesTo(int connId) {
        return connection == 0 || connection == connId;
    }

    /** 便于写入反馈报告的中文描述。 */
    public String describe() {
        String where = (connection == 0 ? "所有连接" : "第" + connection + "条连接") + " " + direction.arrow();
        return switch (type) {
            case SPLIT -> where + " 第" + message + "条消息在第" + offset + "字节处切开，间隔" + delayMs + "ms发送";
            case HEADER_CUT -> where + " 第" + message + "条消息在长度头第" + offset + "字节处切开，间隔" + delayMs + "ms发送";
            case BYTEWISE -> where + " 第" + message + "条消息逐字节发送，每字节间隔" + delayMs + "ms";
            case CORRUPT -> where + " 第" + message + "条消息" + (offset > 0 ? "第" + offset + "字节" : "随机位置") + "翻转1位（误码）";
            case COALESCE -> where + " 从第" + message + "条起" + count + "条消息合并为一次发送";
            case TRUNCATE -> where + " 第" + message + "条消息只发送前" + offset + "字节后断开";
            case DISCONNECT_AFTER -> where + " 第" + message + "条消息后正常断开";
            case RESET_AFTER -> where + " 第" + message + "条消息后发送RST重置";
            case STALL -> where + " 第" + atMs + "ms起停顿" + durationMs + "ms";
            case FREEZE -> where + " 第" + atMs + "ms起冻结（不转发也不断开）";
            case RESET -> where + " 第" + atMs + "ms发送RST重置";
            case CLOSE -> where + " 第" + atMs + "ms正常断开";
            case HALF_CLOSE -> where + " 第" + atMs + "ms半关闭";
            case LATENCY -> where + " 每次发送延迟" + delayMs + "±" + jitterMs + "ms";
            case THROTTLE -> where + " 限速" + rate + "B/s";
        };
    }
}
