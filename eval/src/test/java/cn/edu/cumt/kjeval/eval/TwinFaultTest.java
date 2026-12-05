package cn.edu.cumt.kjeval.eval;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.eval.twin.FaultCatalog;
import cn.edu.cumt.kjeval.eval.twin.FaultDetector;
import cn.edu.cumt.kjeval.kj.model.DemoMine;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 巷道三维孪生的故障目录与判定：目录完整、各判定方式都有实现，典型数据能判出对应故障且正常数据不误报。 */
class TwinFaultTest {
    private static final FaultCatalog CAT = FaultCatalog.load();

    private static JsonNode json(String s) throws Exception {
        return Json.MAPPER.readTree(s.replace('\'', '"'));
    }

    private static Set<String> ids(List<FaultDetector.Hit> hits) {
        return hits.stream().map(h -> h.fault().id() + "@" + h.target()).collect(Collectors.toSet());
    }

    private static final String NORMAL = "[{'region':18,'station':'01','online':true,'points':["
            + "{'id':'T0','name':'回风隅角甲烷','kind':'甲烷','unit':'%CH4','location':'回风隅角','value':0.5,'status':0,'alarm':1.0,'cut':1.5},"
            + "{'id':'T2','name':'回风巷甲烷','kind':'甲烷','unit':'%CH4','location':'回风巷','value':0.4,'status':0,'alarm':1.0,'cut':1.0},"
            + "{'id':'FS1','name':'回风巷风速','kind':'风速','unit':'m/s','location':'回风巷','value':1.6,'status':0},"
            + "{'id':'CO1','name':'回风巷一氧化碳','kind':'一氧化碳','unit':'ppm','location':'回风巷','value':3,'status':0,'alarm':24}],"
            + "'relays':[{'id':'K1','name':'工作面断电器','power':true,'feed':true,'fanLocked':false}]},"
            + "{'region':19,'station':'02','online':true,'points':["
            + "{'id':'JF1','name':'局部通风机开停','kind':'局部通风机开停','unit':'','location':'掘进工作面','value':1,'status':0}],"
            + "'relays':[{'id':'K3','name':'局部通风机控制','power':true,'feed':true,'fanLocked':false}]},"
            + "{'region':20,'station':'03','online':true,'points':[],'relays':[{'id':'K4','name':'变电所馈出开关','power':true,'feed':true}]}]";

    @Test
    void catalogIsCompleteAndEveryTypeImplemented() throws Exception {
        assertEquals(20, CAT.all().size());
        assertEquals(20, CAT.all().stream().map(FaultCatalog.Fault::id).distinct().count());
        for (FaultCatalog.Fault f : CAT.all()) {
            assertFalse(f.feedback().isBlank(), f.id() + " 缺少三维反馈说明");
            assertFalse(f.action().isBlank(), f.id() + " 缺少处置要点");
        }
        // 空数据下每种判定方式都能执行（未实现的类型会抛出异常）
        FaultDetector d = new FaultDetector(CAT, DemoMine.create("dev"));
        assertTrue(d.detect(new FaultDetector.Input(json("[]"), json("[]"), json("[]"), true, true)).isEmpty());
        assertTrue(d.detect(new FaultDetector.Input(json(NORMAL), json("[{'region':18,'down':false,'frozen':false,'latencyMs':0,"
                + "'bandwidthBps':0,'pendingFaults':0}]"), json("[]"), true, true)).isEmpty(), "正常数据不应判出故障");
    }

    @Test
    void detectsTypicalFaults() throws Exception {
        String bad = NORMAL
                .replace("'value':0.5,'status':0,'alarm':1.0,'cut':1.5", "'value':1.6,'status':3,'alarm':1.0,'cut':1.5")   // T0 1.6%
                .replace("'value':0.4,'status':0,'alarm':1.0,'cut':1.0", "'value':1.2,'status':129,'alarm':1.0,'cut':1.0") // T2 断线
                .replace("'value':1.6,'status':0}", "'value':0.1,'status':0}")                                          // 风速 0.1
                .replace("'value':3,'status':0", "'value':30,'status':0")                                               // CO 30ppm
                .replace("'id':'K1','name':'工作面断电器','power':true,'feed':true", "'id':'K1','name':'工作面断电器','power':false,'feed':true")
                .replace("'value':1,'status':0}", "'value':0,'status':0}")                                              // 局扇停
                .replace("'fanLocked':false}]},{'region':20,'station':'03','online':true", "'fanLocked':true}]},{'region':20,'station':'03','online':false");
        JsonNode links = json("[{'region':18,'down':true,'frozen':false,'latencyMs':0,'bandwidthBps':0,'pendingFaults':0},"
                + "{'region':19,'down':false,'frozen':false,'latencyMs':300,'jitterMs':200,'bandwidthBps':2400,'pendingFaults':6}]");
        JsonNode kb = json("[{'rule':'KB-OUT-001','name':'突出组合','region':18,'binding':'区域18 self=T1','end':0,'level':'报警','evidence':'x'},"
                + "{'rule':'KB-CH4-001','name':'分级','region':18,'binding':'区域18 self=T0','end':0,'level':'断电','evidence':'x'},"
                + "{'rule':'KB-DQ-003','name':'恒值','region':19,'binding':'区域19 self=T3','end':0,'level':'提示','evidence':'x'}]");
        List<FaultDetector.Hit> hits = new FaultDetector(CAT, DemoMine.create("dev")).detect(new FaultDetector.Input(json(bad), links, kb, true, false));
        Set<String> got = ids(hits);
        for (String want : List.of("F01@T0", "F02@K1", "F03@CO1", "F05@FS1", "F06@JF1", "F07@K3", "F08@T2", "F11@K1", "F12@ST",
                "F13@LINK", "F15@LINK", "F16@LINK", "F17@LINK", "F18@B", "F19@T1", "F20@T3")) {
            assertTrue(got.contains(want), "应判出 " + want + "，实际 " + got);
        }
        assertFalse(got.contains("F01@T2"), "传感器断线时不按数值判超限");
        assertFalse(got.contains("F20@T0"), "甲烷分级规则已由 F01/F02 显示，不重复");
        assertEquals("critical", hits.get(0).fault().level(), "按严重程度排序");
    }

    @Test
    void detectsTemperatureOverRangeCalibrationAndFrozenLink() throws Exception {
        String data = NORMAL
                .replace("'value':0.5,'status':0,'alarm':1.0,'cut':1.5", "'value':0.5,'status':8,'alarm':1.0,'cut':1.5")   // T0 超量程
                .replace("'value':0.4,'status':0,'alarm':1.0,'cut':1.0", "'value':0.4,'status':4,'alarm':1.0,'cut':1.0")   // T2 标校
                .replace("{'id':'FS1'", "{'id':'WD1','name':'回风巷温度','kind':'温度','unit':'℃','location':'回风巷','value':31.5,'status':0},{'id':'FS1'");
        JsonNode links = json("[{'region':18,'down':false,'frozen':true,'latencyMs':0,'bandwidthBps':0,'pendingFaults':0}]");
        Set<String> got = ids(new FaultDetector(CAT, DemoMine.create("dev")).detect(new FaultDetector.Input(json(data), links, json("[]"), true, true)));
        for (String want : List.of("F04@WD1", "F09@T0", "F10@T2", "F14@LINK")) {
            assertTrue(got.contains(want), "应判出 " + want + "，实际 " + got);
        }
        assertFalse(got.contains("F01@T0"), "超量程时不按数值判超限");
    }
}
