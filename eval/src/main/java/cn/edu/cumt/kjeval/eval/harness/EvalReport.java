package cn.edu.cumt.kjeval.eval.harness;

import java.util.List;
import java.util.Map;

/**
 * 一次测评的检测报告。
 *
 * @param title       报告标题
 * @param target      被测系统说明（型号、配置）
 * @param profile     被测配置：合规配置 / 缺陷配置（列出缺陷）
 * @param mode        dev / lab
 * @param endpoints   测评涉及的网络端点
 * @param provenance  数据来源说明
 * @param startedAt   开始时间（文字）
 * @param durationMs  总用时
 * @param items       各测评项结果
 * @param byCategory  各类别通过率（0~100）
 * @param passed      通过项数
 * @param total       总项数
 */
public record EvalReport(String title, String target, String profile, String mode, List<String> endpoints,
                         List<String> provenance, String startedAt, long durationMs, List<ItemResult> items,
                         Map<String, Double> byCategory, int passed, int total) {
}
