package cn.edu.cumt.kjeval.kj.center;

import cn.edu.cumt.kjeval.kj.model.DemoMine;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.protocol.Sample;
import cn.edu.cumt.kjeval.kj.protocol.Status;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 关键记录加密存档（AQ 6201—2019 第5.5.4.2条、第5.6.6条）：只存 001/002/003 三类记录，按阶段存快照；密文中看不到明文；
 * 私钥核查与记录表一致；直接改记录表、删除存档条目、伪造条目并重算整条链、用错私钥，各自能被发现。
 */
class SealedArchiveTest {
    private static final long BASE = 1_800_000_000_000L;

    private static Sample sample(RegionConfig r, long seq, long t, float v0, boolean power) {
        int n = r.points().size();
        float[] v = new float[n];
        byte[] st = new byte[n];
        v[0] = v0;
        st[0] = (byte) (v0 >= 1.0f ? Status.ALARM : 0);
        for (int i = 1; i < n; i++) {
            v[i] = 0.3f;
        }
        byte[] relays = new byte[r.relays().size()];
        for (int k = 0; k < relays.length; k++) {
            relays[k] = (byte) (power ? Status.RELAY_POWER | Status.RELAY_FEED : 0);
        }
        return new Sample(seq, t, v, st, relays);
    }

    private static Connection open(Path dir) throws Exception {
        return DriverManager.getConnection("jdbc:h2:file:" + dir.toAbsolutePath().resolve("history"), "sa", "");
    }

    @Test
    void sealsKeyRecordsAndDetectsTampering(@TempDir Path tmp) throws Exception {
        MineConfig mine = DemoMine.create("dev");
        RegionConfig r = mine.region(18);
        KeyPair kp = SealedArchive.generate();
        Path dir = tmp.resolve("A");
        Historian h = new Historian(mine, dir, 92, 730).origin('A').seal(kp.getPublic());
        AlarmBook book = new AlarmBook(mine);
        Events ev = new Events();
        long alarmId;
        try {
            // 0～199 s 正常；200～299 s 甲烷 1.6% 报警且断电；300 s 起恢复
            for (int s = 0; s < 400; s++) {
                boolean alarm = s >= 200 && s < 300;
                long t = BASE + s * 1000L;
                book.onSample(18, sample(r, s + 1, t, alarm ? 1.6f : 0.5f, !alarm), t, ev);
                if (s % 20 == 0) {
                    h.syncRecords(book.all());          // 报警进行中最大值不断变化，不应逐次存档
                }
            }
            h.syncRecords(book.all());
            AlarmBook.Record a = book.all().stream().filter(x -> x.code.equals("001")).findFirst().orElseThrow();
            alarmId = a.id;
            book.handle(a.id, "工作面割煤瓦斯涌出增大", "停机、加强通风", "zhiban", BASE + 400_000L, ev);
            h.syncRecords(book.all());
            h.anchorNow();

            Map<String, Object> st = h.sealStatus();
            assertEquals(true, st.get("chainOk"));
            long recs = book.all().stream().filter(x -> SealedArchive.CODES.contains(x.code)).count();
            long entries = (long) st.get("entries");
            // 每条记录：出现、结束各一份；报警记录另有处置一份
            assertEquals(recs * 2 + 1, entries, "按阶段存档，不随最大值变化逐次存档");
            assertEquals(1L, st.get("anchors"), "链头已写入操作记录");
        } finally {
            h.close();
        }

        try (Connection db = open(dir)) {
            // 密文里没有明文
            try (Statement s = db.createStatement(); ResultSet rs = s.executeQuery("SELECT ct FROM sealed")) {
                while (rs.next()) {
                    String raw = new String(rs.getBytes(1), StandardCharsets.UTF_8);
                    assertFalse(raw.contains("停机") || raw.contains("甲烷"), "密文中不应出现明文");
                }
            }
            SealedArchive.Audit ok = SealedArchive.audit(db, kp.getPrivate(), null);
            assertTrue(ok.ok(), "未改动时核查通过：" + ok.findings());
            assertEquals(ok.decrypted(), ok.chain().entries());

            // 1. 绕过程序直接改记录表中的最大值与处置措施
            try (Statement s = db.createStatement()) {
                s.executeUpdate("UPDATE records SET maxv = 0.8, measure = '无' WHERE id = " + alarmId);
            }
            SealedArchive.Audit a1 = SealedArchive.audit(db, kp.getPrivate(), null);
            assertFalse(a1.ok());
            assertTrue(a1.findings().stream().anyMatch(f -> f.recordId() == alarmId && f.kind().equals("被修改")
                    && f.detail().contains("最大值") && f.detail().contains("措施")), a1.findings().toString());

            // 2. 错误的私钥：全部解密失败
            SealedArchive.Audit a2 = SealedArchive.audit(db, SealedArchive.generate().getPrivate(), null);
            assertEquals(0, a2.decrypted());
            assertTrue(a2.findings().stream().anyMatch(f -> f.kind().equals("解密失败")));
        }

        try (Connection db = open(dir)) {
            // 3. 用公钥伪造第 2 条（把报警最大值改小）并重算其后整条链：链本身自洽，但与操作记录中的链头不一致
            List<Object[]> rows = new ArrayList<>();
            try (Statement s = db.createStatement(); ResultSet rs = s.executeQuery("SELECT seq, t, rec_id, ek, iv, ct FROM sealed ORDER BY seq")) {
                while (rs.next()) {
                    rows.add(new Object[]{rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getBytes(4), rs.getBytes(5), rs.getBytes(6)});
                }
            }
            byte[] prev = new byte[32];
            try (PreparedStatement up = db.prepareStatement("UPDATE sealed SET ek=?, iv=?, ct=?, h=? WHERE seq=?")) {
                for (Object[] x : rows) {
                    long seq = (long) x[0];
                    byte[] ek = (byte[]) x[3];
                    byte[] iv = (byte[]) x[4];
                    byte[] ct = (byte[]) x[5];
                    if (seq == 2) {
                        byte[][] e = SealedArchive.encrypt(kp.getPublic(), seq, (long) x[1], (long) x[2],
                                "伪造的快照".getBytes(StandardCharsets.UTF_8));
                        ek = e[0];
                        iv = e[1];
                        ct = e[2];
                    }
                    prev = SealedArchive.link(prev, seq, (long) x[1], (long) x[2], ek, iv, ct);
                    up.setBytes(1, ek);
                    up.setBytes(2, iv);
                    up.setBytes(3, ct);
                    up.setBytes(4, prev);
                    up.setLong(5, seq);
                    up.executeUpdate();
                }
            }
            assertTrue(SealedArchive.verifyChain(db).ok(), "重算后的链本身是自洽的");
            long[] an = SealedArchive.checkAnchors(db, db, "A");
            assertEquals(1, an[1], "与操作记录中的链头不一致");

            // 4. 删除一条存档：链在该处断开
            try (Statement s = db.createStatement()) {
                s.executeUpdate("DELETE FROM sealed WHERE seq = 3");
            }
            SealedArchive.ChainCheck c = SealedArchive.verifyChain(db);
            assertFalse(c.ok());
            assertEquals(3, c.firstBad());
        }
    }

    @Test
    void ignoresOtherRecordTypesAndKeepsChainAcrossRestart(@TempDir Path tmp) throws Exception {
        MineConfig mine = DemoMine.create("dev");
        RegionConfig r = mine.region(18);
        KeyPair kp = SealedArchive.generate();
        Path dir = tmp.resolve("B");
        AlarmBook book = new AlarmBook(mine);
        Events ev = new Events();
        try (Historian h = new Historian(mine, dir, 92, 730).origin('B').seal(kp.getPublic())) {
            book.onStation(18, false, BASE, ev);                        // 006 分站不通：不在存档范围
            h.syncRecords(book.all());
            assertEquals(0L, h.sealStatus().get("entries"));
            for (int s = 0; s < 10; s++) {
                long t = BASE + s * 1000L;
                book.onSample(18, sample(r, s + 1, t, 1.2f, true), t, ev);
            }
            h.syncRecords(book.all());
            assertEquals(1L, h.sealStatus().get("entries"));
        }
        // 重启后接着原来的链写
        try (Historian h = new Historian(mine, dir, 92, 730).origin('B').seal(kp.getPublic())) {
            for (int s = 10; s < 20; s++) {
                long t = BASE + s * 1000L;
                book.onSample(18, sample(r, s + 1, t, 0.5f, true), t, ev);
            }
            h.syncRecords(book.all());
            Map<String, Object> st = h.sealStatus();
            assertEquals(true, st.get("chainOk"), String.valueOf(st.get("chainDetail")));
            assertEquals(2L, st.get("entries"), "重启后记录结束时存档一次，序号接着原来的链");
            assertEquals(2L, st.get("headSeq"));
        }
    }
}
