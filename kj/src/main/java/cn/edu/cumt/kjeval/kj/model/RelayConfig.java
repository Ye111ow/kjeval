package cn.edu.cumt.kjeval.kj.model;

/**
 * 断电器（断电控制器）及其馈电传感器。
 *
 * @param id       断电器编号，如 K1
 * @param name     名称
 * @param area     断电范围（规程表 19 的“断电范围”列）
 * @param fanRelay 是否为局部通风机的控制（风电闭锁中“闭锁局部通风机”）
 */
public record RelayConfig(String id, String name, String area, boolean fanRelay) {
}
