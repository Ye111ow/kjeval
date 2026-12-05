package cn.edu.cumt.kjeval.datasource.hw;

import cn.edu.cumt.kjeval.datasource.Quality;
import cn.edu.cumt.kjeval.datasource.Reading;
import cn.edu.cumt.kjeval.datasource.SensorSource;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 硬件接入：模板换算、块读取规划、配置校验，以及经真实 Modbus TCP 的采集、断线判据、控制回读、馈电跟随、降级与主备切换。 */
class HardwareTest {
    /** 4～20mA（按 µA 计数 4000～20000）对应 0～4%CH4；低于 3600µA 判断线（NAMUR NE43 故障信号），高于 20500µA 判超量程。 */
    static final Resource CH4 = new Resource("CH4", Resource.Table.INPUT, 0, Resource.DataType.UINT16, null, "R", "%CH4",
            4000.0, 20000.0, 0.0, 4.0, 3600.0, 20500.0, "甲烷");
    static final Resource WIND = new Resource("WIND", Resource.Table.INPUT, 1, Resource.DataType.FLOAT32, "BA", "R", "m/s",
            null, null, null, null, null, null, "风速（浮点，低字在前）");
    static final Resource DO1 = new Resource("DO1", Resource.Table.COIL, 0, Resource.DataType.BOOL, null, "RW", "", null, null,
            null, null, null, null, "断电器控制输出（1 供电 / 0 断电）");
    static final Resource FEED1 = new Resource("FEED1", Resource.Table.DISCRETE, 0, Resource.DataType.BOOL, null, "R", "", null,
            null, null, null, null, null, "馈电输入");
    static final DeviceProfile PROFILE = new DeviceProfile("IO-TEST", "测试 I/O 模块", "I/O 模块", "—", "—", "4～20mA→Modbus", "—",
            List.of(CH4, WIND, DO1, FEED1));

    private static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    private static DeviceSpec spec(int port, Integer backupPort) {
        return new DeviceSpec("IO1", "测试模块", "IO-TEST", "modbus-tcp://127.0.0.1:" + port,
                backupPort == null ? null : "modbus-tcp://127.0.0.1:" + backupPort, 1, 18, 200L, 500L, 2, 200L, null, null);
    }

    /** 固定读数的数据源。 */
    private static SensorSource fixed(Map<String, Double> v) {
        return new SensorSource() {
            @Override
            public String name() {
                return "固定值";
            }

            @Override
            public String provenance() {
                return "测试";
            }

            @Override
            public void start() {
            }

            @Override
            public Map<String, Reading> sample() {
                Map<String, Reading> out = new HashMap<>();
                v.forEach((k, x) -> out.put(k, new Reading(k, x, true, System.currentTimeMillis())));
                return out;
            }
        };
    }

    private static IoStationSimulator sim(DeviceSpec s) throws Exception {
        HwConfig.SimSpec sp = new HwConfig.SimSpec(s.id(), Map.of("CH4", "ch4", "WIND", "wind"), Map.of("FEED1", "DO1"), 300L);
        IoStationSimulator io = new IoStationSimulator(s, PROFILE, sp, fixed(Map.of("ch4", 1.25, "wind", -2.5)));
        io.start();
        return io;
    }

    @Test
    void scalingAndQualityJudgement() {
        assertEquals(1.0, CH4.toEng(8000), 1e-9);
        assertEquals(12000, CH4.toRaw(2.0), 1e-9);
        assertEquals(Quality.SENSOR_FAULT, CH4.judge(0));
        assertEquals(Quality.OVER_RANGE, CH4.judge(21000));
        assertEquals(Quality.GOOD, CH4.judge(4000));
        assertEquals(Quality.GOOD, CH4.judge(3700), "3.6～3.8mA 为欠量程，不判断线");
        assertEquals(Quality.SENSOR_FAULT, CH4.judge(3500));
        assertEquals(-2.5, WIND.decode(WIND.encode(-2.5)), 1e-6);
        int[] w = WIND.encode(-2.5);
        int[] ab = new Resource("X", Resource.Table.INPUT, 0, Resource.DataType.FLOAT32, "AB", "R", "", null, null, null, null,
                null, null, "").encode(-2.5);
        assertEquals(w[0], ab[1], "BA 字序与 AB 相反");
    }

    @Test
    void adjacentPointsAreReadInOneRequest() {
        Resource a = new Resource("A", Resource.Table.INPUT, 0, Resource.DataType.UINT16, null, "R", "", null, null, null, null, null, null, "");
        Resource b = new Resource("B", Resource.Table.INPUT, 1, Resource.DataType.FLOAT32, null, "R", "", null, null, null, null, null, null, "");
        Resource c = new Resource("C", Resource.Table.INPUT, 10, Resource.DataType.UINT16, null, "R", "", null, null, null, null, null, null, "");
        Resource d = new Resource("D", Resource.Table.COIL, 0, Resource.DataType.BOOL, null, "RW", "", null, null, null, null, null, null, "");
        assertEquals(3, DeviceRunner.plan(List.of(c, b, a, d)).size(), "A、B 相邻合并为一块，C 单独一块，线圈一块");
    }

    @Test
    void configValidationCatchesMistakes() {
        Resource dup = new Resource("CH4B", Resource.Table.INPUT, 0, Resource.DataType.UINT16, null, "R", "", null, null, null, null, null, null, "");
        DeviceProfile bad = new DeviceProfile("P2", "重叠", "", "", "", "", "", List.of(CH4, dup));
        HwConfig cfg = new HwConfig(List.of(PROFILE, bad), List.of(spec(1502, null)),
                List.of(new HwConfig.PointBinding(18, "T0", "IO1.NOPE")),
                List.of(new HwConfig.RelayBinding(18, "K1", "IO1.FEED1", null)), List.of(), List.of());
        List<String> e = cfg.validate();
        assertTrue(e.stream().anyMatch(x -> x.contains("地址重叠")), e.toString());
        assertTrue(e.stream().anyMatch(x -> x.contains("没有点位 NOPE")), e.toString());
        assertTrue(e.stream().anyMatch(x -> x.contains("不是可写的开关量")), e.toString());
        assertThrows(IllegalArgumentException.class, () -> new Resource("Y", Resource.Table.INPUT, 0, Resource.DataType.UINT16, null, "RW",
                "", null, null, null, null, null, null, ""));
    }

    @Test
    void readsScalesWritesAndFollowsFeedOverRealModbus() throws Exception {
        DeviceSpec s = spec(freePort(), null);
        try (IoStationSimulator io = sim(s); DeviceRunner r = new DeviceRunner(s, PROFILE)) {
            r.pollOnce();
            Map<String, Reading> v = r.sample();
            assertEquals(1.25, v.get("IO1.CH4").value(), 0.001);
            assertEquals(Quality.GOOD, v.get("IO1.CH4").quality());
            assertEquals(-2.5, v.get("IO1.WIND").value(), 1e-6);
            assertEquals(1, v.get("IO1.FEED1").value());
            assertEquals(3, r.requestsPerPoll(), "输入寄存器一块、线圈一块、离散输入一块");

            io.force("CH4", 0.0);
            r.pollOnce();
            assertEquals(Quality.SENSOR_FAULT, r.sample().get("IO1.CH4").quality(), "4～20mA 回路断线");
            io.force("CH4", 20800.0);
            r.pollOnce();
            assertEquals(Quality.OVER_RANGE, r.sample().get("IO1.CH4").quality());
            io.force("CH4", null);

            assertTrue(r.write("DO1", 0), "断电命令写入并回读一致");
            assertFalse(io.coil("DO1"));
            assertFalse(r.write("FEED1", 0), "输入点位不可写");
            assertEquals(2, r.commands().size());
            r.pollOnce();
            assertEquals(1, r.sample().get("IO1.FEED1").value(), "馈电尚未跟随（延时 300ms）");
            Thread.sleep(700);
            r.pollOnce();
            assertEquals(0, r.sample().get("IO1.FEED1").value(), "馈电跟随断电器变为无电");
            assertEquals(DeviceRunner.State.CONNECTED, r.status().state());
        }
    }

    @Test
    @SuppressWarnings("try")            // standby 只需在测试期间运行，作为备用地址上的设备，块内不直接引用
    void lossDegradesAndSwitchesToBackup() throws Exception {
        int main = freePort();
        int backup = freePort();
        DeviceSpec s = spec(main, backup);
        try (IoStationSimulator standby = sim(new DeviceSpec("IO1", "备", "IO-TEST", "modbus-tcp://127.0.0.1:" + backup, null, 1, 18,
                200L, 500L, 2, 200L, null, null)); DeviceRunner r = new DeviceRunner(s, PROFILE)) {
            // 主地址上没有设备：连续失败
            assertThrows(Exception.class, r::pollOnce);
            assertEquals(Quality.NO_CONNECTION, r.sample().get("IO1.CH4").quality());
            assertEquals(DeviceRunner.State.DISCONNECTED, r.status().state());
            assertThrows(Exception.class, r::pollOnce);
            assertEquals(DeviceRunner.State.DEGRADED, r.status().state(), "连续失败 2 次后降级");
            assertTrue(r.status().onBackup(), "降级时切换到备用地址");
            r.pollOnce();
            assertEquals(DeviceRunner.State.CONNECTED, r.status().state());
            assertEquals(1.25, r.sample().get("IO1.CH4").value(), 0.001);
            assertEquals(2, r.status().errors());
        }
    }
}
