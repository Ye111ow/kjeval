package cn.edu.cumt.kjeval.eval;

import cn.edu.cumt.kjeval.eval.harness.UploadValidator;
import cn.edu.cumt.kjeval.kj.center.AlarmBook;
import cn.edu.cumt.kjeval.kj.center.RealtimeStore;
import cn.edu.cumt.kjeval.kj.model.DemoMine;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.upload.UploadWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 中心站按 138 号文生成的文件，应能通过平台的合规检查（生成与检查两侧独立实现，互相印证）。 */
class UploadRoundTripTest {
    @Test
    void generatedFilesPassValidator(@TempDir Path tmp) throws Exception {
        MineConfig mine = DemoMine.create("dev").withUploadDir(tmp.toString());
        UploadWriter w = new UploadWriter(mine);
        RealtimeStore store = new RealtimeStore(mine);
        AlarmBook book = new AlarmBook(mine);
        long t = 1_790_000_000_000L;
        w.writeCddy(t);
        for (int i = 0; i < 3; i++) {
            w.writeSssj(t + i * 10_000L, store);
            w.writeYcbj(t + i * 10_000L, book);
        }
        UploadValidator.Result r = UploadValidator.validate(w.dir(), mine);
        assertEquals(0, r.violations(), String.join("\n", r.notes()));
        assertEquals(3, r.sssjFiles());
        Path cddy = Files.list(w.dir()).filter(p -> p.toString().contains("_CDDY_")).findFirst().orElseThrow();
        String text = new String(Files.readAllBytes(cddy), Charset.forName("GBK"));
        assertTrue(text.startsWith("KJEval-SIM;煤矿安全监控系统;"));
        assertTrue(text.endsWith("～||"));
    }
}
