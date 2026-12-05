package cn.edu.cumt.kjeval.kj.center;

import cn.edu.cumt.kjeval.common.Log;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/** 中心站运行事件记录（界面事件栏与测评时间线使用），最多保留 5000 条。 */
public final class Events {
    private static final int LIMIT = 5000;

    /** 一条事件。 */
    public record Event(long id, long t, String kind, int region, String text) {
    }

    private final AtomicLong ids = new AtomicLong();
    private final List<Event> list = new CopyOnWriteArrayList<>();

    public void add(String kind, int region, String text) {
        Event e = new Event(ids.incrementAndGet(), System.currentTimeMillis(), kind, region, text);
        list.add(e);
        if (list.size() > LIMIT) {
            list.remove(0);
        }
        Log.info("[" + kind + "]" + (region > 0 ? " 区域" + region : "") + " " + text);
    }

    public List<Event> since(long id) {
        return list.stream().filter(e -> e.id() > id).toList();
    }
}
