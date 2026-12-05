package cn.edu.cumt.kjeval.kj.center;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.datasource.hw.DeviceSpec;
import cn.edu.cumt.kjeval.datasource.hw.HwConfig;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 安全监控设备台账与维护记录（中心站）。依据：
 * <ul>
 *   <li>《煤矿安全规程》(2025)第530条：设立安全监控设备调校、使用和管理台账，及时注销报废设备；</li>
 *   <li>第531条：载体催化甲烷传感器每半个月至少调校1次，激光甲烷传感器每半年至少1次，其他传感器按有关标准（AQ 1029—2019 第8.3.1条每月至少1次），其他安全监控设备每半年至少调校或测试1次；</li>
 *   <li>第532条：每天用便携仪与甲烷传感器对照，读数差大于允许误差时在8h内对2种设备调校完毕；</li>
 *   <li>AQ 1029-2019 第10.2.1条（账卡：设备台账、故障登记表、检修记录、巡检记录、传感器调校记录）、
 *       第8.3.5条（调校包括零点、显示值、报警点、断电点、复电点、控制逻辑）、第8.6条（备件不少于应配备数量的20%）、
 *       第8.7条（报废条件）。</li>
 * </ul>
 * 台账来自硬件配置（通信设备与台账设备），维护记录按行追加到 JSON Lines 文件，台账视图由二者计算得到。
 */
public final class DeviceLedger {
    /** 记录类型。 */
    public enum Kind {
        CALIBRATION("调校"), COMPARE("对照检查"), INSPECTION("巡检"), FAULT("故障登记"), REPAIR("检修"), STATE("状态变更");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /**
     * 一条维护记录。values：调校时为 zero（零点示值）、span（通标准气后的显示值）、gas（标准气浓度）、alarm/cut/restore（报警、断电、复电点）；
     * 对照检查时为 portable（便携仪读数）、sensor（传感器读数）、tolerance（允许误差）。
     */
    public record Entry(long id, String device, Kind kind, long time, String person, String content, Boolean pass,
                        Map<String, Double> values, String newState) {
    }

    /** 台账视图（一台设备一行）。 */
    public record View(String id, String name, int region, String target, String source, String category, String principle,
                       String vendor, String model, String serialNo, String safetyCert, String exMark, String location,
                       String installedOn, String keeper, String state, int periodDays, String periodBasis,
                       String lastCalibrated, String due, long hoursLeft, String level, String note, int openFaults,
                       int records, String endpoint) {
    }

    public static final Set<String> STATES = Set.of("在用", "备用", "检修", "报废");

    /** 备件统计（AQ 1029-2019 第8.6条：备用数量不少于应配备数量的 20%）。 */
    public record Spare(String category, int inUse, int spare, double ratio, boolean ok) {
    }
    private static final ZoneId ZONE = ZoneId.systemDefault();

    private record Item(String id, String name, int region, String target, String endpoint, DeviceSpec.Ledger ledger,
                        String source) {
    }

    private final Map<String, Item> items = new LinkedHashMap<>();
    private final List<Entry> entries = new ArrayList<>();
    private final Path log;
    private long nextId = 1;

    public DeviceLedger(HwConfig cfg, Path log) throws IOException {
        this.log = log;
        for (DeviceSpec d : cfg.devices()) {
            items.put(d.id(), new Item(d.id(), d.name(), d.region(), null, d.endpoint(), d.ledger(), "通信设备"));
        }
        for (HwConfig.Equipment q : cfg.equipment()) {
            items.put(q.id(), new Item(q.id(), q.name(), q.region(), q.target(), null, q.ledger(), "监控设备"));
        }
        if (log != null && Files.exists(log)) {
            for (String line : Files.readAllLines(log, StandardCharsets.UTF_8)) {
                if (!line.isBlank()) {
                    Entry e = Json.MAPPER.readValue(line, Entry.class);
                    entries.add(e);
                    nextId = Math.max(nextId, e.id() + 1);
                }
            }
        }
    }

    public synchronized boolean isEmpty() {
        return items.isEmpty();
    }

    /** 追加一条维护记录（校验必填项），写入日志文件。 */
    public synchronized Entry add(String device, Kind kind, long time, String person, String content, Boolean pass,
                                  Map<String, Double> values, String newState) throws IOException {
        if (!items.containsKey(device)) {
            throw new IllegalArgumentException("台账中没有设备 " + device);
        }
        if (person == null || person.isBlank()) {
            throw new IllegalArgumentException("必须填写记录人");
        }
        Map<String, Double> v = values == null ? Map.of() : Map.copyOf(values);
        switch (kind) {
            case CALIBRATION -> {
                if (pass == null || !v.containsKey("zero") || !v.containsKey("span") || !v.containsKey("gas")) {
                    throw new IllegalArgumentException("调校记录须填写零点示值、标准气浓度、通气后显示值和是否合格（AQ 1029 第8.3.5条）");
                }
            }
            case COMPARE -> {
                if (!v.containsKey("portable") || !v.containsKey("sensor") || !v.containsKey("tolerance")) {
                    throw new IllegalArgumentException("对照检查须填写便携仪读数、传感器读数和允许误差（规程第532条）");
                }
                pass = Math.abs(v.get("portable") - v.get("sensor")) <= v.get("tolerance");
            }
            case STATE -> {
                if (newState == null || !STATES.contains(newState)) {
                    throw new IllegalArgumentException("状态只能是 " + STATES);
                }
                if (newState.equals("报废") && (content == null || content.isBlank())) {
                    throw new IllegalArgumentException("报废须写明原因（AQ 1029 第8.7条：老化或超年限、修理费超过原价80%、失爆不能修复、"
                            + "灾害损坏无法修复、属于淘汰产品）");
                }
            }
            default -> {
            }
        }
        Entry e = new Entry(nextId++, device, kind, time, person.strip(), content == null ? "" : content.strip(), pass, v, newState);
        entries.add(e);
        if (log != null) {
            Files.createDirectories(log.toAbsolutePath().getParent());
            Files.writeString(log, Json.MAPPER.writeValueAsString(e) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
        return e;
    }

    public synchronized List<Entry> entries(String device) {
        return entries.stream().filter(e -> device == null || e.device().equals(device)).toList();
    }

    /** 调校周期（天）与依据：台账里填了就用填的，否则按检测原理取规程第531条的默认值。 */
    static Object[] period(DeviceSpec.Ledger l) {
        if (l != null && l.calibrationDays() != null) {
            return new Object[]{l.calibrationDays(), "台账设定"};
        }
        String p = l == null || l.principle() == null ? "" : l.principle();
        if (p.contains("载体催化")) {
            return new Object[]{15, "规程第531条：载体催化甲烷传感器每半个月至少调校1次"};
        }
        if (p.contains("激光")) {
            return new Object[]{180, "规程第531条：激光甲烷传感器每半年至少调校1次"};
        }
        String cat = l == null || l.category() == null ? "" : l.category();
        if (cat.contains("传感器")) {
            // 规程第531条：其他传感器“应当按照有关标准定期调校”，AQ 1029—2019 第8.3.1条：每月至少 1 次
            return new Object[]{30, "规程第531条“按照有关标准定期调校”；AQ 1029—2019 第8.3.1条：每月至少调校1次"};
        }
        return new Object[]{180, "规程第531条：其他安全监控设备每半年至少调校或测试1次"};
    }

    public synchronized List<View> views(long now) {
        List<View> out = new ArrayList<>();
        for (Item it : items.values()) {
            DeviceSpec.Ledger l = it.ledger();
            List<Entry> mine = entries(it.id());
            String state = l == null || l.state() == null ? "在用" : l.state();
            for (Entry e : mine) {
                if (e.kind() == Kind.STATE) {
                    state = e.newState();
                }
            }
            long lastCal = l == null || l.lastCalibrated() == null ? Long.MIN_VALUE
                    : LocalDate.parse(l.lastCalibrated()).atStartOfDay(ZONE).toInstant().toEpochMilli();
            for (Entry e : mine) {
                if (e.kind() == Kind.CALIBRATION && Boolean.TRUE.equals(e.pass())) {
                    lastCal = Math.max(lastCal, e.time());
                }
            }
            Object[] per = period(l);
            int days = (Integer) per[0];
            // 按日历日相加（跨夏令时切换也不会差一小时）
            long due = lastCal == Long.MIN_VALUE ? Long.MIN_VALUE
                    : Instant.ofEpochMilli(lastCal).atZone(ZONE).plusDays(days).toInstant().toEpochMilli();
            String note = "";
            // 规程第532条：对照超差后 8h 内须调校
            Entry badCompare = null;
            for (Entry e : mine) {
                if (e.kind() == Kind.COMPARE && Boolean.FALSE.equals(e.pass()) && e.time() > lastCal) {
                    badCompare = e;
                }
            }
            if (badCompare != null) {
                long d8 = badCompare.time() + 8 * 3_600_000L;
                if (due == Long.MIN_VALUE || d8 < due) {
                    due = d8;
                }
                note = "对照超差（便携仪 " + badCompare.values().get("portable") + "，传感器 " + badCompare.values().get("sensor")
                        + "）：规程第532条要求8h内调校";
            }
            int open = 0;
            for (Entry e : mine) {
                if (e.kind() == Kind.FAULT) {
                    open++;
                } else if (e.kind() == Kind.REPAIR && Boolean.TRUE.equals(e.pass())) {
                    open = 0;
                }
            }
            long hoursLeft = due == Long.MIN_VALUE ? Long.MIN_VALUE : Math.floorDiv(due - now, 3_600_000L);
            String level;
            if (state.equals("报废") || state.equals("备用")) {
                level = "停用";
            } else if (due == Long.MIN_VALUE) {
                level = "无调校记录";
            } else if (due < now) {
                level = "已超期";
            } else if (badCompare != null) {
                level = "8h内须调校";
            } else if (hoursLeft <= 72) {
                level = "即将到期";
            } else {
                level = "正常";
            }
            if (open > 0) {
                note = (note.isEmpty() ? "" : note + "；") + "未处理故障 " + open + " 条（故障期间须人工监测，规程第531条）";
            }
            out.add(new View(it.id(), it.name(), it.region(), it.target(), it.source(),
                    l == null ? "" : nz(l.category()), l == null ? "" : nz(l.principle()), l == null ? "" : nz(l.vendor()),
                    l == null ? "" : nz(l.model()), l == null ? "" : nz(l.serialNo()), l == null ? "" : nz(l.safetyCert()),
                    l == null ? "" : nz(l.exMark()), l == null ? "" : nz(l.location()), l == null ? "" : nz(l.installedOn()),
                    l == null ? "" : nz(l.keeper()), state, days, (String) per[1],
                    lastCal == Long.MIN_VALUE ? "" : date(lastCal), due == Long.MIN_VALUE ? "" : date(due), hoursLeft, level, note,
                    open, mine.size(), it.endpoint() == null ? "" : it.endpoint()));
        }
        return out;
    }

    /** 按设备类别统计在用与备用数量。 */
    public synchronized List<Spare> spares(long now) {
        Map<String, int[]> m = new LinkedHashMap<>();
        for (View v : views(now)) {
            if (v.category().isEmpty()) {
                continue;
            }
            int[] c = m.computeIfAbsent(v.category(), k -> new int[2]);
            if (v.state().equals("在用") || v.state().equals("检修")) {
                c[0]++;
            } else if (v.state().equals("备用")) {
                c[1]++;
            }
        }
        List<Spare> out = new ArrayList<>();
        m.forEach((k, c) -> {
            double r = c[0] == 0 ? 1 : (double) c[1] / c[0];
            out.add(new Spare(k, c[0], c[1], Math.round(r * 1000) / 1000.0, r >= 0.2 - 1e-9));
        });
        return out;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String date(long t) {
        return Instant.ofEpochMilli(t).atZone(ZONE).toLocalDateTime().withSecond(0).withNano(0).toString().replace('T', ' ');
    }
}
