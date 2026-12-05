package cn.edu.cumt.kjeval.kj.upload;

import cn.edu.cumt.kjeval.kj.center.AlarmBook;
import cn.edu.cumt.kjeval.kj.center.RealtimeStore;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.RelayConfig;
import cn.edu.cumt.kjeval.kj.model.SensorKind;
import cn.edu.cumt.kjeval.kj.protocol.Sample;
import cn.edu.cumt.kjeval.kj.protocol.Status;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 联网上传文件生成，格式依据《煤矿安全生产在线监测联网备查系统 数据采集标准—安全监测监控系统（试行）》
 * （安监总厅规划〔2016〕138 号附件）：
 * <ul>
 *   <li>文本文件，ANSI 编码，汉字 GBK；字段用“;”分隔，每条记录以“～”结束，文件以“||”结束；</li>
 *   <li>文件名：单位编码_类型_yyyyMMddHHmmss.TXT；</li>
 *   <li>测点编号：矿井编码(20) + 系统编码(01) + 数值类型(MN/KG/DT) + 传感器类型(4) + 原系统测点号；</li>
 *   <li>CDDY 测点定义（启动或配置变化时）、SSSJ 实时数据、KGBH 开关量变化、YCBJ 报警异常、WFSJ 五分钟数据。</li>
 * </ul>
 * 生成周期：标准 4.2 节规定实时、报警文件不大于 30s，4.4 节又规定实时与报警数据不高于 10s，本实现取 10s，同时满足两处要求。
 */
public final class UploadWriter {
    public static final Charset GBK = Charset.forName("GBK");
    public static final String SYS = "01";
    private static final DateTimeFormatter NAME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final MineConfig mine;
    private final Path dir;
    private final Map<String, Integer> lastSwitch = new HashMap<>();
    private final List<String> switchChanges = new ArrayList<>();

    public UploadWriter(MineConfig mine) throws IOException {
        this.mine = mine;
        this.dir = Path.of(mine.uploadDir(), mine.mineCode());
        Files.createDirectories(dir);
    }

    public Path dir() {
        return dir;
    }

    static String time(long millis) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault()).format(TIME);
    }

    public String pointCode(RegionConfig r, PointConfig p) {
        return mine.mineCode() + SYS + p.kind().valueType() + p.kind().typeCode() + r.stationNo() + p.id();
    }

    public String relayCode(RegionConfig r, RelayConfig k) {
        return mine.mineCode() + SYS + "KG" + "1009" + r.stationNo() + k.id();
    }

    public String feedCode(RegionConfig r, RelayConfig k) {
        return mine.mineCode() + SYS + "KG" + "1011" + r.stationNo() + "F" + k.id();
    }

    public String stationCode(RegionConfig r) {
        return mine.mineCode() + SYS + "DT" + "4001" + r.stationNo();
    }

    /** 测点定义文件。 */
    public Path writeCddy(long now) throws IOException {
        List<String> rec = new ArrayList<>();
        int kg = 0;
        int mn = 0;
        int dt = 0;
        for (RegionConfig r : mine.regions()) {
            for (PointConfig p : r.points()) {
                if (p.kind().analog()) {
                    mn++;
                    String rel = "";
                    if (!p.cutRelays().isEmpty()) {
                        List<String> parts = new ArrayList<>();
                        for (String rid : p.cutRelays()) {
                            RelayConfig k = r.relays().get(r.relayIndex(rid));
                            parts.add("D-" + relayCode(r, k) + "-" + clean(r.name()) + ":K-" + feedCode(r, k));
                        }
                        rel = String.join("◇", parts);
                    }
                    var t = p.thresholds();
                    rec.add(String.join(";", pointCode(r, p), r.stationNo(), clean(p.name()), clean(r.name()), "",
                            p.kind().unit(), num(p.kind().high()), num(p.kind().low()),
                            t == null ? "" : num(t.alarm()), t == null ? "" : num(t.restore() == null ? t.alarm() : t.restore()),
                            "", "",
                            t == null || t.cut() == null ? "" : num(t.cut()), t == null || t.restore() == null ? "" : num(t.restore()),
                            "", "", rel));
                } else {
                    kg++;
                    String on = p.kind() == SensorKind.FAN ? "运行" : p.kind() == SensorKind.SHEARER_DIR ? "向左" : "开";
                    String off = p.kind() == SensorKind.FAN ? "停止" : p.kind() == SensorKind.SHEARER_DIR ? "向右" : "停";
                    rec.add(String.join(";", pointCode(r, p), r.stationNo(), clean(p.name()), clean(r.name()), "",
                            on, off, p.kind() == SensorKind.FAN ? "0" : "", p.kind() == SensorKind.FAN ? "1" : "",
                            p.kind() == SensorKind.FAN ? "0" : "", p.kind() == SensorKind.FAN ? "1" : "", ""));
                }
            }
            for (RelayConfig k : r.relays()) {
                kg += 2;
                rec.add(String.join(";", relayCode(r, k), r.stationNo(), clean(k.name()), clean(r.name()), "",
                        "复电", "断电", "0", "1", "0", "1", "K-" + feedCode(r, k)));
                rec.add(String.join(";", feedCode(r, k), r.stationNo(), clean(k.name()) + "馈电", clean(r.name()), "",
                        "有电", "无电", "", "", "", "", ""));
            }
            dt++;
            rec.add(String.join(";", stationCode(r), r.stationNo(), "分站" + r.stationNo(), clean(r.name()), "",
                    "0:运行+1:分站不通", "1", "0", "", "", ""));
        }
        String head = String.join(";", mine.systemModel(), "煤矿安全监控系统", "KJEval仿真", time(now),
                String.valueOf(kg), String.valueOf(mn), String.valueOf(dt), "0", "0", "0", "", "");
        return write("CDDY", now, head, rec);
    }

    /** 实时数据文件。 */
    public Path writeSssj(long now, RealtimeStore store) throws IOException {
        List<String> rec = new ArrayList<>();
        for (RegionConfig r : mine.regions()) {
            RealtimeStore.StationState st = store.state(r.id());
            Sample s = st.latest;
            boolean stationFault = !st.online;
            for (int i = 0; i < r.points().size(); i++) {
                PointConfig p = r.points().get(i);
                int status = s == null ? Status.STATION_FAULT : s.status()[i] & 0xFF;
                if (stationFault) {
                    status |= Status.STATION_FAULT;
                }
                String v = s == null || Float.isNaN(s.values()[i]) ? "" : p.kind().analog()
                        ? String.format("%.2f", s.values()[i]) : String.valueOf(s.values()[i] >= 0.5 ? 1 : 0);
                rec.add(String.join(";", pointCode(r, p), v, String.valueOf(status)));
                if (!p.kind().analog() && s != null) {
                    trackSwitch(pointCode(r, p), s.values()[i] >= 0.5 ? 1 : 0, s.time());
                }
            }
            for (int k = 0; k < r.relays().size(); k++) {
                RelayConfig rc = r.relays().get(k);
                int b = s == null ? 0 : s.relays()[k] & 0xFF;
                int power = (b & Status.RELAY_POWER) != 0 ? 1 : 0;
                int feed = (b & Status.RELAY_FEED) != 0 ? 1 : 0;
                rec.add(String.join(";", relayCode(r, rc), String.valueOf(power), power == 0 ? String.valueOf(Status.CUT) : "0"));
                rec.add(String.join(";", feedCode(r, rc), String.valueOf(feed), "0"));
                if (s != null) {
                    trackSwitch(relayCode(r, rc), power, s.time());
                    trackSwitch(feedCode(r, rc), feed, s.time());
                }
            }
            rec.add(String.join(";", stationCode(r), st.online ? "0" : "1", st.online ? "0" : String.valueOf(Status.STATION_FAULT)));
        }
        return write("SSSJ", now, time(now) + ";" + rec.size(), rec);
    }

    private void trackSwitch(String code, int v, long t) {
        Integer old = lastSwitch.put(code, v);
        if (old != null && old != v) {
            switchChanges.add(String.join(";", code, String.valueOf(v), time(t)));
        }
    }

    /** 开关量变化文件，周期内有变化时生成。 */
    public Path writeKgbh(long now) throws IOException {
        if (switchChanges.isEmpty()) {
            return null;
        }
        List<String> rec = new ArrayList<>(switchChanges);
        switchChanges.clear();
        return write("KGBH", now, time(now) + ";" + rec.size() + ";;", rec);
    }

    /** 报警/异常文件：未结束的记录结束时刻填 X；已结束的记录只出现一次。没有记录时只写首行。 */
    public Path writeYcbj(long now, AlarmBook book) throws IOException {
        List<String> rec = new ArrayList<>();
        for (AlarmBook.Record r : book.all()) {
            // 已结束且已上报的记录不再出现；事后录入了处置信息的，在下一个文件中补报一次
            if (!r.open() && r.reported && r.handlingReported) {
                continue;
            }
            RegionConfig rc = mine.region(r.region);
            String code = codeOf(rc, r.target, r.code);
            boolean analog = "001".equals(r.code) || "008".equals(r.code);
            List<String> f = new ArrayList<>(List.of(code, r.code, Double.isNaN(r.current) ? "" : num(r.current),
                    Double.isNaN(r.alarmTh) ? "" : num(r.alarmTh), Double.isNaN(r.releaseTh) ? "" : num(r.releaseTh),
                    time(r.start), r.open() ? "X" : time(r.end)));
            if (analog && r.max != Double.NEGATIVE_INFINITY) {
                f.addAll(List.of(num(r.max), time(r.maxAt), time(r.minAt), num(r.avg()), num(r.min)));
            } else {
                f.addAll(List.of("", "", "", "", ""));
            }
            if (r.handled()) {
                f.addAll(List.of(text(r.cause), text(r.measure), time(r.handledAt), text(r.handler)));
            } else {
                f.addAll(List.of("", "", "", ""));
            }
            rec.add(String.join(";", f));
            if (!r.open()) {
                r.reported = true;
            }
            if (r.handled()) {
                r.handlingReported = true;
            }
        }
        return write("YCBJ", now, time(now) + ";" + rec.size() + ";;", rec);
    }

    /** 人工录入的文字中不能出现字段分隔符和结束符，替换为全角或空格。 */
    static String text(String s) {
        return s == null ? "" : s.replace(";", "；").replace("～", "~").replace("||", "|").replaceAll("[\\r\\n]+", " ");
    }

    private String codeOf(RegionConfig rc, String target, String type) {
        if ("ST".equals(target)) {
            return stationCode(rc);
        }
        int pi = rc.pointIndex(target);
        if (pi >= 0) {
            return pointCode(rc, rc.points().get(pi));
        }
        RelayConfig k = rc.relays().get(rc.relayIndex(target));
        return "003".equals(type) ? feedCode(rc, k) : relayCode(rc, k);
    }

    /** 五分钟数据：模拟量的平均值、最大值及时刻、最小值及时刻。 */
    public Path writeWfsj(long from, long to, RealtimeStore store) throws IOException {
        List<String> rec = new ArrayList<>();
        for (RegionConfig r : mine.regions()) {
            for (int i = 0; i < r.points().size(); i++) {
                PointConfig p = r.points().get(i);
                if (!p.kind().analog()) {
                    continue;
                }
                double sum = 0;
                int n = 0;
                double max = Double.NEGATIVE_INFINITY;
                double min = Double.POSITIVE_INFINITY;
                long maxAt = 0;
                long minAt = 0;
                for (Sample s : store.history(r.id()).values()) {
                    if (s.time() < from || s.time() >= to || i >= s.values().length || Float.isNaN(s.values()[i])) {
                        continue;
                    }
                    double v = s.values()[i];
                    sum += v;
                    n++;
                    if (v > max) {
                        max = v;
                        maxAt = s.time();
                    }
                    if (v < min) {
                        min = v;
                        minAt = s.time();
                    }
                }
                if (n > 0) {
                    rec.add(String.join(";", pointCode(r, p), num(sum / n), num(max), time(maxAt), num(min), time(minAt)));
                }
            }
        }
        return write("WFSJ", to, time(to) + ";" + rec.size() + ";;", rec);
    }

    private Path write(String type, long now, String head, List<String> records) throws IOException {
        StringBuilder sb = new StringBuilder(head).append("～");
        for (String r : records) {
            sb.append(r).append("～");
        }
        sb.append("||");
        String name = mine.mineCode() + "_" + type + "_" + LocalDateTime.ofInstant(Instant.ofEpochMilli(now),
                ZoneId.systemDefault()).format(NAME) + ".TXT";
        Path tmp = dir.resolve(name + ".tmp");
        Path dest = dir.resolve(name);
        Files.write(tmp, sb.toString().getBytes(GBK));
        Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        return dest;
    }

    /** 字段中不得出现回车、分号、“||”、“～”、“：”、“◇”和空格（138 号文 4.2.1）。 */
    static String clean(String s) {
        return s.replaceAll("[\\r\\n;～：◇ ]", "").replace("||", "");
    }

    static String num(double v) {
        return String.format("%.2f", v);
    }
}
