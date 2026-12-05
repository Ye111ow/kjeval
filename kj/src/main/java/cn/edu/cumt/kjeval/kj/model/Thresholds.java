package cn.edu.cumt.kjeval.kj.model;

/**
 * 报警、断电、复电门限。断电门限为空表示该地点只报警不断电（如总回风巷）。
 * 复电条件为“低于复电浓度”（规程表 19 写作“&lt;1.0”）。
 *
 * @param alarm   报警门限（≥）
 * @param cut     断电门限（≥），可为 null
 * @param restore 复电门限（&lt;），可为 null
 * @param basis   依据条款
 */
public record Thresholds(double alarm, Double cut, Double restore, String basis) {
    public boolean cuts() {
        return cut != null;
    }
}
