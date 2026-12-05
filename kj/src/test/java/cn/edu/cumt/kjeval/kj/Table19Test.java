package cn.edu.cumt.kjeval.kj;

import cn.edu.cumt.kjeval.kj.model.Table19;
import cn.edu.cumt.kjeval.kj.model.Thresholds;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** 与《煤矿安全规程》(2025)第536条表19 原图逐项核对的数值。 */
class Table19Test {
    @Test
    void upperCornerOfLongwall() {
        Thresholds t = Table19.of("采煤工作面回风隅角");
        assertEquals(1.0, t.alarm());
        assertEquals(1.5, t.cut());
        assertEquals(1.0, t.restore());
    }

    @Test
    void returnAirwayCutsAtOnePercent() {
        Thresholds t = Table19.of("采煤工作面回风巷");
        assertEquals(1.0, t.alarm());
        assertEquals(1.0, t.cut());
    }

    @Test
    void shearerStillCutsAtOnePointFive() {
        assertEquals(1.5, Table19.of("采煤机").cut());
    }

    @Test
    void mainReturnOnlyAlarms() {
        Thresholds t = Table19.of("总回风巷");
        assertEquals(0.75, t.alarm());
        assertFalse(t.cuts());
    }

    @Test
    void carbonMonoxideAlarmIs24ppm() {
        assertEquals(24, Table19.of("回风巷一氧化碳").alarm());
    }
}
