package cn.edu.cumt.kjeval.eval.harness;

import cn.edu.cumt.kjeval.kj.model.MineConfig;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 联网上传文件合规检查（安监总厅规划〔2016〕138 号附件）。
 * 可以检查本平台仿真中心站生成的文件，也可以检查真实监控系统生成的文件（非侵入式测评）。
 */
public final class UploadValidator {
    private static final Pattern NAME = Pattern.compile("^(\\w{20})_(CDDY|SSSJ|KGBH|LJSJ|WFSJ|YCBJ)_(\\d{14})\\.TXT$");
    private static final Pattern CODE = Pattern.compile("^\\w{20}\\d{2}(MN|KG|LJ|DT)\\d{4}\\w+$");
    private static final Pattern TIME = Pattern.compile("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}$");
    private static final Map<String, Integer> ANALOG_FIELDS = Map.of("MN", 17, "KG", 12, "DT", 11, "LJ", 5);

    /** 某一类文件的生成间隔统计（秒）。 */
    public record TypeStats(String type, int files, long minGap, double avgGap, long maxGap) {
    }

    /**
     * 检查结果。
     *
     * @param ycbjAlarms  YCBJ 文件中出现的不同报警/异常（按测点编号、类型、起始时刻去重）
     * @param ycbjHandled 其中带有完整处置信息（原因、措施、录入时间、录入人）的条数
     */
    public record Result(int files, int sssjFiles, int violations, List<String> notes, List<TypeStats> types,
                         int ycbjAlarms, int ycbjHandled) {
    }

    private UploadValidator() {
    }

    public static Result validate(Path dir, MineConfig mine) throws IOException {
        List<String> notes = new ArrayList<>();
        List<Path> files;
        try (Stream<Path> s = Files.list(dir)) {
            files = s.filter(p -> p.getFileName().toString().endsWith(".TXT")).sorted().toList();
        }
        int violations = 0;
        int handled = 0;
        Set<String> alarmKeys = new HashSet<>();
        Set<String> handledKeys = new HashSet<>();
        Map<String, List<LocalDateTime>> times = new TreeMap<>();
        List<LocalDateTime> sssjTimes = new ArrayList<>();
        Map<String, Integer> count = new TreeMap<>();
        Charset gbk = Charset.forName("GBK");
        for (Path f : files) {
            String name = f.getFileName().toString();
            Matcher m = NAME.matcher(name);
            if (!m.matches()) {
                violations++;
                notes.add("文件名不合规：" + name);
                continue;
            }
            String type = m.group(2);
            count.merge(type, 1, Integer::sum);
            times.computeIfAbsent(type, k -> new ArrayList<>())
                    .add(LocalDateTime.parse(m.group(3), DateTimeFormatter.ofPattern("yyyyMMddHHmmss")));
            if (!m.group(1).equals(mine.mineCode())) {
                violations++;
                notes.add(name + "：单位编码与矿井编码不一致");
            }
            String text;
            try {
                text = gbk.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(Files.readAllBytes(f))).toString();
            } catch (CharacterCodingException e) {
                violations++;
                notes.add(name + "：不是合法的 GBK 编码");
                continue;
            }
            if (!text.endsWith("||")) {
                violations++;
                notes.add(name + "：文件未以“||”结束");
                continue;
            }
            String body = text.substring(0, text.length() - 2);
            if (!body.endsWith("～")) {
                violations++;
                notes.add(name + "：最后一条记录未以“～”结束");
                continue;
            }
            String[] records = body.substring(0, body.length() - 1).split("～", -1);
            String[] head = records[0].split(";", -1);
            if ("SSSJ".equals(type)) {
                sssjTimes.add(LocalDateTime.parse(m.group(3), DateTimeFormatter.ofPattern("yyyyMMddHHmmss")));
                if (head.length < 2 || !TIME.matcher(head[0]).matches()) {
                    violations++;
                    notes.add(name + "：首行应为“更新时间;数据个数”");
                } else if (Integer.parseInt(head[1]) != records.length - 1) {
                    violations++;
                    notes.add(name + "：首行数据个数 " + head[1] + " 与实际记录数 " + (records.length - 1) + " 不符");
                }
            }
            if ("CDDY".equals(type) && head.length != 12) {
                violations++;
                notes.add(name + "：首行应为 12 个字段，实际 " + head.length);
            }
            for (int i = 1; i < records.length; i++) {
                String[] fld = records[i].split(";", -1);
                if (!CODE.matcher(fld[0]).matches()) {
                    violations++;
                    notes.add(name + " 第" + i + "条：测点编号结构不合规 " + fld[0]);
                    continue;
                }
                String vt = fld[0].substring(22, 24);
                switch (type) {
                    case "CDDY" -> {
                        Integer want = ANALOG_FIELDS.get(vt);
                        if (want != null && fld.length != want) {
                            violations++;
                            notes.add(name + " 第" + i + "条（" + vt + "）：应为 " + want + " 个字段，实际 " + fld.length);
                        }
                    }
                    case "SSSJ" -> {
                        if (fld.length != 3) {
                            violations++;
                            notes.add(name + " 第" + i + "条：实时数据应为 3 个字段");
                        } else {
                            int st = Integer.parseInt(fld[2]);
                            if (st < 0 || st > 255) {
                                violations++;
                                notes.add(name + " 第" + i + "条：状态值越界 " + st);
                            }
                        }
                    }
                    case "YCBJ" -> {
                        if (fld.length != 16 && fld.length != 7) {
                            violations++;
                            notes.add(name + " 第" + i + "条：报警异常记录字段数应为 16（模拟量）或 7，实际 " + fld.length);
                        }
                        if (!fld[1].matches("00[1-8]")) {
                            violations++;
                            notes.add(name + " 第" + i + "条：异常类型编码不在表5范围 " + fld[1]);
                        }
                        if (fld.length == 16) {
                            boolean any = false;
                            boolean all = true;
                            for (int k = 12; k <= 15; k++) {
                                any |= !fld[k].isBlank();
                                all &= !fld[k].isBlank();
                            }
                            if (any && (!all || !TIME.matcher(fld[14].trim()).matches())) {
                                violations++;
                                notes.add(name + " 第" + i + "条：处置信息（原因、措施、录入时间、录入人）不完整或录入时间格式错误");
                            } else if (all) {
                                handledKeys.add(fld[0] + "|" + fld[1] + "|" + fld[5]);
                            }
                        }
                        if (fld.length >= 7) {
                            alarmKeys.add(fld[0] + "|" + fld[1] + "|" + fld[5]);
                        }
                    }
                    default -> {
                    }
                }
            }
        }
        int sssj = sssjTimes.size();
        long maxGap = 0;
        for (int i = 1; i < sssjTimes.size(); i++) {
            maxGap = Math.max(maxGap, Duration.between(sssjTimes.get(i - 1), sssjTimes.get(i)).getSeconds());
        }
        notes.add(0, "目录 " + dir + "：共 " + files.size() + " 个文件，" + count);
        if (sssj >= 2) {
            notes.add(1, "实时数据文件 " + sssj + " 个，最大生成间隔 " + maxGap + "s（要求 ≤30s，4.4 节要求 ≤10s）");
            if (maxGap > 10) {
                violations++;
                notes.add("实时数据文件生成间隔 " + maxGap + "s 超过 10s");
            }
        } else {
            notes.add(1, "实时数据文件少于 2 个，无法核对生成周期");
        }
        if (!count.containsKey("CDDY")) {
            violations++;
            notes.add("缺少测点定义文件 CDDY");
        }
        if (violations == 0) {
            notes.add("全部文件格式符合要求");
        }
        List<TypeStats> stats = new ArrayList<>();
        times.forEach((type, ts) -> {
            List<LocalDateTime> sorted = ts.stream().sorted().toList();
            long min = Long.MAX_VALUE;
            long max = 0;
            long sum = 0;
            for (int i = 1; i < sorted.size(); i++) {
                long g = Duration.between(sorted.get(i - 1), sorted.get(i)).getSeconds();
                min = Math.min(min, g);
                max = Math.max(max, g);
                sum += g;
            }
            int n = sorted.size() - 1;
            stats.add(new TypeStats(type, sorted.size(), n > 0 ? min : -1, n > 0 ? (double) sum / n : Double.NaN, n > 0 ? max : -1));
        });
        handled = handledKeys.size();
        if (!alarmKeys.isEmpty()) {
            notes.add("报警/异常记录 " + alarmKeys.size() + " 条，其中已录入处置信息 " + handled + " 条（规程第533条）");
        }
        return new Result(files.size(), sssj, violations, notes, stats, alarmKeys.size(), handled);
    }
}
