package cn.edu.cumt.kjeval.kj.kb;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

/**
 * 知识库的数据结构（与 YAML 文件一一对应）。设计参考：ISA-18.2 报警合理化（原因、后果、动作、响应时间）、
 * Sigma 检测规则（id、状态生命周期、出处、误报说明、随规则存放的回归样例）、Prometheus 告警规则（开/关延时、合成序列单元测试）。
 */
public final class KbModel {
    private KbModel() {
    }

    /**
     * 出处。
     *
     * @param verify 核实级别：原文（本人读过原文）、转述（非官方转录）、摘要（只读摘要）、专利（读权利要求）
     */
    public record Source(String id, String title, String docNo, String date, String url, String local, String verify,
                         String note) {
    }

    /** 位置类（本体中的“设置地点”），upstream 为沿风流的上游位置。 */
    public record Location(String name, String group, List<String> upstream, String note) {
    }

    /** 角色：在同一区域内按“测点类型 + 设置地点”找到对应测点。 */
    public record Role(String kind, String location, String desc) {
    }

    /** 级别：rank 越大越严重。 */
    public record Level(String name, int rank, String meaning) {
    }

    /** 本体。 */
    public record Ontology(List<Location> locations, Map<String, Role> roles, List<Level> levels) {
    }

    /** 规则适用范围：each 表示对每个匹配的测点各建一个绑定（角色名 self），roles 为同一区域内还需要的角色。 */
    public record Each(String kind, List<String> locations, Boolean thresholds) {
    }

    public record Scope(Each each, List<String> roles, List<String> optional) {
    }

    /** 平台设定参数：规范没有给数值时使用，必须写明取值理由。 */
    public record Param(double value, String unit, String basis) {
    }

    /** 一个级别的触发与清除条件，onDelay/offDelay 为开/关延时（如 "5m"）。 */
    public record LevelRule(String level, String when, String clear, String onDelay, String offDelay) {
    }

    /** 报警合理化信息。 */
    public record Rationale(String cause, String consequence, String action, String responseTime) {
    }

    public record Reference(String source, String clause, String note) {
    }

    /**
     * 回归样例：series 为各角色的合成序列（1 秒一条），status 为状态位序列；locations 为角色绑定的设置地点；
     * expect 为期望的级别变化，形如 "60:报警"、"150:正常"（允许 ±3 秒），空列表表示“不应触发”。
     */
    public record TestCase(String name, Map<String, String> series, Map<String, String> status,
                           Map<String, String> locations, List<String> expect) {
    }

    /** 一条规则。 */
    public record Rule(String id, String name, int version, String status, String type, Scope scope,
                       Map<String, Param> params, List<LevelRule> levels, String suppress, String suppressNote,
                       Rationale rationale, List<Reference> references, List<String> falsePositives,
                       List<TestCase> tests, String changeLog) {
    }

    /** 语料清单中的一份原文：scheme 为切分方式（article / numbered / item），start/end 为正文起止标记。 */
    public record CorpusDoc(String source, String file, String scheme, String start, Integer startOccurrence, String end) {
    }

    /** 处置预案的触发条件：138 号文异常类型编码、测点类型、知识库规则。 */
    public record Trigger(List<String> codes, List<String> kinds, List<String> rules) {
    }

    /** 处置步骤：who 做什么，refs 为“出处编号 条款”形式的依据（如 "GZ2025 第533条"）。 */
    public record Step(String who, @JsonProperty("do") String text, List<String> refs) {
    }

    /** 处置预案。 */
    public record Playbook(String id, String name, Trigger trigger, List<Step> steps) {
    }

    /**
     * 检索评测用的标注查询：relevant 为相关条款编号（如 "GZ2025#193"），为空表示知识库里没有依据（应拒答）。
     */
    public record Qrel(String q, List<String> relevant, String note) {
    }
}
