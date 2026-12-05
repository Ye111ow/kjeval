package cn.edu.cumt.kjeval.kj.upload;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * 上传目录保留策略：每次启动在上传根目录下新建“时间戳-主机”子目录，只保留最近 keep 个，更早的整目录删除，
 * 避免长期运行后磁盘被占满。只处理根目录下名称以 8 位日期开头的子目录，不会误删其他文件。
 */
public final class UploadRetention {
    private UploadRetention() {
    }

    /** @return 删除的目录数 */
    public static int prune(Path root, int keep) throws IOException {
        if (!Files.isDirectory(root)) {
            return 0;
        }
        List<Path> runs;
        try (Stream<Path> s = Files.list(root)) {
            runs = s.filter(Files::isDirectory).filter(p -> p.getFileName().toString().matches("\\d{8}-\\d{6}-host[AB]"))
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed()).toList();
        }
        int removed = 0;
        for (int i = keep; i < runs.size(); i++) {
            try (Stream<Path> w = Files.walk(runs.get(i))) {
                for (Path p : w.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
            removed++;
        }
        return removed;
    }
}
