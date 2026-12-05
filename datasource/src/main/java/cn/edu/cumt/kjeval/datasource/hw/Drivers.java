package cn.edu.cumt.kjeval.datasource.hw;

import java.util.Map;
import java.util.ServiceLoader;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 驱动注册表：按设备地址的 scheme 创建驱动。内置 modbus-tcp、modbus-rtu；
 * 其他协议可通过 {@link #register} 注册，或以 Java SPI（META-INF/services/…Drivers$Provider）方式放入类路径。
 */
public final class Drivers {
    /** SPI 扩展点。 */
    public interface Provider {
        String scheme();

        Driver create();
    }

    private static final Map<String, Supplier<Driver>> REG = new ConcurrentHashMap<>();

    static {
        REG.put("modbus-tcp", ModbusDriver::new);
        REG.put("modbus-rtu", ModbusDriver::new);
        for (Provider p : ServiceLoader.load(Provider.class)) {
            REG.put(p.scheme(), p::create);
        }
    }

    private Drivers() {
    }

    public static void register(String scheme, Supplier<Driver> factory) {
        REG.put(scheme, factory);
    }

    public static Driver create(Endpoint ep) {
        Supplier<Driver> f = REG.get(ep.scheme());
        if (f == null) {
            throw new IllegalArgumentException("没有 " + ep.scheme() + " 协议的驱动（已注册：" + REG.keySet() + "）");
        }
        return f.get();
    }
}
