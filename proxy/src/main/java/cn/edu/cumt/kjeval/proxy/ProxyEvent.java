package cn.edu.cumt.kjeval.proxy;

/**
 * 代理记录的一条事件，用于判定、反馈和时序图回放。
 *
 * @param tMicros   相对代理启动的微秒数
 * @param conn      连接编号
 * @param direction 方向，OPEN/CLOSE 等事件为 null
 * @param kind      OPEN、WRITE、FAULT、CLOSE、ERROR
 * @param bytes     本次写出的字节数
 * @param preview   数据预览（可打印文本或十六进制）
 * @param note      补充说明，例如故障描述
 */
public record ProxyEvent(long tMicros, int conn, Direction direction, String kind, int bytes,
                         String preview, String note) {
}
