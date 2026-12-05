package cn.edu.cumt.kjeval.datasource.hw;

import cn.edu.cumt.kjeval.datasource.Reading;
import cn.edu.cumt.kjeval.datasource.SensorSource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 一个分站所用的硬件数据源：管理该区域绑定到的全部设备，汇总各点位读数（键为“设备编号.点位名”），并转发控制输出。
 */
public final class HardwareSource implements SensorSource {
    private final Map<String, DeviceRunner> runners = new LinkedHashMap<>();

    public HardwareSource(HwConfig cfg, int region) {
        Set<String> used = new HashSet<>();
        cfg.points().stream().filter(b -> b.region() == region).forEach(b -> used.add(device(b.source())));
        cfg.relays().stream().filter(b -> b.region() == region).forEach(b -> {
            used.add(device(b.output()));
            if (b.feedback() != null) {
                used.add(device(b.feedback()));
            }
        });
        cfg.devices().stream().filter(d -> d.region() == region).forEach(d -> used.add(d.id()));
        for (DeviceSpec d : cfg.devices()) {
            if (used.contains(d.id())) {
                runners.put(d.id(), new DeviceRunner(d, cfg.profile(d.profile())));
            }
        }
    }

    private static String device(String ref) {
        return ref.substring(0, ref.indexOf('.'));
    }

    public boolean isEmpty() {
        return runners.isEmpty();
    }

    @Override
    public String name() {
        return "硬件接入";
    }

    @Override
    public String provenance() {
        return runners.values().stream().map(r -> r.spec().id() + "（" + r.profile().name() + "，" + r.status().endpoint()
                + "，" + r.status().state().label() + "）").collect(Collectors.joining("；"));
    }

    @Override
    public void start() {
        runners.values().forEach(DeviceRunner::start);
    }

    @Override
    public Map<String, Reading> sample() {
        Map<String, Reading> out = new HashMap<>();
        runners.values().forEach(r -> out.putAll(r.sample()));
        return out;
    }

    /** 写控制输出，ref 为“设备编号.点位名”。 */
    public boolean write(String ref, double value) {
        DeviceRunner r = runners.get(device(ref));
        return r != null && r.write(ref.substring(ref.indexOf('.') + 1), value);
    }

    public List<DeviceRunner.Status> statuses() {
        List<DeviceRunner.Status> out = new ArrayList<>();
        runners.values().forEach(r -> out.add(r.status()));
        return out;
    }

    public List<DeviceRunner> runners() {
        return List.copyOf(runners.values());
    }

    @Override
    public void close() {
        runners.values().forEach(DeviceRunner::close);
    }
}
