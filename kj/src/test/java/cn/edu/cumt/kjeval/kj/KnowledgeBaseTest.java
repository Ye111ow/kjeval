package cn.edu.cumt.kjeval.kj;

import cn.edu.cumt.kjeval.kj.kb.Expr;
import cn.edu.cumt.kjeval.kj.kb.KnowledgeBase;
import cn.edu.cumt.kjeval.kj.kb.RuleTester;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 知识库“规则即代码”校验：全部规则能加载、索引完整、每条规则自带的回归样例全部通过；表达式解析器。 */
class KnowledgeBaseTest {
    @Test
    void everyRuleFileIsIndexedAndLoads() {
        KnowledgeBase kb = KnowledgeBase.load();
        File dir = new File("src/main/resources/kb/rules");
        Set<String> files = Arrays.stream(dir.list()).filter(f -> f.endsWith(".yaml")).collect(Collectors.toSet());
        Set<String> ids = kb.rules().stream().map(r -> r.id() + ".yaml").collect(Collectors.toSet());
        assertEquals(files, ids, "规则目录中的文件必须全部列入 index.yaml，且文件名与规则编号一致");
    }

    @Test
    void allRegressionSamplesPass() {
        List<RuleTester.Result> results = RuleTester.runAll(KnowledgeBase.load());
        List<String> failed = results.stream().filter(r -> !r.passed())
                .map(r -> r.ruleId() + "「" + r.test() + "」" + r.message()).toList();
        assertTrue(failed.isEmpty(), String.join("\n", failed));
        assertTrue(results.size() >= 25, "样例数 " + results.size());
    }

    @Test
    void expressionParsing() {
        Expr.Env env = (role, name, args) -> switch (name) {
            case "value" -> 1.2;
            case "avg" -> args[0];
            default -> Double.NaN;
        };
        assertEquals(1, Expr.parse("self.value >= 1.0 and not self.fault").eval(env));
        assertEquals(300, Expr.parse("self.avg(5m)").eval(env), "时长按秒换算");
        assertEquals(0, Expr.parse("self.slope(1m) >= 0.5").eval(env), "NaN 比较为假");
        assertEquals(1, Expr.parse("self.slope(1m) >= 0.5 or self.value > 1").eval(env));
        assertEquals(-1.4, Expr.parse("-(self.value + 0.2)").eval(env), 1e-9);
        Set<String> roles = new HashSet<>();
        Expr.roles(Expr.parse("corner.slope(1m) > 0 and return.value > 1"), roles);
        assertEquals(Set.of("corner", "return"), roles);
        assertThrows(IllegalArgumentException.class, () -> Expr.parse("self.value >="));
        assertThrows(IllegalArgumentException.class, () -> Expr.parse("self.avg(5x)"));
    }
}
