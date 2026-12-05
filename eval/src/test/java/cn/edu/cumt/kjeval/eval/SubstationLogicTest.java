package cn.edu.cumt.kjeval.eval;

import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.eval.harness.StationProbe;
import cn.edu.cumt.kjeval.kj.model.DemoMine;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.station.Substation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 分站就地逻辑集成测试：在区域 36（dev 端口 6036/6136）启动一个分站，经测试接口注入并观察断电器。 */
class SubstationLogicTest {
    private Substation station;
    private StationProbe probe;

    @BeforeEach
    void start() throws Exception {
        MineConfig demo = DemoMine.create("dev");
        RegionConfig r = demo.region(18);
        RegionConfig r36 = new RegionConfig(36, "测试区域", "09", r.points(), r.relays(), null);
        MineConfig mine = new MineConfig(demo.mineCode(), demo.mineName(), demo.systemModel(), "dev", demo.pollMs(), 1.0,
                List.of(r36), List.of(), demo.defects(), demo.uploadDir());
        station = new Substation(mine, 36, null);
        station.start();
        probe = new StationProbe(36, "127.0.0.1", mine.topology().stationTestPort(36));
        probe.start();
        for (String p : List.of("T0", "T1", "T2")) {
            probe.inject(p, 0.3);
        }
        Thread.sleep(600);
    }

    @AfterEach
    void stop() {
        probe.close();
        station.close();
    }

    @Test
    void cutsAboveCutThresholdAndRestoresOnlyBelowRestore() throws Exception {
        assertTrue(probe.relayPower("K1"));
        long t0 = probe.inject("T0", 1.6);
        assertTrue(probe.awaitRelay("K1", false, t0, 2000) > 0, "≥1.5% 应在 2s 内断电");
        long t1 = probe.inject("T0", 1.2);
        Thread.sleep(1500);
        assertFalse(probe.sawRelay("K1", true, t1), "1.2% 介于复电与断电浓度之间，应保持断电");
        long t2 = probe.inject("T0", 0.9);
        assertTrue(probe.awaitRelay("K1", true, t2, 2000) > 0, "<1.0% 应自动复电");
    }

    @Test
    void sensorFaultLocksOut() throws Exception {
        long t0 = System.currentTimeMillis();
        probe.call(Packet.of("FAULT").put("point", "T2").put("on", "true")).orThrow();
        assertTrue(probe.awaitRelay("K1", false, t0, 2000) > 0, "传感器故障应闭锁断电");
        long t1 = System.currentTimeMillis();
        probe.call(Packet.of("FAULT").put("point", "T2").put("on", "false")).orThrow();
        assertTrue(probe.awaitRelay("K1", true, t1, 2000) > 0, "故障恢复后应自动解锁");
    }
}
