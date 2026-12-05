package cn.edu.cumt.kjeval.proxy;

import java.util.List;

/**
 * 分帧器：把字节流切分成协议消息。代理据此识别消息边界，从而在“第 N 条消息”上注入故障。
 * 每个连接的每个方向各持有一个实例，实例不需要线程安全。
 */
public interface Framer {
    /** 送入新读到的字节，返回其中已经完整的消息（可能为空）。 */
    List<byte[]> feed(byte[] data, int off, int len);

    /** 连接关闭时仍未凑成完整消息的剩余字节。 */
    byte[] remainder();

    /** 消息头长度；没有消息头的协议返回 0。用于“长度头切断”故障。 */
    default int headerLength() {
        return 0;
    }
}
