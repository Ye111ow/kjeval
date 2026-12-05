package cn.edu.cumt.kjeval.kj;

import cn.edu.cumt.kjeval.kj.model.DemoMine;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.station.LocalLogic;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 分站就地控制逻辑（纯逻辑，不涉及网络）。 */
class LocalLogicTest {
    private static float[] values(RegionConfig r) {
        float[] v = new float[r.points().size()];
        for (int i = 0; i < v.length; i++) {
            v[i] = r.points().get(i).kind().name().equals("METHANE") ? 0.3f : 1f;
        }
        return v;
    }

    private static boolean[] allValid(RegionConfig r) {
        boolean[] ok = new boolean[r.points().size()];
        Arrays.fill(ok, true);
        return ok;
    }

    @Test
    void methaneCutHysteresisFollowsTable19() {
        RegionConfig r = DemoMine.create("dev").region(18);
        LocalLogic l = new LocalLogic(r);
        float[] v = values(r);
        boolean[] ok = allValid(r);
        int t0 = r.pointIndex("T0");
        int k1 = r.relayIndex("K1");
        v[t0] = 1.6f;
        l.evaluate(v, ok);
        assertFalse(l.wantPower(k1, false), "≥1.5% 断电");
        v[t0] = 1.2f;
        l.evaluate(v, ok);
        assertFalse(l.wantPower(k1, false), "介于复电与断电浓度之间保持断电");
        v[t0] = 0.9f;
        l.evaluate(v, ok);
        assertTrue(l.wantPower(k1, false), "<1.0% 复电");
    }

    @Test
    void sensorFaultLocksOutAndRemoteCommandCuts() {
        RegionConfig r = DemoMine.create("dev").region(18);
        LocalLogic l = new LocalLogic(r);
        float[] v = values(r);
        boolean[] ok = allValid(r);
        int k1 = r.relayIndex("K1");
        ok[r.pointIndex("T1")] = false;
        l.evaluate(v, ok);
        assertFalse(l.wantPower(k1, false), "传感器故障闭锁");
        assertTrue(l.reasons(k1).contains("故障闭锁:T1"));
        ok[r.pointIndex("T1")] = true;
        l.evaluate(v, ok);
        assertTrue(l.wantPower(k1, false), "传感器恢复后自动解锁");
        assertFalse(l.wantPower(k1, true), "中心站断电命令");
    }

    @Test
    void windLockBlocksFanAboveThreePercentAndReleasesBelowOnePointFive() {
        RegionConfig r = DemoMine.create("dev").region(19);
        LocalLogic l = new LocalLogic(r);
        float[] v = values(r);
        boolean[] ok = allValid(r);
        int fan = r.pointIndex("JF1");
        int t3 = r.pointIndex("T3");
        int k2 = r.relayIndex("K2");
        int k3 = r.relayIndex("K3");
        v[fan] = 0f;
        l.evaluate(v, ok);
        assertFalse(l.wantPower(k2, false), "局扇停转，被控设备断电");
        v[t3] = 3.2f;
        l.evaluate(v, ok);
        assertTrue(l.fanLocked(), "局扇停且甲烷 >3.0% 闭锁局扇");
        assertFalse(l.wantPower(k3, false), "局扇控制断电器保持断开");
        v[t3] = 1.4f;
        l.evaluate(v, ok);
        assertFalse(l.fanLocked(), "甲烷 <1.5% 解锁");
    }
}
