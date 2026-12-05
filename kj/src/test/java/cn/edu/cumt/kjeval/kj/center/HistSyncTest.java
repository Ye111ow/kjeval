package cn.edu.cumt.kjeval.kj.center;

import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.common.Wire;
import cn.edu.cumt.kjeval.kj.model.DemoMine;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.protocol.Sample;
import cn.edu.cumt.kjeval.kj.protocol.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 历史库主备同步与一致性校验：增量复制（含记录与操作记录）、断点续拉、主备回切不重复、对端库重建、被改动与被删除的历史值能被发现并恢复。
 * 对端调用经平台报文格式（Wire）编码再解码，与网络传输时的序列化一致。
 */
class HistSyncTest {
    private static final long BASE = 1_800_000_000_000L - Math.floorMod(1_800_000_000_000L, HistSync.SLOT_MS);

    private static Sample sample(RegionConfig r, long seq, long t, float v0) {
        int n = r.points().size();
        float[] v = new float[n];
        byte[] st = new byte[n];
        v[0] = v0;
        st[0] = (byte) (v0 >= 1.0f ? Status.ALARM : 0);
        for (int i = 1; i < n; i++) {
            v[i] = i == 1 ? Float.NaN : 0.3f;   // 第 2 个测点为无效值，检验 NaN 的传输与比对
        }
        return new Sample(seq, t, v, st, new byte[r.relays().size()]);
    }

    /** 以工作主机 h 为对端：请求与应答都经 Wire 编码、解码。 */
    private static HistSync.Peer peerOf(AtomicReference<Historian> h) {
        return req -> {
            try {
                Packet in = roundTrip(req);
                Packet out = switch (in.op()) {
                    case "HIST_PULL" -> HistSync.servePull(h.get(), in);
                    case "HIST_DIGEST" -> HistSync.serveDigest(h.get(), in);
                    case "HIST_ROWS" -> HistSync.serveRows(h.get(), in);
                    default -> Packet.error("未知操作");
                };
                return roundTrip(out);
            } catch (Exception e) {
                return null;
            }
        };
    }

    private static Packet roundTrip(Packet p) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        Wire.write(new DataOutputStream(b), p);
        return Wire.read(new DataInputStream(new ByteArrayInputStream(b.toByteArray())));
    }

    private static void feed(Historian h, RegionConfig r, int fromSec, int toSec) {
        for (int s = fromSec; s < toSec; s++) {
            h.sample(r, sample(r, s + 1, BASE + s * 1000L, s % 300 < 150 ? 0.5f : 1.2f));
        }
        h.flushRaw();
    }

    private static long count(Historian h) throws Exception {
        return h.counts().get("samples");
    }

    private static void assertStatsEqual(Historian a, Historian b) throws Exception {
        List<Historian.Stat> x = a.stats(18, "T0", BASE, BASE + 3_600_000L);
        List<Historian.Stat> y = b.stats(18, "T0", BASE, BASE + 3_600_000L);
        assertEquals(x.size(), y.size(), "统计值段数");
        for (int i = 0; i < x.size(); i++) {
            assertEquals(x.get(i).avg(), y.get(i).avg(), 1e-6);
            assertEquals(x.get(i).max(), y.get(i).max(), 1e-6);
            assertEquals(x.get(i).maxT(), y.get(i).maxT());
            assertEquals(x.get(i).n(), y.get(i).n());
        }
    }

    @Test
    void replicatesIncrementallyAndSurvivesRestart(@TempDir Path tmp) throws Exception {
        MineConfig mine = DemoMine.create("dev");
        RegionConfig r = mine.region(18);
        int pts = r.points().size();
        AtomicReference<Historian> a = new AtomicReference<>(new Historian(mine, tmp.resolve("A"), 92, 730).origin('A'));
        Historian b = new Historian(mine, tmp.resolve("B"), 92, 730).origin('B');
        HistSync sync = new HistSync(b, peerOf(a), new Events());
        try {
            feed(a.get(), r, 0, 1200);                                   // 20 分钟
            a.get().op("diaodu", "调度主任", "REMOTE_CONTROL", "18/K1", "遥控断电", true, "127.0.0.1");
            AlarmBook book = new AlarmBook(mine);
            Events ev = new Events();
            for (int s = 0; s < 400; s++) {
                book.onSample(18, sample(r, s + 1, BASE + s * 1000L, s < 200 ? 0.5f : 1.3f), BASE + s * 1000L, ev);
            }
            a.get().syncRecords(book.all());

            int n = sync.pull();
            assertEquals(1200 * pts, n, "首次拉取应得到全部原始值（多批）");
            assertEquals(count(a.get()), count(b));
            assertEquals(a.get().digest(BASE, BASE + 1_200_000L, HistSync.SLOT_MS), b.digest(BASE, BASE + 1_200_000L, HistSync.SLOT_MS),
                    "两库各时间段摘要一致");
            assertEquals(1, b.ops(0, Long.MAX_VALUE).size(), "操作记录随之复制");
            assertEquals("diaodu", b.ops(0, Long.MAX_VALUE).get(0).user());
            assertEquals(a.get().records(List.of(), 0, Long.MAX_VALUE).size(), b.records(List.of(), 0, Long.MAX_VALUE).size(), "报警记录随之复制");
            assertStatsEqual(a.get(), b);

            assertEquals(0, sync.pull(), "已追平时不再传输原始值");
            feed(a.get(), r, 1200, 1260);
            assertEquals(60 * pts, sync.pull(), "只拉取新增部分");

            // 备机重启：拉取位置已随数据一起提交，重启后不重拉
            b.close();
            b = new Historian(mine, tmp.resolve("B"), 92, 730).origin('B');
            sync = new HistSync(b, peerOf(a), new Events());
            assertEquals(0, sync.pull(), "重启后从已提交的位置继续");
            assertEquals(count(a.get()), count(b));

            // 工作主机的库重建（标识改变）：从头拉取，按自然键写入，不产生重复行
            a.get().close();
            a.set(new Historian(mine, tmp.resolve("A2"), 92, 730).origin('A'));
            feed(a.get(), r, 1200, 1300);
            assertEquals(100 * pts, sync.pull(), "新库的全部原始值都被拉取");
            assertEquals(1300L * pts, count(b), "与已有数据重叠的部分不重复");
        } finally {
            a.get().close();
            b.close();
        }
    }

    @Test
    void failbackDoesNotDuplicateAndOldPrimaryCatchesUp(@TempDir Path tmp) throws Exception {
        MineConfig mine = DemoMine.create("dev");
        RegionConfig r = mine.region(18);
        int pts = r.points().size();
        AtomicReference<Historian> a = new AtomicReference<>(new Historian(mine, tmp.resolve("A"), 92, 730).origin('A'));
        AtomicReference<Historian> b = new AtomicReference<>(new Historian(mine, tmp.resolve("B"), 92, 730).origin('B'));
        try {
            feed(a.get(), r, 0, 600);
            new HistSync(b.get(), peerOf(a), new Events()).pull();       // B 备用，复制 A
            feed(a.get(), r, 600, 605);                                   // A 故障前最后 5s，B 未来得及复制
            // A 故障，B 接管：分站续传补来的数据与已复制的部分重叠
            feed(b.get(), r, 598, 900);
            // A 恢复后作为备用，从 B 追赶
            HistSync back = new HistSync(a.get(), peerOf(b), new Events());
            back.pull();
            assertEquals(900L * pts, count(a.get()), "A 补齐了停机期间的数据，重叠部分不重复");
            assertEquals(900L * pts, count(b.get()));
            HistSync.Verify v = back.verify(BASE, BASE + 1_200_000L, true);
            assertEquals(0, v.mismatched(), v.summary());
        } finally {
            a.get().close();
            b.get().close();
        }
    }

    @Test
    void workingHostBackfillsMissingWithoutTakingStandbyValues(@TempDir Path tmp) throws Exception {
        MineConfig mine = DemoMine.create("dev");
        RegionConfig r = mine.region(18);
        int pts = r.points().size();
        AtomicReference<Historian> a = new AtomicReference<>(new Historian(mine, tmp.resolve("A"), 92, 730).origin('A'));
        AtomicReference<Historian> b = new AtomicReference<>(new Historian(mine, tmp.resolve("B"), 92, 730).origin('B'));
        try {
            feed(a.get(), r, 0, 600);
            new HistSync(b.get(), peerOf(a), new Events()).pull();
            feed(b.get(), r, 600, 700);                                   // B 曾作为工作主机运行 100s，A 停机
            try (Connection c = DriverManager.getConnection("jdbc:h2:file:" + tmp.resolve("B").toAbsolutePath().resolve("history"), "sa", "");
                 Statement s = c.createStatement()) {
                assertEquals(1, s.executeUpdate("UPDATE samples SET v=0.1 WHERE region=18 AND point='T0' AND t=" + (BASE + 100_000L)));
            }
            // 两机都重启后 A 先启动成为工作主机：从 B 补回停机期间的数据，但不采用 B 上被改动的值
            Events ev = new Events();
            HistSync back = new HistSync(a.get(), peerOf(b), ev);
            assertEquals(100 * pts, back.backfill(), "只补入本机缺少的 100s 数据");
            assertEquals(700L * pts, count(a.get()));
            assertEquals(0.5, a.get().rows(BASE + 100_000L, BASE + 101_000L).stream().filter(x -> x.point().equals("T0")).findFirst().orElseThrow().v(), 1e-6, "本机已有的值不被对端覆盖");
            assertEquals(0, back.backfill(), "补齐后再补为 0");
            assertTrue(ev.since(0).stream().anyMatch(e -> e.text().contains("补回")));
            HistSync.Verify v = back.verify(BASE, BASE + 1_200_000L, false);
            assertEquals(1, v.changed(), "工作主机只比对，发现备用主机上被改动的 1 条：" + v.summary());
            assertEquals(0, v.missing());
        } finally {
            a.get().close();
            b.get().close();
        }
    }

    @Test
    void restartContinuesRecordIdsAndClosesOrphans(@TempDir Path tmp) throws Exception {
        MineConfig mine = DemoMine.create("dev");
        RegionConfig r = mine.region(18);
        try (Historian h = new Historian(mine, tmp.resolve("A"), 92, 730).origin('A')) {
            feed(h, r, 0, 300);
            feed(h, r, 900, 960);                                        // 10 分钟后的另一次运行，不应把旧记录拖到这里
            AlarmBook before = new AlarmBook(mine);
            Events ev = new Events();
            for (int s = 0; s < 300; s++) {                               // 后 150s 超限，运行停止时报警仍未结束
                before.onSample(18, sample(r, s + 1, BASE + s * 1000L, s < 150 ? 0.5f : 1.2f), BASE + s * 1000L, ev);
            }
            h.syncRecords(before.all());
            long maxId = h.maxRecordId();
            assertTrue(maxId > 0);
            assertTrue(h.records(List.of(), 0, Long.MAX_VALUE).stream().anyMatch(x -> x.end() == 0), "停止前有未结束的记录");

            // 重启：新的报警台账从库中最大编号之后继续，库里遗留的未结束记录按最后一条采样的时刻结束
            AlarmBook after = new AlarmBook(mine);
            after.seedIds(maxId);
            assertEquals(maxId, after.all().stream().mapToLong(x -> x.id).max().orElse(maxId));
            int closed = h.closeOrphans(Set.of(), BASE + 10 * 3_600_000L);
            assertTrue(closed > 0);
            for (Historian.Rec x : h.records(List.of(), 0, Long.MAX_VALUE)) {
                assertTrue(x.end() > 0, "全部记录已结束");
                assertTrue(x.end() <= BASE + 299_000L, "结束时刻不晚于停止前最后一条采样");
            }
            for (int s = 0; s < 5; s++) {
                after.onSample(18, sample(r, s + 1, BASE + 3_600_000L + s * 1000L, 1.2f), BASE + 3_600_000L + s * 1000L, ev);
            }
            assertTrue(after.all().stream().allMatch(x -> x.id > maxId), "新记录编号接在旧记录之后，不覆盖");
        }
    }

    @Test
    void upgradesOldDatabaseBeforeReplicating(@TempDir Path tmp) throws Exception {
        MineConfig mine = DemoMine.create("dev");
        // 按升级前的表结构建库：原始值无版本号且有一条重复、记录无版本号、操作记录无来源
        try (Connection c = DriverManager.getConnection("jdbc:h2:file:" + tmp.resolve("A").toAbsolutePath().resolve("history"), "sa", "");
             Statement s = c.createStatement()) {
            s.execute("CREATE TABLE samples(region INT, point VARCHAR(16), t BIGINT, v REAL, st TINYINT)");
            s.execute("INSERT INTO samples VALUES(18,'T0'," + BASE + ",0.5,0),(18,'T0'," + BASE + ",0.5,0),(18,'T0'," + (BASE + 1000) + ",0.6,0)");
            s.execute("CREATE TABLE records(id BIGINT PRIMARY KEY, region INT, target VARCHAR(16), name VARCHAR(64), code VARCHAR(4),"
                    + " kind VARCHAR(16), start_t BIGINT, end_t BIGINT, maxv DOUBLE, maxt BIGINT, avgv DOUBLE, alarm_th DOUBLE, release_th DOUBLE,"
                    + " cause VARCHAR(200), measure VARCHAR(400), handler VARCHAR(32), handled_t BIGINT)");
            s.execute("INSERT INTO records VALUES(7,18,'T0','回风隅角甲烷','001','报警'," + BASE + "," + (BASE + 5000) + ",1.2," + BASE
                    + ",1.1,1.0,1.0,'','','',0)");
            s.execute("CREATE TABLE oplog(id BIGINT AUTO_INCREMENT PRIMARY KEY, t BIGINT, username VARCHAR(32), role VARCHAR(16),"
                    + " op VARCHAR(32), target VARCHAR(64), detail VARCHAR(400), ok BOOLEAN, addr VARCHAR(64))");
            s.execute("INSERT INTO oplog(t, username, role, op, target, detail, ok, addr) VALUES(" + BASE + ",'admin','系统管理员','BACKUP','','',TRUE,'127.0.0.1')");
        }
        AtomicReference<Historian> a = new AtomicReference<>(new Historian(mine, tmp.resolve("A"), 92, 730).origin('A'));
        AtomicReference<Historian> b = new AtomicReference<>(new Historian(mine, tmp.resolve("B"), 92, 730).origin('B'));
        try {
            assertEquals(2L, count(a.get()), "重复的原始值在升级时去掉");
            new HistSync(b.get(), peerOf(a), new Events()).pull();
            assertEquals(2L, count(b.get()));
            assertEquals(1, b.get().records(List.of(), 0, Long.MAX_VALUE).size(), "升级前的记录也被复制");
            assertEquals(1, b.get().ops(0, Long.MAX_VALUE).size(), "升级前的操作记录也被复制");
            // 回切：A 从 B 拉取，A 自己的旧操作记录不会再被插入一遍
            new HistSync(a.get(), peerOf(b), new Events()).pull();
            assertEquals(1, a.get().ops(0, Long.MAX_VALUE).size(), "回切后操作记录不重复");
            assertEquals(1, a.get().records(List.of(), 0, Long.MAX_VALUE).size());
        } finally {
            a.get().close();
            b.get().close();
        }
    }

    @Test
    void detectsAndRestoresModifiedOrDeletedHistory(@TempDir Path tmp) throws Exception {
        MineConfig mine = DemoMine.create("dev");
        RegionConfig r = mine.region(18);
        AtomicReference<Historian> a = new AtomicReference<>(new Historian(mine, tmp.resolve("A"), 92, 730).origin('A'));
        Historian b = new Historian(mine, tmp.resolve("B"), 92, 730).origin('B');
        Events ev = new Events();
        HistSync sync = new HistSync(b, peerOf(a), ev);
        try {
            feed(a.get(), r, 0, 1800);                                    // 30 分钟，3 个校验时间段
            sync.pull();
            // 绕过程序直接改库：把第 2 段中一个 1.2% 的值改成 0.4%，再删掉第 3 段的 3 条
            try (Connection c = DriverManager.getConnection("jdbc:h2:file:" + tmp.resolve("B").toAbsolutePath().resolve("history"), "sa", "");
                 Statement s = c.createStatement()) {
                assertEquals(1, s.executeUpdate("UPDATE samples SET v=0.4 WHERE region=18 AND point='T0' AND t=" + (BASE + 760_000L)));
                assertEquals(1, s.executeUpdate("UPDATE samples SET v=0.4 WHERE region=18 AND point='T0' AND t=" + (BASE + 160_000L)));
                assertEquals(3, s.executeUpdate("DELETE FROM samples WHERE region=18 AND point='T0' AND t IN (" + (BASE + 1_300_000L) + ","
                        + (BASE + 1_301_000L) + "," + (BASE + 1_302_000L) + ")"));
            }
            HistSync.Verify check = sync.verify(BASE, BASE + 1_800_000L, false);
            assertEquals(3, check.slots());
            assertEquals(3, check.mismatched(), check.summary());
            assertEquals(2, check.changed());
            assertEquals(3, check.missing());
            HistSync.Verify fix = sync.verify(BASE, BASE + 1_800_000L, true);
            assertEquals(2, fix.changed());
            assertTrue(ev.since(0).stream().anyMatch(e -> e.text().contains("5.6.6")), "被改动的值写入事件");
            HistSync.Verify after = sync.verify(BASE, BASE + 1_800_000L, false);
            assertEquals(0, after.mismatched(), "恢复后与工作主机一致：" + after.summary());
            assertStatsEqual(a.get(), b);
        } finally {
            a.get().close();
            b.close();
        }
    }
}
