package cn.edu.cumt.kjeval.datasource;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 参数化模拟数据源，用于公开数据集中没有的量（如一氧化碳）和开关量（局扇开停、风门）。
 * 模拟量按“基线 + 有界随机游走”生成，参数与依据在 {@link #provenance()} 中说明；
 * 开关量保持由测试接口或界面设定的状态。
 */
public final class SimulatedSource implements SensorSource {
    /** 一个模拟量通道的参数。 */
    public record Analog(String channel, double base, double min, double max, double step, String basis) {
    }

    private final Map<String, Analog> analogs = new HashMap<>();
    private final Map<String, Double> current = new ConcurrentHashMap<>();
    private final Map<String, Double> switches = new ConcurrentHashMap<>();
    private final Random random;
    private long lastStep;

    public SimulatedSource(long seed) {
        this.random = new Random(seed);
    }

    public SimulatedSource analog(Analog a) {
        analogs.put(a.channel(), a);
        current.put(a.channel(), a.base());
        return this;
    }

    public SimulatedSource switchChannel(String channel, boolean on) {
        switches.put(channel, on ? 1.0 : 0.0);
        return this;
    }

    public void setSwitch(String channel, boolean on) {
        switches.put(channel, on ? 1.0 : 0.0);
    }

    public boolean hasChannel(String channel) {
        return analogs.containsKey(channel) || switches.containsKey(channel);
    }

    @Override
    public String name() {
        return "参数化模拟";
    }

    @Override
    public String provenance() {
        StringBuilder sb = new StringBuilder("模拟值（非实测）：");
        analogs.values().forEach(a -> sb.append(a.channel()).append(" 基线").append(a.base()).append("，范围[")
                .append(a.min()).append(',').append(a.max()).append("]，依据：").append(a.basis()).append("；"));
        if (!switches.isEmpty()) {
            sb.append("开关量 ").append(switches.keySet()).append(" 由测试接口设定");
        }
        return sb.toString();
    }

    @Override
    public void start() {
        lastStep = System.currentTimeMillis();
    }

    @Override
    public synchronized Map<String, Reading> sample() {
        long now = System.currentTimeMillis();
        if (now - lastStep >= 1000) {
            lastStep = now;
            for (Analog a : analogs.values()) {
                double v = current.get(a.channel()) + (random.nextDouble() * 2 - 1) * a.step();
                v += (a.base() - v) * 0.05;
                current.put(a.channel(), Math.max(a.min(), Math.min(a.max(), v)));
            }
        }
        Map<String, Reading> out = new HashMap<>();
        current.forEach((k, v) -> out.put(k, new Reading(k, Math.round(v * 100) / 100.0, true, now)));
        switches.forEach((k, v) -> out.put(k, new Reading(k, v, true, now)));
        return out;
    }
}
