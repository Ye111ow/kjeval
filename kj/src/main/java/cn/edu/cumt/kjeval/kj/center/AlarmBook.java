package cn.edu.cumt.kjeval.kj.center;

import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.RelayConfig;
import cn.edu.cumt.kjeval.kj.protocol.Sample;
import cn.edu.cumt.kjeval.kj.protocol.Status;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 报警与异常台账。类型编码按安监总厅规划〔2016〕138 号附件表 5：
 * 001 超限报警、002 断电报警（断电器记录）、003 馈电异常、004 传感器断线、006 分站不通、008 超量程。
 * 一条记录从异常开始时生成，结束时写入结束时刻；模拟量记录异常期间的最大、最小、平均值。
 * <p>处置记录（《煤矿安全规程》(2025)第533条：报警、断电、馈电异常等信息出现时要及时处理，处理过程和结果记录备案）：
 * 值班人员录入异常原因、措施与录入人，对应 138 号文表 17 YCBJ 记录的第 12～15 字段（异常原因、措施、录入时间、录入人）。
 */
public final class AlarmBook {
    /** 馈电状态与断电器状态不一致持续多久判定为馈电异常。 */
    public static final long FEED_MISMATCH_MS = 3000;

    /** 一条报警/异常记录。 */
    public static final class Record {
        public final long id;
        public final int region;
        public final String target;
        public final String targetName;
        public final String code;
        public final String typeName;
        public final double alarmTh;
        public final double releaseTh;
        public final long start;
        public volatile long end;
        public volatile double current = Double.NaN;
        public volatile double max = Double.NEGATIVE_INFINITY;
        public volatile long maxAt;
        public volatile double min = Double.POSITIVE_INFINITY;
        public volatile long minAt;
        private double sum;
        private long count;
        public volatile boolean reported;
        /** 处置信息：异常原因、措施、录入人、录入时间（0 表示未处置）。 */
        public volatile String cause = "";
        public volatile String measure = "";
        public volatile String handler = "";
        public volatile long handledAt;
        /** 处置信息是否已经写入上传文件（录入后在下一个 YCBJ 文件中补报一次）。 */
        public volatile boolean handlingReported = true;

        Record(long id, int region, String target, String targetName, String code, String typeName, double alarmTh,
               double releaseTh, long start) {
            this.id = id;
            this.region = region;
            this.target = target;
            this.targetName = targetName;
            this.code = code;
            this.typeName = typeName;
            this.alarmTh = alarmTh;
            this.releaseTh = releaseTh;
            this.start = start;
        }

        synchronized void observe(double v, long t) {
            if (Double.isNaN(v)) {
                return;
            }
            current = v;
            if (v > max) {
                max = v;
                maxAt = t;
            }
            if (v < min) {
                min = v;
                minAt = t;
            }
            sum += v;
            count++;
        }

        public synchronized double avg() {
            return count == 0 ? Double.NaN : sum / count;
        }

        public boolean open() {
            return end == 0;
        }

        public boolean handled() {
            return handledAt > 0;
        }
    }

    private final MineConfig mine;
    private final AtomicLong ids = new AtomicLong();
    private final List<Record> records = new CopyOnWriteArrayList<>();
    private final Map<String, Record> open = new ConcurrentHashMap<>();
    private final Map<String, Long> feedMismatchSince = new ConcurrentHashMap<>();

    public AlarmBook(MineConfig mine) {
        this.mine = mine;
    }

    /** 台账在内存中最多保留的记录数；超出时移除最早的、已结束且已上报（含处置补报）的记录。 */
    static final int LIMIT = 5000;

    private void trim() {
        if (records.size() <= LIMIT) {
            return;
        }
        for (Record r : records) {
            if (records.size() <= LIMIT) {
                return;
            }
            if (!r.open() && r.reported && r.handlingReported) {
                records.remove(r);
            }
        }
    }

    public List<Record> all() {
        return new ArrayList<>(records);
    }

    private void set(String key, boolean active, int region, String target, String name, String code, String typeName,
                     double alarmTh, double releaseTh, double value, long t, Events events) {
        Record r = open.get(key);
        if (active && r == null) {
            r = new Record(ids.incrementAndGet(), region, target, name, code, typeName, alarmTh, releaseTh, t);
            r.observe(value, t);
            open.put(key, r);
            records.add(r);
            trim();
            events.add("报警", region, name + " " + typeName + "开始" + (Double.isNaN(value) ? "" : "，当前值 " + fmt(value)));
        } else if (active) {
            r.observe(value, t);
        } else if (r != null) {
            r.end = t;
            open.remove(key);
            events.add("报警", region, name + " " + typeName + "结束");
        }
    }

    /**
     * 导入对端主机复制来的记录（备机接管时调用），保留编号、起止时刻、期间最大值与处置信息。
     * 已结束的记录视为对端已经上报过；未结束的记录登记为进行中，之后由本机的采样继续更新并在恢复时写入结束时刻。
     *
     * @return 导入条数
     */
    public synchronized int importRecords(JsonNode items) {
        int n = 0;
        for (JsonNode x : items) {
            long id = x.path("id").asLong();
            if (records.stream().anyMatch(r -> r.id == id)) {
                continue;
            }
            Record r = new Record(id, x.path("region").asInt(), x.path("target").asText(), x.path("name").asText(),
                    x.path("code").asText(), x.path("type").asText(), x.path("alarmTh").asDouble(Double.NaN),
                    x.path("releaseTh").asDouble(Double.NaN), x.path("start").asLong());
            r.end = x.path("end").asLong();
            double max = x.path("max").asDouble(Double.NaN);
            if (!Double.isNaN(max)) {
                r.observe(max, r.start);
            }
            r.current = x.path("current").asDouble(Double.NaN);
            r.cause = x.path("cause").asText("");
            r.measure = x.path("measure").asText("");
            r.handler = x.path("handler").asText("");
            r.handledAt = x.path("handledAt").asLong();
            r.reported = true;
            r.handlingReported = true;
            records.add(r);
            if (r.open()) {
                open.put(r.region + ":" + r.target + ":" + r.code, r);
            }
            ids.accumulateAndGet(id, Math::max);
            n++;
        }
        return n;
    }

    /** 记录编号从 atLeast 之后继续（中心站重启后接着历史库里的最大编号，避免新记录覆盖旧记录）。 */
    public void seedIds(long atLeast) {
        ids.accumulateAndGet(atLeast, Math::max);
    }

    /**
     * 录入处置信息。可在异常持续期间或结束后录入，可多次修改（以最后一次为准）。
     *
     * @return 被处置的记录
     */
    public Record handle(long id, String cause, String measure, String handler, long now, Events events) {
        Record r = records.stream().filter(x -> x.id == id).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("没有编号为 " + id + " 的报警记录"));
        if (cause == null || cause.isBlank() || measure == null || measure.isBlank() || handler == null || handler.isBlank()) {
            throw new IllegalArgumentException("异常原因、措施和录入人都必须填写");
        }
        r.cause = cause.strip();
        r.measure = measure.strip();
        r.handler = handler.strip();
        r.handledAt = now;
        r.handlingReported = false;
        events.add("处置", r.region, r.targetName + " " + r.typeName + "：原因“" + r.cause + "”，措施“" + r.measure + "”，录入人 "
                + r.handler + "，距异常开始 " + (now - r.start) / 1000 + "s");
        return r;
    }

    /** 根据一次实时采样更新各类记录。 */
    public void onSample(int region, Sample s, long now, Events events) {
        RegionConfig rc = mine.region(region);
        for (int i = 0; i < rc.points().size() && i < s.values().length; i++) {
            PointConfig p = rc.points().get(i);
            int st = s.status()[i] & 0xFF;
            double v = s.values()[i];
            String base = region + ":" + p.id();
            double alarmTh = p.thresholds() == null ? Double.NaN : p.thresholds().alarm();
            double rel = p.thresholds() == null || p.thresholds().restore() == null ? alarmTh : p.thresholds().restore();
            set(base + ":001", (st & Status.ALARM) != 0, region, p.id(), p.name(), "001", "超限报警", alarmTh, rel, v, now, events);
            boolean overRange = (st & Status.OVER_RANGE) != 0;
            set(base + ":008", overRange, region, p.id(), p.name(), "008", "超量程", Double.NaN, Double.NaN, v, now, events);
            set(base + ":004", (st & Status.SENSOR_FAULT) != 0 && !overRange, region, p.id(), p.name(), "004", "传感器断线",
                    Double.NaN, Double.NaN, Double.NaN, now, events);
        }
        for (int k = 0; k < rc.relays().size() && k < s.relays().length; k++) {
            RelayConfig r = rc.relays().get(k);
            int b = s.relays()[k] & 0xFF;
            boolean power = (b & Status.RELAY_POWER) != 0;
            boolean feed = (b & Status.RELAY_FEED) != 0;
            String base = region + ":" + r.id();
            set(base + ":002", !power, region, r.id(), r.name(), "002", "断电", Double.NaN, Double.NaN, Double.NaN, now, events);
            if (power != feed) {
                feedMismatchSince.putIfAbsent(base, now);
            } else {
                feedMismatchSince.remove(base);
            }
            Long since = feedMismatchSince.get(base);
            set(base + ":003", since != null && now - since >= FEED_MISMATCH_MS, region, r.id(), r.name() + "馈电",
                    "003", "馈电异常", Double.NaN, Double.NaN, Double.NaN, now, events);
        }
    }

    /** 分站通信状态变化。 */
    public void onStation(int region, boolean online, long now, Events events) {
        RegionConfig rc = mine.region(region);
        set(region + ":ST:006", !online, region, "ST", "分站" + rc.stationNo() + "（" + rc.name() + "）", "006", "分站不通",
                Double.NaN, Double.NaN, Double.NaN, now, events);
    }

    static String fmt(double v) {
        return String.format("%.2f", v);
    }
}
