package cn.edu.cumt.kjeval.eval;

import cn.edu.cumt.kjeval.eval.twin.HeadingRig;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 掘进工作面工况模型：电流公式、风机工况点、热模型与断电联动、门限分区。 */
class HeadingRigTest {
    private static double value(List<HeadingRig.Reading> rs, String name) {
        return rs.stream().filter(r -> r.name().equals(name)).findFirst().orElseThrow().value();
    }

    @Test
    void ratedCurrentAndFanOperatingPoint() {
        assertEquals(100.2, HeadingRig.current(160), 0.5, "160 kW、1140 V 的额定电流");
        double q = HeadingRig.fanFlow(HeadingRig.DUCT_R);
        assertTrue(q > HeadingRig.FAN_Q_MIN && q < HeadingRig.FAN_Q_MAX, "工况点在风机特性范围内");
        double pFan = HeadingRig.FAN_P_AT_QMIN - (HeadingRig.FAN_P_AT_QMIN - HeadingRig.FAN_P_AT_QMAX) / (HeadingRig.FAN_Q_MAX - HeadingRig.FAN_Q_MIN)
                * (q - HeadingRig.FAN_Q_MIN);
        assertEquals(pFan, HeadingRig.DUCT_R * q * q, 1, "风机全压等于风筒阻力");
        assertTrue(q / 60 / HeadingRig.AREA >= 0.25, "掘进巷道风速不低于规程表 6 的 0.25 m/s");
    }

    @Test
    void stopsAndCoolsWhenK2CutOrFanStops() {
        HeadingRig r = new HeadingRig();
        for (int i = 0; i < 600; i++) {
            r.step(1, true, true, 0.3);
        }
        assertTrue(r.running());
        double hot = value(r.readings("RH-CUT"), "绕组温度");
        assertTrue(value(r.readings("RH-SPRAY"), "内喷雾压力") >= 2.0, "运行时内喷雾不低于 2 MPa");
        for (int i = 0; i < 1200; i++) {
            r.step(1, false, true, 0.3);
        }
        assertTrue(!r.running());
        assertEquals(0, value(r.readings("RH-CUT"), "截割电机功率"), 1e-9);
        double cooled = value(r.readings("RH-CUT"), "绕组温度");
        assertTrue(cooled < hot - 5, "断电后经过一个热时间常数，绕组温度明显下降");
        r.step(1, true, false, 0.3);
        assertTrue(!r.running(), "局扇停止时掘进机不得运行（风电闭锁）");
        assertEquals(0, r.airflow(), 1e-9);
    }

    @Test
    void zonesFollowStandardsLimits() {
        assertEquals(0, HeadingRig.WINDING.zone(100));
        assertEquals(1, HeadingRig.WINDING.zone(130));
        assertEquals(2, HeadingRig.WINDING.zone(156));
        assertEquals(2, HeadingRig.SPRAY_IN.zone(1.9), "内喷雾低于 2 MPa 为超限");
        assertEquals(0, HeadingRig.SPRAY_OUT.zone(4.6));
        assertEquals(1, HeadingRig.VIB_FAN.zone(3.0), "刚性支承 2.8～4.5 mm/s 为 C 区");
        assertEquals(2, HeadingRig.ONBOARD_CH4.zone(1.6), "机载断电仪 1.5% 断电");
        HeadingRig r = new HeadingRig();
        for (int i = 0; i < 300; i++) {
            r.step(1, true, true, 0.3);
            for (HeadingRig.Reading x : r.readings("RH-CUT")) {
                assertTrue(x.zone() < 2, "正常工况下不应超限：" + x.name() + "=" + x.value());
            }
        }
    }
}
