package cn.edu.cumt.kjeval.kj;

import cn.edu.cumt.kjeval.kj.center.AlarmBook;
import cn.edu.cumt.kjeval.kj.center.Events;
import cn.edu.cumt.kjeval.kj.center.Historian;
import cn.edu.cumt.kjeval.kj.center.Reports;
import cn.edu.cumt.kjeval.kj.model.DemoMine;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.protocol.Sample;
import cn.edu.cumt.kjeval.kj.protocol.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 历史库：原始值批量写入、5 分钟统计（AQ 6201 第5.7.14条）、分桶曲线、报警记录同步与查询、保存期限清理、在线备份。 */
class HistorianTest {
    private static Sample sample(RegionConfig r, long seq, long t, float t0) {
        int n = r.points().size();
        float[] v = new float[n];
        byte[] st = new byte[n];
        v[0] = t0;
        st[0] = (byte) (t0 >= 1.0f ? Status.ALARM : 0);
        for (int i = 1; i < n; i++) {
            v[i] = 0.3f;
        }
        return new Sample(seq, t, v, st, new byte[r.relays().size()]);
    }

    @Test
    void storesStatisticsRecordsAndBacksUp(@TempDir Path tmp) throws Exception {
        MineConfig mine = DemoMine.create("dev");
        RegionConfig r = mine.region(18);
        long base = 1_800_000_000_000L - Math.floorMod(1_800_000_000_000L, Historian.STAT_MS);
        try (Historian h = new Historian(mine, tmp.resolve("db"), 92, 730)) {
            // 10 分钟、每秒一条；T0 在第 0～299 秒为 0.5，第 300～599 秒线性升到 1.1
            for (int s = 0; s < 600; s++) {
                float v = s < 300 ? 0.5f : 0.5f + 0.6f * (s - 300) / 299f;
                h.sample(r, sample(r, s + 1, base + s * 1000L, v));
            }
            h.sample(r, sample(r, 601, base + 600_000L, 0.4f));   // 进入第三个 5 分钟，触发第二段统计写库
            h.flushRaw();
            List<Historian.Stat> st = h.stats(18, "T0", base, base + 900_000L);
            assertEquals(3, st.size(), "两个完整 5 分钟统计＋当前未满的一段");
            assertEquals(0.5, st.get(0).avg(), 1e-6);
            assertEquals(1.1, st.get(1).max(), 1e-3);
            assertEquals(base + 599_000L, st.get(1).maxT());
            List<Historian.Point> pts = h.series(18, "T0", base, base + 600_000L, 60);
            assertEquals(60, pts.size(), "600 个原始值按 10s 分桶为 60 点");
            assertTrue(pts.get(59).max() > pts.get(59).min());

            AlarmBook book = new AlarmBook(mine);
            Events ev = new Events();
            for (int s = 0; s < 600; s++) {
                book.onSample(18, sample(r, s + 1, base + s * 1000L, s < 300 ? 0.5f : 0.5f + 0.6f * (s - 300) / 299f), base + s * 1000L, ev);
            }
            h.syncRecords(book.all());
            List<Historian.Rec> recs = h.records(List.of("001"), base, base + 600_000L);
            assertEquals(1, recs.size(), "T0 超过 1.0% 的报警记录");
            assertEquals("T0", recs.get(0).target());
            h.op("zhangsan", "值班员", "HANDLE", "#1", "原因：测试", true, "127.0.0.1");
            assertEquals(1, h.ops(0, Long.MAX_VALUE).size());

            Path bak = h.backup(tmp.resolve("bak/history.zip"));
            assertTrue(Files.size(bak) > 0);
            assertEquals(601L * r.points().size(), h.counts().get("samples"), "每条采样的每个测点一行");
            int removed = h.cleanup(base + 93L * 86_400_000L);
            assertTrue(removed >= 601, "超过 92 天的原始值被清理");
            assertEquals(1, h.records(List.of("001"), base, base + 600_000L).size(), "记录保存 730 天，未被清理");
        }
    }

    @Test
    void dailyReportsFollowAq6201(@TempDir Path tmp) throws Exception {
        MineConfig mine = DemoMine.create("dev");
        RegionConfig r = mine.region(18);
        long base = 1_800_000_000_000L - Math.floorMod(1_800_000_000_000L, Historian.STAT_MS);
        try (Historian h = new Historian(mine, tmp.resolve("db"), 92, 730)) {
            AlarmBook book = new AlarmBook(mine);
            Events ev = new Events();
            for (int s = 0; s < 600; s++) {
                float v = s >= 100 && s < 160 ? 1.2f : 0.5f;
                Sample x = sample(r, s + 1, base + s * 1000L, v);
                h.sample(r, x);
                book.onSample(18, x, base + s * 1000L, ev);
            }
            h.syncRecords(book.all());
            var analog = Reports.build("analog", h, mine, base, base + 600_000L, null);
            assertEquals(14, analog.columns().size(), "第5.6.14.1条列项");
            List<String> t0 = analog.rows().stream().filter(x -> x.get(1).startsWith("T0 ")).findFirst().orElseThrow();
            assertEquals("1", t0.get(8), "报警次数");
            assertEquals("1分00秒", t0.get(9), "累计报警时间");
            assertTrue(t0.get(7).startsWith("1.20"), "最大值及时刻");
            var alarm = Reports.build("alarm", h, mine, base, base + 600_000L, null);
            assertEquals(1, alarm.rows().size());
            String csv = Reports.csv(alarm);
            assertTrue(csv.startsWith("\uFEFF") && csv.contains("措施及采取措施时刻"));
            assertTrue(Reports.html(analog, "演示矿井").contains("打印时间"));
            var stats = Reports.build("stats", h, mine, base, base + 600_000L, "18/T0");
            assertEquals(2, stats.rows().size(), "两个 5 分钟统计时段");
        }
    }
}
