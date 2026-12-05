package cn.edu.cumt.kjeval.kj.model;

import java.util.List;

/**
 * 井下区域（一个采掘工作面或巷道区域）及其监控分站。区域编号即所在网段第三段（18～36）。
 */
public record RegionConfig(int id, String name, String stationNo, List<PointConfig> points, List<RelayConfig> relays,
                           WindLock windLock) {
    public PointConfig point(String pid) {
        return points.stream().filter(p -> p.id().equals(pid)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("区域 " + id + " 没有测点 " + pid));
    }

    public int pointIndex(String pid) {
        for (int i = 0; i < points.size(); i++) {
            if (points.get(i).id().equals(pid)) {
                return i;
            }
        }
        return -1;
    }

    public int relayIndex(String rid) {
        for (int i = 0; i < relays.size(); i++) {
            if (relays.get(i).id().equals(rid)) {
                return i;
            }
        }
        return -1;
    }
}
