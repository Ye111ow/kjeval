package cn.edu.cumt.kjeval.datasource;

import java.util.Map;

/**
 * 数据源统一接口。分站按固定节拍调用 {@link #sample()} 取各通道最新读数，
 * 不关心数据来自公开数据集回放、参数化模拟还是 Modbus 硬件。
 */
public interface SensorSource extends AutoCloseable {
    /** 数据源名称，用于界面和报告中的数据出处说明。 */
    String name();

    /** 出处说明，例如数据集 DOI、模拟参数依据、设备地址。 */
    String provenance();

    void start() throws Exception;

    /** 当前时刻各通道的最新读数。 */
    Map<String, Reading> sample();

    @Override
    default void close() {
    }
}
