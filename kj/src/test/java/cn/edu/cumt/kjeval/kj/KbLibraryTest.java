package cn.edu.cumt.kjeval.kj;

import cn.edu.cumt.kjeval.kj.kb.ClauseCorpus;
import cn.edu.cumt.kjeval.kj.kb.KbLibrary;
import cn.edu.cumt.kjeval.kj.kb.KbModel;
import cn.edu.cumt.kjeval.kj.kb.RetrievalEval;
import cn.edu.cumt.kjeval.kj.kb.TextIndex;
import cn.edu.cumt.kjeval.kj.model.Table19;
import cn.edu.cumt.kjeval.kj.model.Thresholds;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 条款文本库、引用解析、处置预案、关系图与检索质量的回归测试。 */
class KbLibraryTest {
    private static final KbLibrary LIB = KbLibrary.shared();

    @Test
    void corpusIsChunkedByClause() {
        ClauseCorpus c = LIB.corpus();
        assertEquals(777, c.count("GZ2025") - c.all().stream().filter(x -> x.source().equals("GZ2025")
                && (x.key().startsWith("附录") || x.key().contains("表"))).count(), "规程正文应切出 777 条");
        assertEquals(127, c.count("FT2019") - (c.get("FT2019#附录") == null ? 0 : 1), "防突细则 127 条");
        ClauseCorpus.Clause a = c.get("GZ2025#183");
        assertTrue(a.path().contains("第四章 通 风"), "条款带标题路径：" + a.path());
        assertTrue(a.item("（八）").contains("每15天至少进行1次风电闭锁和甲烷电闭锁试验"));
        assertTrue(c.get("AQ6201P#5.7.17").text().contains("报批稿"));
        assertEquals("系统时钟误差", c.get("AQ6201P#5.7.17").title());
        assertTrue(c.get("N2021A#5").text().contains("超限时长超过5 分钟"));
    }

    @Test
    void referencesResolveToClauses() {
        ClauseCorpus c = LIB.corpus();
        assertEquals(List.of(new ClauseCorpus.Cite("GZ2025#183", "（七）"), new ClauseCorpus.Cite("GZ2025#184", "")),
                c.resolve("GZ2025", "第183条（七）、第184条（局扇风电闭锁、停风撤人断电）"));
        assertEquals(List.of(new ClauseCorpus.Cite("AQ6201P#5.5.2.2", "e)")), c.resolve("AQ6201P", "5.5.2.2 e）"));
        assertEquals("GZ2025#536-表19", c.resolve("GZ2025", "第536条表19").get(1).clauseId());
        assertEquals("N2021A#5", c.resolve("N2021A", "第五部分（…）").get(0).clauseId());
        assertTrue(c.resolve("GZ2025", "第999条").isEmpty());
        // 测评项依据文本中的引用（文件名之后的条号都归该文件）
        List<ClauseCorpus.Cite> f = LIB.findCitations("《煤矿安全规程》(2025)第527条：…；AQ 6201 报批稿第5.7.12条：…；第533条");
        assertEquals(List.of("GZ2025#527", "AQ6201P#5.7.12"), f.stream().map(ClauseCorpus.Cite::clauseId).toList(),
                "第533条跟在报批稿之后，不应被当成规程条文");
    }

    @Test
    void table19TranscriptionMatchesCodeThresholds() {
        Map<String, String> rows = Map.of("采煤工作面回风隅角", "GZ2025#536-表19-1", "采煤工作面回风巷", "GZ2025#536-表19-4",
                "采煤机", "GZ2025#536-表19-8", "掘进工作面", "GZ2025#536-表19-9", "掘进工作面回风流", "GZ2025#536-表19-10",
                "采区回风巷", "GZ2025#536-表19-20", "总回风巷", "GZ2025#536-表19-21");
        rows.forEach((loc, id) -> {
            Thresholds t = Table19.of(loc);
            String text = LIB.corpus().get(id).text();
            assertTrue(text.contains("报警浓度≥" + t.alarm() + "%"), id + " 报警浓度与 Table19 不一致：" + text);
            if (t.cut() != null) {
                assertTrue(text.contains("断电浓度≥" + t.cut() + "%"), id + " 断电浓度与 Table19 不一致：" + text);
                assertTrue(text.contains("复电浓度<" + t.restore() + "%"), id + " 复电浓度与 Table19 不一致：" + text);
            }
        });
    }

    @Test
    void playbooksAreCitedAndSelectable() {
        assertFalse(LIB.playbooks().isEmpty());
        for (KbModel.Playbook p : LIB.playbooks()) {
            LIB.resolve(p).forEach(s -> assertFalse(s.cites().isEmpty(), p.id() + " 的步骤没有解析到条款"));
        }
        assertEquals("PB-CH4", LIB.playbooksFor("001", "METHANE", null).get(0).id());
        assertEquals("PB-CO", LIB.playbooksFor("001", "CO", null).get(0).id());
        assertEquals("PB-COMM", LIB.playbooksFor("006", null, null).get(0).id());
        assertTrue(LIB.playbooksFor(null, null, "KB-FAN-001").stream().anyMatch(p -> p.id().equals("PB-FAN")));
    }

    @Test
    void graphLinksRulesToClausesAndActions() {
        var g = LIB.graph();
        assertTrue(g.neighbors("R:KB-FAN-001", "条款").stream().anyMatch(n -> n.id().equals("C:GZ2025#197")));
        assertTrue(g.neighbors("C:GZ2025#533", "预案").size() >= 2, "第533条应被多个预案引用");
        assertTrue(g.neighbors("C:GZ2025#536-表19", "规则").size() >= 1);
        assertTrue(g.neighbors("L:采煤工作面回风隅角", "条款").size() >= 3, "回风隅角应被多条条款提及");
        LIB.linkTestItem("X1", "测试", "AQ 6201 报批稿第5.7.17条");
        assertNotNull(g.get("T:X1"));
        assertEquals(1, g.neighbors("T:X1", "条款").size());
    }

    @Test
    void searchFindsClausesAndLocatesNumbers() {
        TextIndex.Result r = LIB.index().search("规程第193条", 5, Set.of("条款"), null);
        assertEquals("GZ2025#193", r.hits().get(0).doc().id());
        assertTrue(r.hits().get(0).exact());
        r = LIB.index().search("局扇停了恢复通风前检查什么", 5, Set.of("条款"), null);
        assertEquals("GZ2025#197", r.hits().get(0).doc().id(), "同义词：局扇→局部通风机");
        assertFalse(r.hits().get(0).marks().isEmpty(), "摘要应带高亮");
        r = LIB.index().search("年终奖金怎么发放", 5, Set.of("条款"), null);
        assertFalse(r.grounded(), "与煤矿安全无关的问题应提示依据不足");
    }

    @Test
    void retrievalQualityDoesNotRegress() {
        RetrievalEval.Report full = RetrievalEval.run(LIB, TextIndex.Mode.FULL);
        RetrievalEval.Report uni = RetrievalEval.run(LIB, TextIndex.Mode.UNIGRAM);
        assertTrue(full.hit5() >= 0.95, "Hit@5 = " + full.hit5());
        assertTrue(full.mrr() >= 0.80, "MRR = " + full.mrr());
        assertEquals(full.negatives(), full.rejected(), "负例应全部提示依据不足");
        assertTrue(full.mrr() > uni.mrr(), "二元组＋词典应优于单字基线");
        for (String set : List.of("kb/qrels.yaml", "kb/qrels-holdout.yaml")) {
            for (KbModel.Qrel q : KbLibrary.qrels(set)) {
                q.relevant().forEach(id -> assertNotNull(LIB.corpus().get(id), set + " 中标注的条款不存在：" + id));
            }
        }
    }
}
