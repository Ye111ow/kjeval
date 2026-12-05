package cn.edu.cumt.kjeval.kj.model;

/**
 * 异地断电规则：触发传感器与被控断电器不在同一分站，由中心站转发控制命令
 * （AQ 6201—2019 第 3.47 条“异地控制”；规程第五百二十八条“最远监控距离超过 2000m 时可由井下设备异地断电”）。
 */
public record RemoteRule(String id, int sensorRegion, String sensorPoint, int relayRegion, String relayId,
                         String basis) {
}
