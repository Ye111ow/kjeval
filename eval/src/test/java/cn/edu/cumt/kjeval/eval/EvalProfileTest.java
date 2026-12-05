package cn.edu.cumt.kjeval.eval;

import cn.edu.cumt.kjeval.eval.harness.EvalProfile;
import cn.edu.cumt.kjeval.eval.harness.TestItems;
import cn.edu.cumt.kjeval.kj.model.DemoMine;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 测评剖面由配置推导：演示矿井得到回风隅角 T0 / K1 / 风电闭锁区域 19。 */
class EvalProfileTest {
    @Test
    void demoMineProfile() {
        MineConfig mine = DemoMine.create("dev");
        EvalProfile p = EvalProfile.derive(mine);
        assertEquals(18, p.face());
        assertEquals("T0", p.corner());
        assertEquals("T1", p.faceCh4());
        assertEquals("K1", p.relay());
        assertEquals(19, p.heading());
        assertEquals(16, TestItems.all(mine).size(), "演示矿井全部 16 个测评项");
    }
}
