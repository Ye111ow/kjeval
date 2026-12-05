package cn.edu.cumt.kjeval.proxy;

import java.util.ArrayList;
import java.util.List;

/** 一次运行中要注入的全部故障，外加随机抖动使用的种子。 */
public final class FaultPlan {
    private final List<FaultEvent> events;
    private final long seed;

    public FaultPlan(List<FaultEvent> events, long seed) {
        this.events = List.copyOf(events);
        this.seed = seed;
    }

    public static FaultPlan none() {
        return new FaultPlan(List.of(), 0);
    }

    public List<FaultEvent> events() {
        return events;
    }

    public long seed() {
        return seed;
    }

    public List<FaultEvent> messageEvents(int connId, Direction dir, int messageIndex) {
        List<FaultEvent> out = new ArrayList<>();
        for (FaultEvent e : events) {
            if (e.type().messageTriggered() && e.appliesTo(connId) && e.direction() == dir
                    && e.message() == messageIndex) {
                out.add(e);
            }
        }
        return out;
    }

    public List<FaultEvent> timedEvents(int connId) {
        List<FaultEvent> out = new ArrayList<>();
        for (FaultEvent e : events) {
            if (e.type().timeTriggered() && e.appliesTo(connId)) {
                out.add(e);
            }
        }
        return out;
    }

    public List<FaultEvent> wideEvents(int connId, Direction dir) {
        List<FaultEvent> out = new ArrayList<>();
        for (FaultEvent e : events) {
            if (e.type().connectionWide() && e.appliesTo(connId) && e.direction() == dir) {
                out.add(e);
            }
        }
        return out;
    }
}
