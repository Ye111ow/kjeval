package cn.edu.cumt.kjeval.eval;

import cn.edu.cumt.kjeval.eval.harness.UploadValidator;
import cn.edu.cumt.kjeval.eval.lock.LockLedger;
import cn.edu.cumt.kjeval.eval.lock.LockMatrix;
import cn.edu.cumt.kjeval.kj.center.AlarmBook;
import cn.edu.cumt.kjeval.kj.center.Events;
import cn.edu.cumt.kjeval.kj.center.RealtimeStore;
import cn.edu.cumt.kjeval.kj.model.CapacityMine;
import cn.edu.cumt.kjeval.kj.model.DemoMine;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.protocol.FrameType;
import cn.edu.cumt.kjeval.kj.protocol.KjCodec;
import cn.edu.cumt.kjeval.kj.protocol.KjFrame;
import cn.edu.cumt.kjeval.kj.protocol.Sample;
import cn.edu.cumt.kjeval.kj.protocol.Status;
import cn.edu.cumt.kjeval.kj.upload.UploadWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 运维功能：报警处置记录、闭锁用例生成与台账、容量测评的帧长计算。 */
class OperationsTest {
    private static final long T = 1_790_000_000_000L;

    private static Sample sample(MineConfig mine, long seq, long t, boolean alarmT0) {
        int n = mine.region(18).points().size();
        float[] v = new float[n];
        byte[] st = new byte[n];
        v[0] = alarmT0 ? 1.2f : 0.3f;
        st[0] = (byte) (alarmT0 ? Status.ALARM : 0);
        return new Sample(seq, t, v, st, new byte[]{(byte) (Status.RELAY_POWER | Status.RELAY_FEED)});
    }

    @Test
    void handlingIsWrittenToYcbjFields12to15(@TempDir Path tmp) throws Exception {
        MineConfig mine = DemoMine.create("dev").withUploadDir(tmp.toString());
        UploadWriter w = new UploadWriter(mine);
        AlarmBook book = new AlarmBook(mine);
        Events ev = new Events();
        w.writeCddy(T);
        book.onSample(18, sample(mine, 1, T, true), T, ev);
        book.onSample(18, sample(mine, 2, T + 1000, true), T + 1000, ev);
        book.onSample(18, sample(mine, 3, T + 2000, false), T + 2000, ev);
        AlarmBook.Record r = book.all().get(0);
        assertEquals("001", r.code);
        w.writeSssj(T + 10_000, new RealtimeStore(mine));
        w.writeYcbj(T + 10_000, book);
        assertThrows(IllegalArgumentException.class, () -> book.handle(r.id, "原因", "", "张三", T + 15_000, ev));
        book.handle(r.id, "传感器调校通气（标校）", "核对调校记录;恢复正常", "值班员张三", T + 15_000, ev);
        w.writeSssj(T + 20_000, new RealtimeStore(mine));
        Path y2 = w.writeYcbj(T + 20_000, book);
        String text = new String(Files.readAllBytes(y2), Charset.forName("GBK"));
        String rec = text.split("～")[1];
        String[] f = rec.split(";", -1);
        assertEquals(16, f.length, rec);
        assertEquals("传感器调校通气（标校）", f[12]);
        assertEquals("核对调校记录；恢复正常", f[13], "分号必须替换为全角，避免破坏字段结构");
        assertEquals("值班员张三", f[15]);
        // 补报一次后不再出现
        w.writeSssj(T + 30_000, new RealtimeStore(mine));
        Path y3 = w.writeYcbj(T + 30_000, book);
        String head = new String(Files.readAllBytes(y3), Charset.forName("GBK")).split("～")[0];
        assertEquals("0", head.split(";")[1], "已结束且已补报的记录不应再出现：" + head);
        UploadValidator.Result v = UploadValidator.validate(w.dir(), mine);
        assertEquals(0, v.violations(), String.join("\n", v.notes()));
        assertEquals(1, v.ycbjAlarms());
        assertEquals(1, v.ycbjHandled());
    }

    @Test
    void lockCasesCoverEveryConfiguredRelation() {
        MineConfig mine = DemoMine.create("dev");
        List<LockMatrix.LockCase> cases = LockMatrix.generate(mine);
        Map<LockMatrix.Kind, Long> byKind = cases.stream().collect(Collectors.groupingBy(LockMatrix.LockCase::kind,
                Collectors.counting()));
        // 6 个参与断电的甲烷测点各有甲烷电闭锁和故障闭锁用例，另有 1 条风电闭锁、1 条异地断电
        assertEquals(6, byKind.get(LockMatrix.Kind.METHANE));
        assertEquals(6, byKind.get(LockMatrix.Kind.FAULT));
        assertEquals(1, byKind.get(LockMatrix.Kind.WIND));
        assertEquals(1, byKind.get(LockMatrix.Kind.REMOTE));
        LockMatrix.LockCase wind = cases.stream().filter(k -> k.kind() == LockMatrix.Kind.WIND).findFirst().orElseThrow();
        assertEquals(LockMatrix.PERIOD_HALF_YEAR, wind.periodDays(), "可能造成局扇停电的测试周期为半年");
        LockMatrix.LockCase t2 = cases.stream().filter(k -> k.id().equals("L18-T2-CH4")).findFirst().orElseThrow();
        assertEquals(1.0, t2.cut(), 1e-9, "表19 采煤工作面回风巷断电浓度 1.0");
        assertEquals(cases.size(), cases.stream().map(LockMatrix.LockCase::id).distinct().count(), "用例编号唯一");
    }

    @Test
    void ledgerStates(@TempDir Path tmp) throws Exception {
        MineConfig mine = DemoMine.create("dev");
        List<LockMatrix.LockCase> cases = LockMatrix.generate(mine);
        LockMatrix.LockCase k = cases.get(0);
        LockLedger ledger = new LockLedger(tmp.resolve("ledger.json"));
        Function<Long, String> state = now -> ledger.status(List.of(k), now).get(0).state();
        assertEquals("未测试", state.apply(T));
        ledger.append(new LockMatrix.CaseResult(k.id(), k.kind().label, k.region(), k.describe(), true, 420, 380, 2000,
                List.of(), T), k, "测试");
        long day = 86_400_000L;
        assertEquals("正常", state.apply(T + day));
        assertEquals("即将到期", state.apply(T + 13 * day));
        assertEquals("已逾期", state.apply(T + 16 * day));
        ledger.append(new LockMatrix.CaseResult(k.id(), k.kind().label, k.region(), k.describe(), false, -1, -1, 2000,
                List.of(), T + 2 * day), k, "测试");
        assertEquals("上次不合格", state.apply(T + 3 * day));
        LockLedger reloaded = new LockLedger(tmp.resolve("ledger.json"));
        assertEquals(2, reloaded.entries().size(), "台账持久化后可重新读取");
    }

    @Test
    void transactionBytesMatchEncodedFrames() throws Exception {
        for (int points : new int[]{1, 16, 32}) {
            MineConfig m = CapacityMine.create("dev", 1, points, 2000);
            int n = m.region(18).points().size();
            Sample s = new Sample(1, T, new float[n], new byte[n], new byte[1]);
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            DataOutputStream o = new DataOutputStream(b);
            o.writeShort(1);
            s.write(o);
            int data = KjCodec.encode(new KjFrame(FrameType.DATA, 1, 1, b.toByteArray())).length;
            int poll = KjCodec.encode(new KjFrame(FrameType.POLL, 1, 1, new byte[4])).length;
            assertEquals(poll + data, CapacityMine.transactionBytes(points, 1), "每站 " + points + " 点");
        }
    }
}
