package cn.edu.cumt.kjeval.kj.center;

import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.RemoteRule;
import cn.edu.cumt.kjeval.kj.model.WindLock;
import cn.edu.cumt.kjeval.kj.protocol.Sample;
import cn.edu.cumt.kjeval.kj.protocol.Status;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 中心站控制逻辑：每收到一条实时采样就更新报警台账，执行异地断电规则（AQ 6201—2019 第3.47条“异地控制”）；
 * 缺陷配置 noLocalControl 下还要代替分站做集中控制（用来演示“断网后不能断电”的问题）。
 * 同一断电器的命令只在状态变化时下发一次。
 */
final class ControlEngine {
    /** 把断电或复电命令交给对应分站链路，链路不存在时返回 false。 */
    interface Commander {
        boolean send(int region, int relayIndex, boolean cut);
    }

    private final MineConfig mine;
    private final AlarmBook alarms;
    private final Events events;
    private final Commander commander;
    private final Map<String, Boolean> commanded = new ConcurrentHashMap<>();

    ControlEngine(MineConfig mine, AlarmBook alarms, Events events, Commander commander) {
        this.mine = mine;
        this.alarms = alarms;
        this.events = events;
        this.commander = commander;
    }

    void onSample(RegionConfig region, Sample s, long now) {
        alarms.onSample(region.id(), s, now, events);
        for (RemoteRule rule : mine.remoteRules()) {
            if (rule.sensorRegion() != region.id()) {
                continue;
            }
            int pi = region.pointIndex(rule.sensorPoint());
            PointConfig p = region.points().get(pi);
            float v = s.values()[pi];
            boolean valid = (s.status()[pi] & Status.SENSOR_FAULT) == 0;
            if (valid && v >= p.thresholds().cut()) {
                command(rule.relayRegion(), rule.relayId(), true, "异地断电规则" + rule.id() + "：" + p.name() + " " + v
                        + " ≥ " + p.thresholds().cut());
            } else if (valid && v < p.thresholds().restore()) {
                command(rule.relayRegion(), rule.relayId(), false, "异地断电规则" + rule.id() + "解除");
            }
        }
        if (mine.defects().noLocalControl()) {
            centralControl(region, s);
        }
    }

    /** 缺陷配置：分站不做就地控制时，由中心站根据实时数据下发断电命令（断网时无法执行）。 */
    private void centralControl(RegionConfig region, Sample s) {
        Map<String, Boolean> want = new HashMap<>();
        for (int i = 0; i < region.points().size(); i++) {
            PointConfig p = region.points().get(i);
            boolean valid = (s.status()[i] & Status.SENSOR_FAULT) == 0;
            for (String rid : p.cutRelays()) {
                if ((p.faultLock() && !valid) || (valid && p.thresholds() != null && p.thresholds().cuts()
                        && s.values()[i] >= p.thresholds().cut())) {
                    want.put(rid, true);
                } else {
                    want.putIfAbsent(rid, false);
                }
            }
        }
        WindLock w = region.windLock();
        if (w != null && s.values()[region.pointIndex(w.fanPoint())] < 0.5) {
            w.cutRelays().forEach(r -> want.put(r, true));
        }
        want.forEach((rid, cut) -> command(region.id(), rid, cut, "中心站集中控制"));
    }

    private void command(int regionId, String relayId, boolean cut, String why) {
        String key = regionId + ":" + relayId;
        Boolean prev = commanded.put(key, cut);
        if (prev != null && prev == cut) {
            return;
        }
        if (prev == null && !cut) {
            return;
        }
        if (commander.send(regionId, mine.region(regionId).relayIndex(relayId), cut)) {
            events.add("控制", regionId, "下发" + (cut ? "断电" : "复电") + "命令 " + relayId + "（" + why + "）");
        }
    }
}
