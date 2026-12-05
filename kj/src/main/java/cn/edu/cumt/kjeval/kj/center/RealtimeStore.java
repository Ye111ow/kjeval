package cn.edu.cumt.kjeval.kj.center;

import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.protocol.Sample;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;

/**
 * 中心站实时库：每个分站的最新采样、按序号保存的历史采样（含续传补入的数据）、链路状态。
 */
public final class RealtimeStore {
    private static final int HISTORY_LIMIT = 4 * 3600;

    /** 一个分站的链路状态。 */
    public static final class StationState {
        public final int region;
        public volatile boolean online;
        public volatile long since = System.currentTimeMillis();
        public volatile long lastSeq;
        public volatile long lastReplyAt;
        public volatile long polls;
        public volatile long failures;
        public volatile long resynced;
        /** 校验失败而丢弃的应答帧数。 */
        public volatile long badFrames;
        /** 建立链路（含重连）的次数。 */
        public volatile long connects;
        public volatile Sample latest;
        public volatile long latestReceivedAt;
        /** 最近一次对时：对时前测得的偏差（分站−中心站）、对时后的残差、往返时延、对时时刻。 */
        public volatile long clockOffsetMs;
        public volatile long clockResidualMs;
        public volatile long clockRttMs;
        public volatile long clockSyncedAt;

        StationState(int region) {
            this.region = region;
        }
    }

    private final Map<Integer, StationState> states = new ConcurrentHashMap<>();
    private final Map<Integer, NavigableMap<Long, Sample>> history = new ConcurrentHashMap<>();
    private final Map<Integer, Long> duplicates = new ConcurrentHashMap<>();

    public RealtimeStore(MineConfig mine) {
        for (RegionConfig r : mine.regions()) {
            states.put(r.id(), new StationState(r.id()));
            history.put(r.id(), new ConcurrentSkipListMap<>());
            duplicates.put(r.id(), 0L);
        }
    }

    public StationState state(int region) {
        return states.get(region);
    }

    public List<StationState> states() {
        return new ArrayList<>(states.values());
    }

    /** 写入一条采样，返回是否为新数据（重复序号不重复计入）。 */
    public boolean put(int region, Sample s) {
        NavigableMap<Long, Sample> h = history.get(region);
        if (h.putIfAbsent(s.seq(), s) != null) {
            duplicates.merge(region, 1L, Long::sum);
            return false;
        }
        while (h.size() > HISTORY_LIMIT) {
            h.pollFirstEntry();
        }
        return true;
    }

    public NavigableMap<Long, Sample> history(int region) {
        return history.get(region);
    }

    public long duplicates(int region) {
        return duplicates.get(region);
    }
}
