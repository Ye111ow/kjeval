package cn.edu.cumt.kjeval.datasource.hw;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 硬件接入配置文件（如 config/hw-dev.json）：设备模板、设备实例（含台账）、测点绑定与断电器输出绑定。
 * 测点绑定把矿井配置中的测点改为从设备点位读取；断电器绑定把断电/复电命令写到设备的开关量输出，并从馈电输入回读。
 *
 * @param profiles 设备模板
 * @param devices  设备实例
 * @param points   测点绑定：区域、测点编号、设备点位（写成 设备编号.点位名）
 * @param relays   断电器绑定：区域、断电器编号、控制输出点位、馈电输入点位（可空）
 * @param simulators 仿真 I/O 站（没有真实硬件时，用真实 Modbus 协议模拟这些设备；换成真实设备时删去此项即可）
 * @param equipment  不经网络通信、但要纳入台账管理的监控设备（传感器、断电器、分站、电源箱等）
 */
public record HwConfig(List<DeviceProfile> profiles, List<DeviceSpec> devices, List<PointBinding> points,
                       List<RelayBinding> relays, List<SimSpec> simulators, List<Equipment> equipment) {
    /**
     * 台账设备。
     *
     * @param id     台账编号
     * @param name   名称
     * @param region 所在区域
     * @param target 对应的测点或断电器编号（可空）
     * @param ledger 台账字段
     */
    public record Equipment(String id, String name, int region, String target, DeviceSpec.Ledger ledger) {
    }

    public record PointBinding(int region, String point, String source) {
    }

    public record RelayBinding(int region, String relay, String output, String feedback) {
    }

    /**
     * 仿真 I/O 站。
     *
     * @param device   模拟哪台设备（监听该设备 endpoint 的端口）
     * @param feed     模拟量点位的数据来源：点位名 → 数据集列名（工程量）
     * @param follow   开关量回读：输入点位名 → 跟随的输出点位名（模拟馈电随断电器动作）
     * @param followMs 跟随延时（毫秒）
     */
    public record SimSpec(String device, Map<String, String> feed, Map<String, String> follow, Long followMs) {
    }

    public HwConfig {
        profiles = profiles == null ? List.of() : List.copyOf(profiles);
        devices = devices == null ? List.of() : List.copyOf(devices);
        points = points == null ? List.of() : List.copyOf(points);
        relays = relays == null ? List.of() : List.copyOf(relays);
        simulators = simulators == null ? List.of() : List.copyOf(simulators);
        equipment = equipment == null ? List.of() : List.copyOf(equipment);
    }

    public static HwConfig empty() {
        return new HwConfig(List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
    }

    public static HwConfig load(Path p) throws IOException {
        ObjectMapper m = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);
        HwConfig c = m.readValue(p.toFile(), HwConfig.class);
        List<String> errors = c.validate();
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException("硬件配置 " + p + " 有误：\n" + String.join("\n", errors));
        }
        return c;
    }

    public DeviceProfile profile(String id) {
        return profiles.stream().filter(x -> x.id().equals(id)).findFirst().orElse(null);
    }

    public DeviceSpec device(String id) {
        return devices.stream().filter(x -> x.id().equals(id)).findFirst().orElse(null);
    }

    /** “设备编号.点位名”解析为 {设备, 点位}；不存在时抛出 IllegalArgumentException。 */
    public Object[] resolve(String ref) {
        int dot = ref == null ? -1 : ref.indexOf('.');
        if (dot <= 0) {
            throw new IllegalArgumentException("点位引用应写成 设备编号.点位名：" + ref);
        }
        DeviceSpec d = device(ref.substring(0, dot));
        if (d == null) {
            throw new IllegalArgumentException("没有设备 " + ref.substring(0, dot));
        }
        DeviceProfile p = profile(d.profile());
        return new Object[]{d, p.resource(ref.substring(dot + 1))};
    }

    /** 一致性校验：编号唯一、模板存在、端点可解析、绑定的点位存在、输出点位可写、地址不重叠。 */
    public List<String> validate() {
        List<String> e = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (DeviceProfile p : profiles) {
            if (!ids.add("P:" + p.id())) {
                e.add("设备模板编号重复：" + p.id());
            }
            Map<String, String> used = new HashMap<>();
            for (Resource r : p.resources()) {
                for (int k = 0; k < r.width(); k++) {
                    String key = r.table() + ":" + (r.offset() + k);
                    String old = used.put(key, r.name());
                    if (old != null) {
                        e.add("设备模板 " + p.id() + "：点位 " + old + " 与 " + r.name() + " 地址重叠（" + key + "）");
                    }
                }
            }
        }
        for (DeviceSpec d : devices) {
            if (!ids.add("D:" + d.id())) {
                e.add("设备编号重复：" + d.id());
            }
            if (profile(d.profile()) == null) {
                e.add("设备 " + d.id() + " 的模板 " + d.profile() + " 不存在");
            }
            try {
                Endpoint.parse(d.endpoint());
                if (d.backup() != null) {
                    Endpoint.parse(d.backup());
                }
            } catch (RuntimeException ex) {
                e.add("设备 " + d.id() + " 通信地址有误：" + ex.getMessage());
            }
        }
        for (Equipment q : equipment) {
            if (!ids.add("D:" + q.id())) {
                e.add("台账编号重复：" + q.id());
            }
        }
        for (PointBinding b : points) {
            try {
                resolve(b.source());
            } catch (RuntimeException ex) {
                e.add("测点 " + b.region() + "/" + b.point() + "：" + ex.getMessage());
            }
        }
        for (RelayBinding b : relays) {
            try {
                Resource out = (Resource) resolve(b.output())[1];
                if (!out.writable() || out.type() != Resource.DataType.BOOL) {
                    e.add("断电器 " + b.region() + "/" + b.relay() + " 的输出 " + b.output() + " 不是可写的开关量");
                }
                if (b.feedback() != null) {
                    resolve(b.feedback());
                }
            } catch (RuntimeException ex) {
                e.add("断电器 " + b.region() + "/" + b.relay() + "：" + ex.getMessage());
            }
        }
        for (SimSpec sim : simulators) {
            DeviceSpec d = device(sim.device());
            if (d == null) {
                e.add("仿真 I/O 站引用的设备 " + sim.device() + " 不存在");
                continue;
            }
            DeviceProfile p = profile(d.profile());
            Set<String> names = new HashSet<>();
            if (sim.feed() != null) {
                names.addAll(sim.feed().keySet());
            }
            if (sim.follow() != null) {
                names.addAll(sim.follow().keySet());
                names.addAll(sim.follow().values());
            }
            for (String n : names) {
                if (p != null && p.resources().stream().noneMatch(r -> r.name().equals(n))) {
                    e.add("仿真 I/O 站 " + sim.device() + "：模板中没有点位 " + n);
                }
            }
        }
        return e;
    }
}
