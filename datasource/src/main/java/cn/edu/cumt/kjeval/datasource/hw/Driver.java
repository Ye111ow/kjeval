package cn.edu.cumt.kjeval.datasource.hw;

/**
 * 协议驱动（南向接口）。一个驱动实例对应一条到设备的连接；读写按数据区与地址进行，
 * 换算、质量判断、重连与降级由 {@link DeviceRunner} 统一处理，驱动只负责协议本身。
 * 新协议（如 OPC UA、CAN、厂商私有协议）实现此接口并在 {@link Drivers} 中按 URI 的 scheme 注册即可。
 */
public interface Driver extends AutoCloseable {
    void connect(Endpoint ep, long timeoutMs) throws Exception;

    /** 读一段连续地址；寄存器返回 16 位字，线圈与离散输入返回 0/1。 */
    int[] read(int unitId, Resource.Table table, int offset, int count) throws Exception;

    /** 写线圈（words[0] 为 0/1）或保持寄存器。 */
    void write(int unitId, Resource.Table table, int offset, int[] words) throws Exception;

    @Override
    void close();
}
