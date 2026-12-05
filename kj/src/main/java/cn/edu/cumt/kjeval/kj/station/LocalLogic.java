package cn.edu.cumt.kjeval.kj.station;

import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.RelayConfig;
import cn.edu.cumt.kjeval.kj.model.WindLock;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 分站就地控制逻辑（不含任何 I/O，便于单元测试）。每个断电器维护一个“断电原因集合”：
 * 甲烷超限（表19 断电浓度）、传感器故障闭锁、局扇停风（风电闭锁）各是一种原因，集合非空就断电，全部解除才复电；
 * 超限原因只在浓度低于复电浓度时移除，介于断电与复电浓度之间保持原状。
 * 风电闭锁按 AQ 6201—2019 第5.5.2.2条：局扇停转且甲烷 &gt;3.0% 时闭锁局扇，甲烷 &lt;1.5% 自动解锁。
 */
public final class LocalLogic {
    private final RegionConfig region;
    private final List<Set<String>> reasons = new ArrayList<>();
    private volatile boolean fanLocked;

    public LocalLogic(RegionConfig region) {
        this.region = region;
        for (int i = 0; i < region.relays().size(); i++) {
            reasons.add(ConcurrentHashMap.newKeySet());
        }
    }

    /** 按当前测点值与有效性更新各断电器的断电原因和局扇闭锁状态。 */
    public void evaluate(float[] values, boolean[] valid) {
        for (int i = 0; i < region.points().size(); i++) {
            PointConfig p = region.points().get(i);
            if (p.thresholds() != null && p.thresholds().cuts()) {
                String key = "超限:" + p.id();
                for (String rid : p.cutRelays()) {
                    Set<String> r = reasons.get(region.relayIndex(rid));
                    if (valid[i] && values[i] >= p.thresholds().cut()) {
                        r.add(key);
                    } else if (valid[i] && values[i] < p.thresholds().restore()) {
                        r.remove(key);
                    }
                }
            }
            if (p.faultLock()) {
                String key = "故障闭锁:" + p.id();
                for (String rid : p.cutRelays()) {
                    Set<String> r = reasons.get(region.relayIndex(rid));
                    if (!valid[i]) {
                        r.add(key);
                    } else {
                        r.remove(key);
                    }
                }
            }
        }
        WindLock w = region.windLock();
        if (w != null) {
            int fi = region.pointIndex(w.fanPoint());
            int mi = region.pointIndex(w.methanePoint());
            boolean fanOn = valid[fi] && values[fi] >= 0.5;
            for (String rid : w.cutRelays()) {
                Set<String> r = reasons.get(region.relayIndex(rid));
                if (!fanOn) {
                    r.add("风电闭锁:局扇停");
                } else {
                    r.remove("风电闭锁:局扇停");
                }
            }
            if (!fanOn && valid[mi] && values[mi] > WindLock.LOCK_ABOVE) {
                fanLocked = true;
            }
            if (fanLocked && valid[mi] && values[mi] < WindLock.UNLOCK_BELOW) {
                fanLocked = false;
            }
        }
    }

    /** 断电器 k 应否供电：没有就地断电原因、没有中心站断电命令；局扇控制断电器还须未被闭锁。 */
    public boolean wantPower(int k, boolean remoteCut) {
        RelayConfig rc = region.relays().get(k);
        boolean want = reasons.get(k).isEmpty() && !remoteCut;
        return rc.fanRelay() ? want && !fanLocked : want;
    }

    /** 断电器 k 当前的断电原因（副本）。 */
    public Set<String> reasons(int k) {
        return new LinkedHashSet<>(reasons.get(k));
    }

    public boolean fanLocked() {
        return fanLocked;
    }
}
