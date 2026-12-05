package cn.edu.cumt.kjeval.eval.harness;

import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.SensorKind;

/**
 * 测评剖面：测评项作用在哪个区域、哪个测点、哪台断电器上。由矿井配置推导，换一个矿井配置无需改代码：
 * <ul>
 *   <li>主测区域与主测点：带故障闭锁、关联断电器、断电浓度最高的甲烷测点（演示矿井中为回风隅角 T0）；</li>
 *   <li>巡检测点：同一区域中另一个甲烷测点（没有时用主测点）；</li>
 *   <li>主测断电器：主测点关联的第一台断电器；</li>
 *   <li>风电闭锁区域：第一个配置了风电闭锁的区域（没有时为 -1，相关测评项不适用）。</li>
 * </ul>
 */
public record EvalProfile(int face, String corner, String faceCh4, String relay, int heading) {
    public static EvalProfile derive(MineConfig mine) {
        RegionConfig best = null;
        PointConfig corner = null;
        for (RegionConfig r : mine.regions()) {
            for (PointConfig p : r.points()) {
                if (p.kind() == SensorKind.METHANE && p.faultLock() && !p.cutRelays().isEmpty() && p.thresholds() != null
                        && p.thresholds().cuts() && (corner == null || p.thresholds().cut() > corner.thresholds().cut())) {
                    best = r;
                    corner = p;
                }
            }
        }
        if (best == null) {
            throw new IllegalArgumentException("矿井配置中没有带故障闭锁和关联断电器的甲烷测点，无法测评");
        }
        final String cornerId = corner.id();
        String other = best.points().stream().filter(p -> p.kind() == SensorKind.METHANE && !p.id().equals(cornerId))
                .map(PointConfig::id).findFirst().orElse(cornerId);
        int heading = mine.regions().stream().filter(r -> r.windLock() != null).mapToInt(RegionConfig::id).findFirst().orElse(-1);
        return new EvalProfile(best.id(), cornerId, other, corner.cutRelays().get(0), heading);
    }
}
