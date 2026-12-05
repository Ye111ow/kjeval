package cn.edu.cumt.kjeval.kj.station;

import cn.edu.cumt.kjeval.datasource.DatasetReplaySource;
import cn.edu.cumt.kjeval.datasource.ModbusGatewaySimulator;
import cn.edu.cumt.kjeval.datasource.ModbusSource;
import cn.edu.cumt.kjeval.datasource.Reading;
import cn.edu.cumt.kjeval.datasource.SensorSource;
import cn.edu.cumt.kjeval.datasource.SimulatedSource;
import cn.edu.cumt.kjeval.datasource.hw.HardwareSource;
import cn.edu.cumt.kjeval.datasource.hw.HwConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把区域内各测点的数据来源绑定到具体数据源。绑定写法：
 * <ul>
 *   <li>dataset:MM263 —— 公开数据集回放的 MM263 列；dataset:AMP1_IR&gt;50 —— 由该列阈值得到开关量；</li>
 *   <li>sim:CO1 —— 参数化模拟通道；</li>
 *   <li>启用 Modbus 时，Modbus 映射中存在的数据集列改由 Modbus 读取（硬件接入）；</li>
 *   <li>给出硬件配置（--hardware）时，配置中绑定到本区域的测点改由设备点位读取（读数带质量码），
 *       绑定了硬件输出的断电器，其断电/复电命令写到设备开关量输出，馈电状态从设备开关量输入回读。</li>
 * </ul>
 */
public final class SourceBinding implements AutoCloseable {
    private final RegionConfig region;
    private final DatasetReplaySource dataset;
    private final SimulatedSource sim;
    private final ModbusSource modbus;
    private final Set<String> modbusChannels = new HashSet<>();
    private final List<SensorSource> all = new ArrayList<>();
    private final HardwareSource hardware;
    private final Map<String, String> pointHw = new LinkedHashMap<>();
    private final Map<String, HwConfig.RelayBinding> relayHw = new LinkedHashMap<>();

    /**
     * @param modbusEndpoint 形如 host:port，为空则不启用硬件接入
     */
    public SourceBinding(RegionConfig region, double speed, long seed, String modbusEndpoint) {
        this(region, speed, seed, modbusEndpoint, HwConfig.empty());
    }

    public SourceBinding(RegionConfig region, double speed, long seed, String modbusEndpoint, HwConfig hw) {
        this.region = region;
        // 不同区域从数据片段的不同位置开始播放，避免各区域曲线完全相同
        this.dataset = DatasetReplaySource.builtin(speed, (region.id() - 18L) * 1800L);
        this.sim = new SimulatedSource(seed + region.id())
                .analog(new SimulatedSource.Analog("CO1", 6, 2, 12, 0.6,
                        "回风隅角一氧化碳平均约6.4ppm（《矿业安全与环保》2025，二手资料）；报警门限24ppm见规程第541条"))
                .switchChannel("JF1", true);
        all.add(dataset);
        all.add(sim);
        if (modbusEndpoint != null && !modbusEndpoint.isBlank()) {
            String[] hp = modbusEndpoint.split(":");
            var maps = ModbusGatewaySimulator.demoMap(1);
            maps.forEach(m -> modbusChannels.add(m.channel()));
            this.modbus = ModbusSource.tcp(hp[0], Integer.parseInt(hp[1]), maps, 500);
            all.add(modbus);
        } else {
            this.modbus = null;
        }
        hw.points().stream().filter(b -> b.region() == region.id()).forEach(b -> {
            if (region.points().stream().noneMatch(p -> p.id().equals(b.point()))) {
                throw new IllegalArgumentException("硬件配置绑定的测点 " + b.point() + " 不在区域 " + region.id() + " 中");
            }
            pointHw.put(b.point(), b.source());
        });
        hw.relays().stream().filter(b -> b.region() == region.id()).forEach(b -> {
            if (region.relays().stream().noneMatch(r -> r.id().equals(b.relay()))) {
                throw new IllegalArgumentException("硬件配置绑定的断电器 " + b.relay() + " 不在区域 " + region.id() + " 中");
            }
            relayHw.put(b.relay(), b);
        });
        HardwareSource h = new HardwareSource(hw, region.id());
        this.hardware = h.isEmpty() ? null : h;
        if (hardware != null) {
            all.add(hardware);
        }
    }

    public HardwareSource hardware() {
        return hardware;
    }

    /** 断电器是否接了硬件输出。 */
    public boolean hasRelayOutput(String relayId) {
        return hardware != null && relayHw.containsKey(relayId);
    }

    /** 把断电器的供电状态写到硬件输出（1 供电、0 断电），写入后回读确认。 */
    public boolean writeRelay(String relayId, boolean power) {
        HwConfig.RelayBinding b = relayHw.get(relayId);
        return b != null && hardware.write(b.output(), power ? 1 : 0);
    }

    /** 硬件馈电输入的状态；未接或读数无效时为 null。 */
    public Boolean relayFeedback(String relayId) {
        HwConfig.RelayBinding b = relayHw.get(relayId);
        if (hardware == null || b == null || b.feedback() == null) {
            return null;
        }
        Reading r = hardware.sample().get(b.feedback());
        return r == null || !r.valid() ? null : r.value() != 0;
    }

    public void start() throws Exception {
        for (SensorSource s : all) {
            s.start();
        }
    }

    public SimulatedSource sim() {
        return sim;
    }

    public DatasetReplaySource dataset() {
        return dataset;
    }

    /** 各测点当前读数（按测点顺序）。 */
    public Map<String, Reading> read() {
        Map<String, Reading> ds = dataset.sample();
        Map<String, Reading> sm = sim.sample();
        Map<String, Reading> mb = modbus == null ? Map.of() : modbus.sample();
        Map<String, Reading> hwr = hardware == null ? Map.of() : hardware.sample();
        Map<String, Reading> out = new LinkedHashMap<>();
        long now = System.currentTimeMillis();
        for (PointConfig p : region.points()) {
            String src = p.source();
            Reading r;
            String ref = pointHw.get(p.id());
            if (ref != null) {
                Reading raw = hwr.get(ref);
                r = raw == null ? Reading.invalid(p.id(), now)
                        : new Reading(p.id(), raw.value(), raw.valid(), raw.time(), raw.quality());
            } else if (src.startsWith("dataset:")) {
                String expr = src.substring(8);
                String col = expr.contains(">") ? expr.substring(0, expr.indexOf('>')) : expr;
                Reading raw = modbus != null && modbusChannels.contains(col) ? mb.get(col) : ds.get(col);
                if (raw == null) {
                    r = Reading.invalid(p.id(), now);
                } else if (expr.contains(">")) {
                    double th = Double.parseDouble(expr.substring(expr.indexOf('>') + 1));
                    r = new Reading(p.id(), raw.valid() && raw.value() > th ? 1 : 0, raw.valid(), now);
                } else {
                    r = new Reading(p.id(), raw.value(), raw.valid(), now);
                }
            } else if (src.startsWith("sim:")) {
                Reading raw = sm.get(src.substring(4));
                r = raw == null ? Reading.invalid(p.id(), now) : new Reading(p.id(), raw.value(), raw.valid(), now);
            } else {
                r = Reading.invalid(p.id(), now);
            }
            out.put(p.id(), r);
        }
        return out;
    }

    /** 数据出处说明，供界面与报告引用。 */
    public List<String> provenance() {
        List<String> out = new ArrayList<>();
        for (SensorSource s : all) {
            out.add(s.name() + "：" + s.provenance());
        }
        return out;
    }

    public String dataTime() {
        return dataset.currentDataTime();
    }

    @Override
    public void close() {
        all.forEach(SensorSource::close);
    }
}
