package cn.edu.cumt.kjeval.datasource.hw;

/**
 * 一台设备的实例配置：通信参数＋台账信息。
 *
 * @param id             设备编号（台账编号），如 IO18-1
 * @param name           名称
 * @param profile        设备模板编号
 * @param endpoint       通信地址，如 modbus-tcp://127.0.0.1:5602
 * @param backup         备用通信地址（主链路连续失败后切换），可空
 * @param unitId         Modbus 从站地址
 * @param region         所属区域（分站）编号
 * @param pollMs         采集周期（毫秒），默认 1000
 * @param timeoutMs      单次请求超时，默认 1000
 * @param degradeAfter   连续失败多少次后降级（降低重试频率），默认 5
 * @param degradeMs      降级后的重试间隔，默认 10000
 * @param staleMs        超过多久没有成功读到判为数据过期，默认 3 个采集周期
 * @param ledger         台账信息
 */
public record DeviceSpec(String id, String name, String profile, String endpoint, String backup, int unitId, int region,
                         Long pollMs, Long timeoutMs, Integer degradeAfter, Long degradeMs, Long staleMs, Ledger ledger) {
    /**
     * 台账字段（AQ 1029-2019 第 10.2.1 条要求建立安全监控设备台账；字段参照常见台账格式）。
     *
     * @param category        设备类别（甲烷传感器、分站、断电控制器、馈电传感器、I/O 模块……）
     * @param principle       检测原理（载体催化、激光等，决定调校周期）
     * @param vendor          生产厂家
     * @param model           规格型号
     * @param serialNo        出厂编号
     * @param safetyCert      安全标志证书编号（MA 编号）
     * @param exMark          防爆标志，如 Ex ib I Mb
     * @param location        安装地点
     * @param installedOn     安装日期（yyyy-MM-dd）
     * @param calibrationDays 调校周期（天），为空时按检测原理取规程第 531 条的默认值
     * @param lastCalibrated  最近一次调校日期
     * @param state           状态：在用、备用、检修、报废
     * @param keeper          责任人
     */
    public record Ledger(String category, String principle, String vendor, String model, String serialNo, String safetyCert,
                         String exMark, String location, String installedOn, Integer calibrationDays, String lastCalibrated,
                         String state, String keeper) {
    }

    public DeviceSpec {
        if (id == null || id.isBlank() || profile == null || endpoint == null) {
            throw new IllegalArgumentException("设备配置缺少 id、profile 或 endpoint");
        }
        pollMs = pollMs == null ? 1000 : pollMs;
        timeoutMs = timeoutMs == null ? 1000 : timeoutMs;
        degradeAfter = degradeAfter == null ? 5 : degradeAfter;
        degradeMs = degradeMs == null ? 10_000 : degradeMs;
        staleMs = staleMs == null ? 3 * pollMs : staleMs;
        unitId = unitId <= 0 ? 1 : unitId;
    }
}
