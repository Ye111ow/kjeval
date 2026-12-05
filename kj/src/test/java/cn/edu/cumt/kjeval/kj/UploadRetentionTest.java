package cn.edu.cumt.kjeval.kj;

import cn.edu.cumt.kjeval.kj.upload.UploadRetention;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 上传目录保留策略：只保留最近 N 次运行，不动其他文件。 */
class UploadRetentionTest {
    @Test
    void keepsNewestRunsOnly(@TempDir Path root) throws Exception {
        for (int i = 0; i < 12; i++) {
            Path run = root.resolve(String.format("202611%02d-120000-hostA", i + 1)).resolve("320311B0010000000001");
            Files.createDirectories(run);
            Files.writeString(run.resolve("x_SSSJ_20261101120000.TXT"), "||");
        }
        Files.writeString(root.resolve("说明.txt"), "不应被删除");
        assertEquals(2, UploadRetention.prune(root, 10));
        assertFalse(Files.exists(root.resolve("20261101-120000-hostA")), "最早的被清理");
        assertTrue(Files.exists(root.resolve("20261112-120000-hostA")), "最新的保留");
        assertTrue(Files.exists(root.resolve("说明.txt")), "非运行目录不动");
    }
}
