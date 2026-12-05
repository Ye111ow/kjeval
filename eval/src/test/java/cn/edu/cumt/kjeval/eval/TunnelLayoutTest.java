package cn.edu.cumt.kjeval.eval;

import cn.edu.cumt.kjeval.eval.twin.MineLayout3D;
import cn.edu.cumt.kjeval.eval.twin.MineLayout3D.Anchor;
import cn.edu.cumt.kjeval.eval.twin.MineLayout3D.Roadway;
import cn.edu.cumt.kjeval.kj.model.DemoMine;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 巷道三维布置：配置中的测点都有安放位置；安放距离符合 AQ 1029—2019 与规程第183条；锚点都在巷道断面内。 */
class TunnelLayoutTest {
    private static final MineLayout3D L = MineLayout3D.demo();

    @Test
    void everyConfiguredSensorIsPlaced() {
        MineConfig mine = DemoMine.create("dev");
        for (RegionConfig r : mine.regions()) {
            for (PointConfig p : r.points()) {
                if (p.id().startsWith("CJ") || p.id().startsWith("KT")) {
                    continue;                       // 采煤机机载量，随采煤机显示
                }
                assertNotNull(L.anchors().get(p.id()), "测点 " + p.id() + " 没有三维安放位置");
                assertEquals(r.id(), L.anchors().get(p.id()).region(), p.id() + " 区域不一致");
            }
        }
    }

    @Test
    void placementDistancesFollowStandards() {
        Roadway face = L.roadways().get("face");
        Anchor t0 = L.anchors().get("T0");
        Anchor t1 = L.anchors().get("T1");
        Anchor t2 = L.anchors().get("T2");
        assertTrue(face.length() - t1.along() <= 10, "T1 距回风巷 ≤10 m");
        assertTrue(t0.along() > t1.along(), "T0 在回风隅角，比 T1 更靠近回风巷");
        assertTrue(t2.along() >= 10 && t2.along() <= 15, "T2 距工作面 10～15 m");
        Roadway heading = L.roadways().get("heading");
        assertTrue(L.anchors().get("T3").along() <= 5, "掘进工作面甲烷传感器距工作面 ≤5 m");
        double fromMouth = heading.length() - L.anchors().get("T4").along();
        assertTrue(fromMouth >= 10 && fromMouth <= 15, "掘进回风流传感器距回风口 10～15 m");
        // 局部通风机在进风巷道中，距掘进巷道回风口不小于 10 m（规程第183条（二）），且在上风侧
        double fanX = L.position("JF1").x();
        double mouthX = heading.line().get(heading.line().size() - 1).x();
        assertTrue(mouthX - fanX >= 10, "局部通风机距回风口 ≥10 m 且位于上风侧");
        assertEquals(MineLayout3D.Air.INTAKE, L.roadways().get(L.anchors().get("JF1").roadway()).air());
    }

    @Test
    void anchorsLieInsideTheirRoadways() {
        for (Anchor a : L.anchors().values()) {
            Roadway r = L.roadways().get(a.roadway());
            assertNotNull(r, a.id() + " 所在巷道不存在");
            assertTrue(a.along() >= 0 && a.along() <= r.length(), a.id() + " 超出巷道长度");
            assertTrue(a.height() > 0 && a.height() < r.height(), a.id() + " 高度超出断面");
            assertTrue(a.basis() != null && !a.basis().isBlank(), a.id() + " 缺少安放依据");
        }
    }
}
