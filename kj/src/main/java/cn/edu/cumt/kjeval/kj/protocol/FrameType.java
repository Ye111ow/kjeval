package cn.edu.cumt.kjeval.kj.protocol;

/** 帧类型。高位为 1 表示分站发往中心站的应答。 */
public enum FrameType {
    POLL(0x01), DATA(0x81),
    CTRL(0x02), CTRL_ACK(0x82),
    RESYNC(0x03), HISTORY(0x83),
    TIME(0x04), TIME_ACK(0x84);

    private final int code;

    FrameType(int code) {
        this.code = code;
    }

    public int code() {
        return code;
    }

    public static FrameType of(int code) {
        FrameType t = find(code);
        if (t == null) {
            throw new IllegalArgumentException("未知帧类型 0x" + Integer.toHexString(code));
        }
        return t;
    }

    /** 按编码查找，未知编码返回 null（解析网络数据时用，不抛非受检异常）。 */
    public static FrameType find(int code) {
        for (FrameType t : values()) {
            if (t.code == code) {
                return t;
            }
        }
        return null;
    }
}
