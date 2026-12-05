package cn.edu.cumt.kjeval.kj.model;

import java.util.List;

/**
 * 测点配置。
 *
 * @param id         分站内测点号，如 T0、FS1、JF1
 * @param name       测点名称，如“12301 回风隅角甲烷”
 * @param kind       测点类型
 * @param location   设置地点（对应表 19 的行）
 * @param thresholds 门限，开关量为 null
 * @param source     数据来源绑定，如 dataset:MM263、sim:CO1、modbus:MM263
 * @param cutRelays  超限或故障时断电的断电器编号（就地控制）
 * @param faultLock  传感器故障时是否闭锁断电
 */
public record PointConfig(String id, String name, SensorKind kind, String location, Thresholds thresholds,
                          String source, List<String> cutRelays, boolean faultLock) {
    public PointConfig {
        cutRelays = cutRelays == null ? List.of() : List.copyOf(cutRelays);
    }
}
