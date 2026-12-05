package cn.edu.cumt.kjeval.kj;

import cn.edu.cumt.kjeval.kj.station.StationClock;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 分站时钟：模拟误差可复现、范围受限，校正后与系统时间一致。 */
class StationClockTest {
    @Test
    void simulatedSkewIsBoundedAndDeterministic() {
        for (int r = 18; r <= 36; r++) {
            long s = StationClock.simulatedSkew(r);
            assertTrue(Math.abs(s) >= 1500 && Math.abs(s) <= 3500, "区域" + r + " 误差 " + s);
            assertEquals(s, StationClock.simulatedSkew(r));
        }
    }

    @Test
    void adjustRemovesMeasuredOffset() {
        StationClock c = new StationClock(2500);
        long offset = c.now() - System.currentTimeMillis();
        assertTrue(Math.abs(offset - 2500) < 50);
        c.adjust(offset);
        assertTrue(Math.abs(c.now() - System.currentTimeMillis()) < 50, "校正后应与参考时钟一致");
    }
}
