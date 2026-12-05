package cn.edu.cumt.kjeval.datasource;

import com.ghgande.j2mod.modbus.facade.AbstractModbusMaster;
import com.ghgande.j2mod.modbus.facade.ModbusSerialMaster;
import com.ghgande.j2mod.modbus.facade.ModbusTCPMaster;
import com.ghgande.j2mod.modbus.procimg.Register;
import com.ghgande.j2mod.modbus.util.SerialParameters;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Modbus 硬件接入数据源（预留接口，已可实际使用）。
 * <ul>
 *   <li>TCP 方式：读取地面 Modbus TCP 网关、试验台或支持 Modbus TCP 的分站；</li>
 *   <li>RTU 方式：经 RS485 串口直接读取（底层串口库 jSerialComm）。</li>
 * </ul>
 * 后台线程按周期轮询各寄存器，通信失败时对应通道置为无效，由分站按“传感器故障/断线”处理。
 * 依据：国家矿山安全监察局 KSSJ/CJ15-2023 规定 Modbus TCP 可直接接入矿山工业环网，
 * Modbus RTU 等总线设备经协议转换后接入。井下设备须取得防爆与安标认证，本接口面向地面网关与试验台。
 */
public final class ModbusSource implements SensorSource {
    private final AbstractModbusMaster master;
    private final String endpoint;
    private final List<RegisterMap> maps;
    private final long periodMs;
    private final Map<String, Reading> latest = new ConcurrentHashMap<>();
    private volatile boolean running;
    private volatile String lastError = "";

    private ModbusSource(AbstractModbusMaster master, String endpoint, List<RegisterMap> maps, long periodMs) {
        this.master = master;
        this.endpoint = endpoint;
        this.maps = List.copyOf(maps);
        this.periodMs = periodMs;
    }

    public static ModbusSource tcp(String host, int port, List<RegisterMap> maps, long periodMs) {
        ModbusTCPMaster m = new ModbusTCPMaster(host, port, 1000, true);
        return new ModbusSource(m, "Modbus TCP " + host + ":" + port, maps, periodMs);
    }

    /**
     * @param port   串口名，如 /dev/ttyUSB0 或 COM3
     * @param baud   波特率，矿用 RS485 常见 2400/9600
     */
    public static ModbusSource rtu(String port, int baud, List<RegisterMap> maps, long periodMs) {
        SerialParameters p = new SerialParameters();
        p.setPortName(port);
        p.setBaudRate(baud);
        p.setDatabits(8);
        p.setParity("None");
        p.setStopbits(1);
        p.setEncoding("rtu");
        p.setEcho(false);
        return new ModbusSource(new ModbusSerialMaster(p, 1000), "Modbus RTU " + port + " " + baud + "bps", maps, periodMs);
    }

    @Override
    public String name() {
        return "Modbus 硬件接入";
    }

    @Override
    public String provenance() {
        return "设备实测数据，" + endpoint + "，" + maps.size() + " 个寄存器，轮询周期 " + periodMs + "ms"
                + (lastError.isEmpty() ? "" : "；最近错误：" + lastError);
    }

    @Override
    public void start() {
        running = true;
        Thread.ofVirtual().name("modbus-poll").start(this::loop);
    }

    private void loop() {
        boolean connected = false;
        while (running) {
            long now = System.currentTimeMillis();
            try {
                if (!connected) {
                    master.connect();
                    connected = true;
                }
                for (RegisterMap m : maps) {
                    Register[] r = master.readMultipleRegisters(m.unitId(), m.address(), 1);
                    latest.put(m.channel(), new Reading(m.channel(), m.decode(r[0].getValue()), true, now));
                }
                lastError = "";
            } catch (Exception e) {
                lastError = e.getMessage() == null ? e.toString() : e.getMessage();
                for (RegisterMap m : maps) {
                    latest.put(m.channel(), Reading.invalid(m.channel(), now));
                }
                try {
                    master.disconnect();
                } catch (Exception ignored) {
                    // 重连前先断开
                }
                connected = false;
            }
            try {
                Thread.sleep(periodMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    @Override
    public Map<String, Reading> sample() {
        return new HashMap<>(latest);
    }

    @Override
    public void close() {
        running = false;
        try {
            master.disconnect();
        } catch (Exception ignored) {
            // 关闭阶段
        }
    }
}
