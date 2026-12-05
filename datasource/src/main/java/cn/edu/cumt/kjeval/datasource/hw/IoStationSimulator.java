package cn.edu.cumt.kjeval.datasource.hw;

import cn.edu.cumt.kjeval.datasource.Reading;
import cn.edu.cumt.kjeval.datasource.SensorSource;
import com.ghgande.j2mod.modbus.procimg.SimpleDigitalIn;
import com.ghgande.j2mod.modbus.procimg.SimpleDigitalOut;
import com.ghgande.j2mod.modbus.procimg.SimpleInputRegister;
import com.ghgande.j2mod.modbus.procimg.SimpleProcessImage;
import com.ghgande.j2mod.modbus.procimg.SimpleRegister;
import com.ghgande.j2mod.modbus.slave.ModbusSlave;
import com.ghgande.j2mod.modbus.slave.ModbusSlaveFactory;

import java.net.InetAddress;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 仿真 I/O 站：按设备模板用真实的 Modbus TCP 从站暴露一台设备（参照 Neuron 自带的 modbus 模拟器、ThingsBoard 的仿真镜像）。
 * 模拟量点位由数据源（如公开数据集回放）提供工程量，按模板反算为原始值（如 4～20mA 对应的 µA 计数）写入寄存器；
 * 开关量输入可设为跟随某个线圈（模拟馈电传感器随断电器动作，带延时）；还可强制某点位的原始值，模拟断线、超量程。
 * 分站通过 {@link DeviceRunner} 走真实协议读写它，因此换成真实 I/O 模块时只需改设备地址。
 */
public final class IoStationSimulator implements AutoCloseable {
    private final DeviceSpec spec;
    private final DeviceProfile profile;
    private final HwConfig.SimSpec sim;
    private final SensorSource feed;
    private final ModbusSlave slave;
    private final Map<Integer, SimpleRegister> holding = new HashMap<>();
    private final Map<Integer, SimpleInputRegister> input = new HashMap<>();
    private final Map<Integer, SimpleDigitalOut> coils = new HashMap<>();
    private final Map<Integer, SimpleDigitalIn> discretes = new HashMap<>();
    private final Map<String, Double> forced = new ConcurrentHashMap<>();
    private final Map<String, Long> followChange = new ConcurrentHashMap<>();
    private volatile boolean running = true;

    public IoStationSimulator(DeviceSpec spec, DeviceProfile profile, HwConfig.SimSpec sim, SensorSource feed)
            throws Exception {
        this.spec = spec;
        this.profile = profile;
        this.sim = sim;
        this.feed = feed;
        Endpoint ep = Endpoint.parse(spec.endpoint());
        if (!ep.scheme().equals("modbus-tcp")) {
            throw new IllegalArgumentException("仿真 I/O 站只支持 modbus-tcp 地址：" + spec.endpoint());
        }
        SimpleProcessImage img = new SimpleProcessImage(spec.unitId());
        int[] max = new int[Resource.Table.values().length];
        for (Resource r : profile.resources()) {
            max[r.table().ordinal()] = Math.max(max[r.table().ordinal()], r.offset() + r.width());
        }
        for (int i = 0; i < max[Resource.Table.HOLDING.ordinal()]; i++) {
            SimpleRegister x = new SimpleRegister(0);
            holding.put(i, x);
            img.addRegister(x);
        }
        for (int i = 0; i < max[Resource.Table.INPUT.ordinal()]; i++) {
            SimpleInputRegister x = new SimpleInputRegister(0);
            input.put(i, x);
            img.addInputRegister(x);
        }
        for (int i = 0; i < max[Resource.Table.COIL.ordinal()]; i++) {
            SimpleDigitalOut x = new SimpleDigitalOut(true);
            coils.put(i, x);
            img.addDigitalOut(x);
        }
        for (int i = 0; i < max[Resource.Table.DISCRETE.ordinal()]; i++) {
            SimpleDigitalIn x = new SimpleDigitalIn(true);
            discretes.put(i, x);
            img.addDigitalIn(x);
        }
        slave = ModbusSlaveFactory.createTCPSlave(InetAddress.getByName(ep.host()), ep.port() < 0 ? 502 : ep.port(), 4, false);
        slave.addProcessImage(spec.unitId(), img);
    }

    public void start() throws Exception {
        if (feed != null) {
            feed.start();
        }
        slave.open();
        refresh();
        Thread.ofVirtual().name("iosim-" + spec.id()).start(() -> {
            while (running) {
                refresh();
                try {
                    Thread.sleep(200);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        });
    }

    /** 强制某点位的原始值（如 0 表示 4～20mA 回路断线）；value 为 null 取消强制。 */
    public void force(String point, Double raw) {
        if (raw == null) {
            forced.remove(point);
        } else {
            forced.put(point, raw);
        }
        refresh();
    }

    private synchronized void refresh() {
        long now = System.currentTimeMillis();
        Map<String, Reading> f = feed == null ? Map.of() : feed.sample();
        for (Resource r : profile.resources()) {
            Double force = forced.get(r.name());
            if (r.type() == Resource.DataType.BOOL) {
                if (r.table() == Resource.Table.DISCRETE) {
                    boolean v;
                    String src = sim.follow() == null ? null : sim.follow().get(r.name());
                    if (force != null) {
                        v = force != 0;
                    } else if (src != null) {
                        Resource out = profile.resource(src);
                        boolean target = coils.get(out.offset()).isSet();
                        SimpleDigitalIn in = discretes.get(r.offset());
                        if (in.isSet() != target) {
                            long since = followChange.computeIfAbsent(r.name(), k -> now);
                            v = now - since >= (sim.followMs() == null ? 1000 : sim.followMs()) ? target : in.isSet();
                            if (v == target) {
                                followChange.remove(r.name());
                            }
                        } else {
                            followChange.remove(r.name());
                            v = target;
                        }
                    } else {
                        continue;
                    }
                    discretes.get(r.offset()).set(v);
                } else if (force != null) {
                    coils.get(r.offset()).set(force != 0);
                }
                continue;
            }
            double raw;
            if (force != null) {
                raw = force;
            } else {
                String col = sim.feed() == null ? null : sim.feed().get(r.name());
                Reading rd = col == null ? null : f.get(col);
                if (rd == null || !rd.valid()) {
                    continue;
                }
                raw = r.toRaw(rd.value());
            }
            int[] w = r.encode(raw);
            for (int k = 0; k < w.length; k++) {
                if (r.table() == Resource.Table.INPUT) {
                    input.get(r.offset() + k).setValue(w[k]);
                } else {
                    holding.get(r.offset() + k).setValue(w[k]);
                }
            }
        }
    }

    /** 当前线圈状态（测试、界面用）。 */
    public boolean coil(String point) {
        return coils.get(profile.resource(point).offset()).isSet();
    }

    @Override
    public void close() {
        running = false;
        ModbusSlaveFactory.close(slave);
        if (feed != null) {
            feed.close();
        }
    }
}
