package cn.edu.cumt.kjeval.datasource;

import com.ghgande.j2mod.modbus.procimg.SimpleProcessImage;
import com.ghgande.j2mod.modbus.procimg.SimpleRegister;
import com.ghgande.j2mod.modbus.slave.ModbusSlave;
import com.ghgande.j2mod.modbus.slave.ModbusSlaveFactory;

import java.net.InetAddress;
import java.util.List;
import java.util.Map;

/**
 * 模拟地面 Modbus TCP 网关（演示与测试用）。
 * 把某个数据源的读数按寄存器映射写入保持寄存器，供 {@link ModbusSource} 通过真实的 Modbus TCP 报文读取，
 * 以此证明硬件接入链路可用。部署时换成真实网关即可，分站侧配置不变。
 * 用法：ModbusGatewaySimulator 监听地址 端口
 */
public final class ModbusGatewaySimulator implements AutoCloseable {
    private final ModbusSlave slave;
    private final SimpleProcessImage image;
    private final List<RegisterMap> maps;
    private final SensorSource feed;
    private volatile boolean running = true;

    public ModbusGatewaySimulator(String host, int port, int unitId, List<RegisterMap> maps, SensorSource feed)
            throws Exception {
        this.maps = maps;
        this.feed = feed;
        int size = maps.stream().mapToInt(RegisterMap::address).max().orElse(0) + 1;
        image = new SimpleProcessImage(unitId);
        for (int i = 0; i < size; i++) {
            image.addRegister(new SimpleRegister(0));
        }
        slave = ModbusSlaveFactory.createTCPSlave(InetAddress.getByName(host), port, 4, false);
        slave.addProcessImage(unitId, image);
    }

    public void start() throws Exception {
        feed.start();
        slave.open();
        Thread.ofVirtual().name("gateway-refresh").start(() -> {
            while (running) {
                Map<String, Reading> now = feed.sample();
                for (RegisterMap m : maps) {
                    Reading r = now.get(m.channel());
                    if (r != null && r.valid()) {
                        image.getRegister(m.address()).setValue(m.encode(r.value()));
                    }
                }
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        });
    }

    /** 演示用的默认映射：回风隅角甲烷、回风巷甲烷、回风巷风速、回风巷温度。 */
    public static List<RegisterMap> demoMap(int unitId) {
        return List.of(
                new RegisterMap("MM263", unitId, 0, 100, false),
                new RegisterMap("MM256", unitId, 1, 100, false),
                new RegisterMap("AN422", unitId, 2, 100, true),
                new RegisterMap("TP1711", unitId, 3, 10, true));
    }

    @Override
    public void close() {
        running = false;
        ModbusSlaveFactory.close(slave);
        feed.close();
    }

    public static void main(String[] args) throws Exception {
        String host = args.length > 0 ? args[0] : "127.0.0.1";
        int port = args.length > 1 ? Integer.parseInt(args[1]) : 5502;
        ModbusGatewaySimulator g = new ModbusGatewaySimulator(host, port, 1, demoMap(1), DatasetReplaySource.builtin(1, 0));
        g.start();
        System.out.println("模拟 Modbus TCP 网关已启动：" + host + ":" + port + "，从站 1，寄存器 0~3（MM263/MM256/AN422/TP1711）");
        Thread.currentThread().join();
    }
}
