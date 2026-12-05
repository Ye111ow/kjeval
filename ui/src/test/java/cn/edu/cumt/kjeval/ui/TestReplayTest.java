package cn.edu.cumt.kjeval.ui;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.eval.twin.FaultCatalog;
import cn.edu.cumt.kjeval.eval.twin.FaultDetector;
import cn.edu.cumt.kjeval.kj.model.DemoMine;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 测评回放：按测试记录还原的状态与记录一致，并能被故障检测器判出对应故障。测试记录取自测评引擎实际写出的格式。 */
class TestReplayTest {
    private static final String BASE = "[{'region':18,'online':true,'points':["
            + "{'id':'T0','kind':'甲烷','unit':'%CH4','value':0.5,'status':0,'alarm':1.0,'cut':1.5,'restore':1.0}],"
            + "'relays':[{'id':'K1','power':true,'feed':true}]},"
            + "{'region':19,'online':true,'points':["
            + "{'id':'T3','kind':'甲烷','unit':'%CH4','value':0.5,'status':0,'alarm':1.0,'cut':1.5,'restore':1.0},"
            + "{'id':'JF1','kind':'局部通风机开停','unit':'','value':1,'status':0}],"
            + "'relays':[{'id':'K2','power':true,'feed':true},{'id':'K3','power':true,'feed':true,'fanLocked':false}]}]";

    private static JsonNode json(String s) throws Exception {
        return Json.MAPPER.readTree(s.replace('\'', '"'));
    }

    private static JsonNode point(JsonNode regions, String id) {
        for (JsonNode r : regions) {
            for (JsonNode p : r.path("points")) {
                if (p.path("id").asText().equals(id)) {
                    return p;
                }
            }
        }
        return null;
    }

    private static JsonNode relay(JsonNode regions, String id) {
        for (JsonNode r : regions) {
            for (JsonNode k : r.path("relays")) {
                if (k.path("id").asText().equals(id)) {
                    return k;
                }
            }
        }
        return null;
    }

    private static List<String> faults(TestReplay.Step s) {
        return new FaultDetector(FaultCatalog.load(), DemoMine.create("dev"))
                .detect(new FaultDetector.Input(s.regions(), s.links(), null, true, true)).stream()
                .map(h -> h.fault().id()).distinct().collect(Collectors.toList());
    }

    @Test
    void replaysLinkCutAndLocalInterlock() throws Exception {
        JsonNode steps = json("['18:43:48.559  链路故障服务：区域18链路断开（模拟线缆中断）',"
                + "'18:43:55.075  链路中断期间注入 T0 = 1.6%',"
                + "'18:43:55.144  断电器 K1 断电，执行时间 75ms（链路仍处于中断状态）',"
                + "'18:43:55.351  恢复安全浓度，K1 复电',"
                + "'18:43:55.354  恢复链路']");
        List<TestReplay.Step> r = TestReplay.build(json(BASE), steps, "T0");
        assertEquals(5, r.size());
        assertTrue(faults(r.get(0)).containsAll(List.of("F12", "F13")), "链路断开后分站不通、链路断开");
        assertEquals(1.6, point(r.get(1).regions(), "T0").path("value").asDouble(), 1e-9);
        assertFalse(relay(r.get(2).regions(), "K1").path("power").asBoolean());
        assertTrue(faults(r.get(2)).contains("F02"), "超限断电");
        assertTrue(relay(r.get(3).regions(), "K1").path("power").asBoolean());
        assertEquals(0.3, point(r.get(3).regions(), "T0").path("value").asDouble(), 1e-9);
        assertTrue(faults(r.get(4)).isEmpty(), "恢复后无故障：" + faults(r.get(4)));
        assertEquals(6516, Duration.between(r.get(0).t(), r.get(1).t()).toMillis());
    }

    @Test
    void replaysWindLockAndFeedFault() throws Exception {
        JsonNode e7 = json("['18:44:33.202  停止局部通风机 JF1','18:44:33.337  断电器 K2 断电，用时 136ms',"
                + "'18:44:33.338  局扇停转状态下 T3 = 3.2%',"
                + "'18:44:34.348  尝试启动局扇被拒绝：局部通风机已被闭锁，不能启动（甲烷未降到1.5%以下）',"
                + "'18:44:34.350  T3 降到 1.4%（低于局扇解锁浓度 1.5%）','18:44:35.358  局扇解锁并启动成功',"
                + "'18:44:36.370  K2 仍保持断电：甲烷 1.4% 未低于掘进工作面复电浓度 1.0%，超限闭锁未解除（符合表19）',"
                + "'18:44:36.436  甲烷降到 0.5% 后 K2 复电']");
        List<TestReplay.Step> r = TestReplay.build(json(BASE), e7, "T3");
        assertTrue(faults(r.get(0)).contains("F06"), "局扇停风");
        assertTrue(faults(r.get(3)).contains("F07"), "风电闭锁");
        assertFalse(relay(r.get(6).regions(), "K2").path("power").asBoolean(), "“仍保持断电”不改变状态");
        assertEquals(0.5, point(r.get(7).regions(), "T3").path("value").asDouble(), 1e-9, "“甲烷降到”沿用上一个测点");
        assertTrue(relay(r.get(7).regions(), "K2").path("power").asBoolean());

        JsonNode e9 = json("['18:44:38.971  模拟馈电传感器卡滞（断电后仍显示有电）','18:44:39.167  注入超限，K1 断电，馈电仍为有电']");
        List<TestReplay.Step> f = TestReplay.build(json(BASE), e9, "T0");
        assertTrue(faults(f.get(1)).contains("F11"), "断电后馈电仍有电，判馈电异常");
    }
}
