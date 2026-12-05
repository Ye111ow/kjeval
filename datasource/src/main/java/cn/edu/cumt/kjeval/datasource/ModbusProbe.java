package cn.edu.cumt.kjeval.datasource;

import com.ghgande.j2mod.modbus.facade.ModbusTCPMaster;
import com.ghgande.j2mod.modbus.procimg.Register;

import java.util.ArrayList;
import java.util.List;

/**
 * Modbus TCP 连接测试：一次性连接设备，读取一段保持寄存器（功能码 03），返回原始值与往返用时。
 * 用于现场接入前核对 IP、端口、从站地址和寄存器映射是否正确。
 */
public final class ModbusProbe {
    /** 一次读取的结果。 */
    public record Result(boolean ok, List<Integer> raw, long connectMs, long readMs, String error) {
    }

    private ModbusProbe() {
    }

    public static Result readHolding(String host, int port, int unitId, int start, int count, int timeoutMs) {
        ModbusTCPMaster m = new ModbusTCPMaster(host, port, timeoutMs, true);
        long t0 = System.nanoTime();
        try {
            m.connect();
            long t1 = System.nanoTime();
            Register[] r = m.readMultipleRegisters(unitId, start, count);
            long t2 = System.nanoTime();
            List<Integer> raw = new ArrayList<>();
            for (Register x : r) {
                raw.add(x.getValue());
            }
            return new Result(true, raw, (t1 - t0) / 1_000_000, (t2 - t1) / 1_000_000, "");
        } catch (Exception e) {
            return new Result(false, List.of(), -1, -1, e.getMessage() == null ? e.toString() : e.getMessage());
        } finally {
            try {
                m.disconnect();
            } catch (Exception ignored) {
                // 已断开
            }
        }
    }
}
