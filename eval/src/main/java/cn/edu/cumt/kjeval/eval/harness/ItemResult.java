package cn.edu.cumt.kjeval.eval.harness;

import java.util.List;

/**
 * 一个测评项的结果。
 *
 * @param id        测评项编号，如 E1
 * @param name      名称
 * @param category  类别（就地控制、断网闭锁、异地控制、巡检、风电闭锁、故障闭锁、馈电监测、断线续传、通信告警、主备切换、联网上传、协议健壮性）
 * @param basis     依据条款
 * @param criterion 判定准则
 * @param measured  实测值（文字）
 * @param value     实测数值（毫秒、条数等，便于汇总），没有则为 NaN
 * @param passed    是否通过
 * @param steps     测试步骤与观察记录（带时间）
 * @param startedAt 开始时刻
 * @param durationMs 用时
 */
public record ItemResult(String id, String name, String category, String basis, String criterion, String measured,
                         double value, boolean passed, List<String> steps, long startedAt, long durationMs) {
}
