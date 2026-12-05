package cn.edu.cumt.kjeval.eval.lock;

import cn.edu.cumt.kjeval.common.Json;
import com.fasterxml.jackson.core.type.TypeReference;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 闭锁测试台账（《煤矿安全规程》(2025)第531条要求定期测试，第533条要求处理过程和结果记录备案）。
 * 每次执行用例追加一条记录，保存为 JSON 文件；按用例的测试周期计算下次应测日期和到期状态。
 * 台账只记录本平台实际执行的测试，不预置任何历史记录。
 */
public final class LockLedger {
    /** 提前多少天提示“即将到期”。 */
    public static final int DUE_SOON_DAYS = 3;
    private static final long DAY = 86_400_000L;

    /** 台账中的一条记录。 */
    public record Entry(String caseId, String kind, int region, String description, int periodDays, long at,
                        boolean passed, long cutMs, long restoreMs, String executor) {
    }

    /** 某条用例在某时刻的台账状态。 */
    public record Status(LockMatrix.LockCase lockCase, Entry last, long nextDue, String state, int tests) {
    }

    private final Path file;
    private final List<Entry> entries = new ArrayList<>();

    public LockLedger(Path file) throws IOException {
        this.file = file;
        if (Files.exists(file)) {
            entries.addAll(Json.MAPPER.readValue(file.toFile(), new TypeReference<List<Entry>>() {
            }));
        }
    }

    public Path file() {
        return file;
    }

    public synchronized List<Entry> entries() {
        return List.copyOf(entries);
    }

    public synchronized void append(LockMatrix.CaseResult r, LockMatrix.LockCase k, String executor) throws IOException {
        entries.add(new Entry(r.id(), r.kind(), r.region(), r.description(), k.periodDays(), r.at(), r.passed(), r.cutMs(),
                r.restoreMs(), executor));
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.writeString(file, Json.pretty(entries));
    }

    /** 计算每条用例的台账状态：未测试、上次不合格、已逾期、即将到期、正常。 */
    public synchronized List<Status> status(List<LockMatrix.LockCase> cases, long now) {
        List<Status> out = new ArrayList<>();
        for (LockMatrix.LockCase k : cases) {
            List<Entry> mine = entries.stream().filter(e -> e.caseId().equals(k.id())).toList();
            Optional<Entry> last = mine.stream().max(Comparator.comparingLong(Entry::at));
            if (last.isEmpty()) {
                out.add(new Status(k, null, 0, "未测试", 0));
                continue;
            }
            Entry e = last.get();
            long due = e.at() + k.periodDays() * DAY;
            String state;
            if (!e.passed()) {
                state = "上次不合格";
            } else if (now > due) {
                state = "已逾期";
            } else if (due - now <= DUE_SOON_DAYS * DAY) {
                state = "即将到期";
            } else {
                state = "正常";
            }
            out.add(new Status(k, e, due, state, mine.size()));
        }
        return out;
    }
}
