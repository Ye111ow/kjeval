package cn.edu.cumt.kjeval.datasource.hw;

import com.ghgande.j2mod.modbus.facade.AbstractModbusMaster;
import com.ghgande.j2mod.modbus.facade.ModbusSerialMaster;
import com.ghgande.j2mod.modbus.facade.ModbusTCPMaster;
import com.ghgande.j2mod.modbus.procimg.InputRegister;
import com.ghgande.j2mod.modbus.procimg.Register;
import com.ghgande.j2mod.modbus.procimg.SimpleRegister;
import com.ghgande.j2mod.modbus.util.BitVector;
import com.ghgande.j2mod.modbus.util.SerialParameters;

/**
 * Modbus 驱动（TCP 与 RTU）。功能码：01 读线圈、02 读离散输入、03 读保持寄存器、04 读输入寄存器、
 * 05 写单个线圈、06 写单个寄存器、16 写多个寄存器。底层库 j2mod（串口基于 jSerialComm）。
 * 依据：KSSJ/CJ15-2023 规定 Modbus TCP 可直接接入矿山工业环网，RS485 等总线设备经协议转换接入。
 */
public final class ModbusDriver implements Driver {
    private AbstractModbusMaster master;

    @Override
    public void connect(Endpoint ep, long timeoutMs) throws Exception {
        close();
        if (ep.scheme().equals("modbus-tcp")) {
            master = new ModbusTCPMaster(ep.host(), ep.port() < 0 ? 502 : ep.port(), (int) timeoutMs, true);
        } else {
            SerialParameters p = new SerialParameters();
            p.setPortName(ep.path());
            p.setBaudRate(Integer.parseInt(ep.param("baud", "9600")));
            p.setDatabits(Integer.parseInt(ep.param("databits", "8")));
            p.setParity(switch (ep.param("parity", "N")) {
                case "E" -> "Even";
                case "O" -> "Odd";
                default -> "None";
            });
            p.setStopbits(Integer.parseInt(ep.param("stopbits", "1")));
            p.setEncoding("rtu");
            p.setEcho(false);
            master = new ModbusSerialMaster(p, (int) timeoutMs);
        }
        master.connect();
    }

    @Override
    public int[] read(int unitId, Resource.Table table, int offset, int count) throws Exception {
        int[] out = new int[count];
        switch (table) {
            case COIL, DISCRETE -> {
                BitVector v = table == Resource.Table.COIL ? master.readCoils(unitId, offset, count)
                        : master.readInputDiscretes(unitId, offset, count);
                for (int i = 0; i < count; i++) {
                    out[i] = v.getBit(i) ? 1 : 0;
                }
            }
            case INPUT -> {
                InputRegister[] r = master.readInputRegisters(unitId, offset, count);
                for (int i = 0; i < count; i++) {
                    out[i] = r[i].getValue() & 0xFFFF;
                }
            }
            case HOLDING -> {
                Register[] r = master.readMultipleRegisters(unitId, offset, count);
                for (int i = 0; i < count; i++) {
                    out[i] = r[i].getValue() & 0xFFFF;
                }
            }
        }
        return out;
    }

    @Override
    public void write(int unitId, Resource.Table table, int offset, int[] words) throws Exception {
        switch (table) {
            case COIL -> master.writeCoil(unitId, offset, words[0] != 0);
            case HOLDING -> {
                if (words.length == 1) {
                    master.writeSingleRegister(unitId, offset, new SimpleRegister(words[0]));
                } else {
                    Register[] r = new Register[words.length];
                    for (int i = 0; i < words.length; i++) {
                        r[i] = new SimpleRegister(words[i]);
                    }
                    master.writeMultipleRegisters(unitId, offset, r);
                }
            }
            default -> throw new IllegalArgumentException(table + " 只读");
        }
    }

    @Override
    public void close() {
        if (master != null) {
            try {
                master.disconnect();
            } catch (Exception ignored) {
                // 关闭阶段
            }
            master = null;
        }
    }
}
