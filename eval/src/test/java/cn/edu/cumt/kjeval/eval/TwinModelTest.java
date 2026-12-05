package cn.edu.cumt.kjeval.eval;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.eval.twin.DemoVentilation;
import cn.edu.cumt.kjeval.eval.twin.GasProjection;
import cn.edu.cumt.kjeval.eval.twin.ShadowLogic;
import cn.edu.cumt.kjeval.eval.twin.VentNetwork;
import cn.edu.cumt.kjeval.kj.model.DemoMine;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TwinModelTest {
    @Test
    void hardyCrossConvergesAndConservesFlow() {
        VentNetwork n = DemoVentilation.build(DemoVentilation.Scenario.base());
        VentNetwork.Result r = n.solve(200, 1e-6);
        assertTrue(r.converged());
        assertTrue(n.maxImbalance() < 1e-9, "节点风量应平衡");
        double total = n.branch("b7").q;
        double h = n.branch("b7").fanA - n.branch("b7").fanB * total * total;
        double drop = 0;
        for (String id : List.of("b0", "b1", "b5", "b6", "b7")) {
            VentNetwork.Branch b = n.branch(id);
            drop += b.r * b.q * Math.abs(b.q);
        }
        assertEquals(h, drop, 1e-3, "主回路阻力应等于风机风压");
    }

    @Test
    void higherFaceResistanceReducesFaceFlow() {
        double base = DemoVentilation.solve(DemoVentilation.Scenario.base(), Double.NaN).flowsM3PerMin().get("b3");
        double worse = DemoVentilation.solve(new DemoVentilation.Scenario(2.0, false), Double.NaN).flowsM3PerMin().get("b3");
        assertTrue(worse < base);
    }

    @Test
    void calibrationMatchesMeasuredReturnFlow() {
        var out = DemoVentilation.solve(DemoVentilation.Scenario.base(), 1.5);
        assertEquals(1.5 * DemoVentilation.RETURN_AREA_M2 * 60, out.flowsM3PerMin().get("b4"), 1e-6);
    }

    @Test
    void gasMassBalanceAndTrend() {
        double q = GasProjection.emission(0.8, 1000);
        assertEquals(8.0, q, 1e-9);
        assertEquals(1.6, GasProjection.concentration(q, 500), 1e-9);
        List<double[]> pts = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            pts.add(new double[]{i * 1000.0, 0.5 + 0.005 * i});
        }
        assertEquals(1.0 - (0.5 + 0.005 * 59), 0.005 * GasProjection.secondsToThreshold(pts, 1.0), 1e-6);
    }

    @Test
    void shadowDetectsControlFailureAfterTolerance() {
        MineConfig mine = DemoMine.create("dev");
        ShadowLogic s = new ShadowLogic(mine);
        ArrayNode regions = Json.MAPPER.createArrayNode();
        ObjectNode r = regions.addObject().put("region", 18).put("online", true);
        ArrayNode pts = r.putArray("points");
        pts.addObject().put("id", "T0").put("value", 1.6).put("status", 1);
        pts.addObject().put("id", "T1").put("value", 0.3).put("status", 0);
        pts.addObject().put("id", "T2").put("value", 0.3).put("status", 0);
        r.putArray("relays").addObject().put("id", "K1").put("power", true).put("feed", true);
        var f0 = s.update(regions, 0).get(0);
        assertNull(f0.alert(), "容差内不告警");
        var f1 = s.update(regions, s.toleranceMs() + 1).get(0);
        assertNotNull(f1.alert());
        assertTrue(f1.alert().startsWith("控制失效"));
    }
}
