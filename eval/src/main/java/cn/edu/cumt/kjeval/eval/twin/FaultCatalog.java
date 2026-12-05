package cn.edu.cumt.kjeval.eval.twin;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;

/**
 * 巷道三维孪生的故障目录（faults.yaml）：每类故障的判定方式、依据条款、三维反馈与处置要点。
 * 目录是数据，判定逻辑在 {@link FaultDetector}；新增故障类型时先改目录，再在检测器中实现对应的 detect.type。
 */
public final class FaultCatalog {
    /** 一类故障。detect 中 type 为判定方式，其余为参数。 */
    public record Fault(String id, String name, String category, String level, Map<String, Object> detect, String basis,
                        String feedback, String action, String test) {
        public String type() {
            return String.valueOf(detect.get("type"));
        }

        public String param(String k) {
            Object v = detect.get(k);
            return v == null ? null : String.valueOf(v);
        }

        public double num(String k, double def) {
            Object v = detect.get(k);
            return v instanceof Number n ? n.doubleValue() : def;
        }
    }

    private record File(List<Fault> faults) {
    }

    private final List<Fault> faults;

    private FaultCatalog(List<Fault> faults) {
        this.faults = List.copyOf(faults);
    }

    public static FaultCatalog load() {
        ObjectMapper m = new ObjectMapper(new YAMLFactory()).configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);
        try (InputStream in = FaultCatalog.class.getResourceAsStream("faults.yaml")) {
            if (in == null) {
                throw new IllegalStateException("缺少 faults.yaml");
            }
            File f = m.readValue(in, File.class);
            for (Fault x : f.faults()) {
                if (x.basis() == null || x.basis().isBlank()) {
                    throw new IllegalStateException(x.id() + " 缺少依据");
                }
                if (!List.of("critical", "warning", "notice").contains(x.level())) {
                    throw new IllegalStateException(x.id() + " 级别不合法：" + x.level());
                }
            }
            return new FaultCatalog(f.faults());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public List<Fault> all() {
        return faults;
    }

    public Fault get(String id) {
        return faults.stream().filter(f -> f.id().equals(id)).findFirst().orElseThrow();
    }
}
