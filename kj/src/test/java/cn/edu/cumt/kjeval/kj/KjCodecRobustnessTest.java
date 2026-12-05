package cn.edu.cumt.kjeval.kj;

import cn.edu.cumt.kjeval.kj.protocol.FrameType;
import cn.edu.cumt.kjeval.kj.protocol.KjCodec;
import cn.edu.cumt.kjeval.kj.protocol.KjFrame;
import cn.edu.cumt.kjeval.kj.protocol.KjFrameException;
import cn.edu.cumt.kjeval.kj.protocol.Sample;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 帧解析的健壮性（模糊测试，固定随机种子可复现）：任意输入只会抛出 IOException（不会抛出运行时异常使接收线程退出）；
 * 误码只损失它所在的那一帧，落在长度字段上也不会连带吞掉后面的完好帧；CRC 不会把坏帧当成好帧接收。
 */
class KjCodecRobustnessTest {
    private static byte[] dataPayload(Random r, long seq) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream o = new DataOutputStream(b);
        o.writeShort(1);
        float[] v = new float[8];
        for (int i = 0; i < v.length; i++) {
            v[i] = r.nextFloat();
        }
        new Sample(seq, 1_700_000_000_000L + seq * 1000, v, new byte[8], new byte[]{1, 3}).write(o);
        return b.toByteArray();
    }

    private static DataInputStream in(byte[] d) {
        return new DataInputStream(new ByteArrayInputStream(d));
    }

    @Test
    void randomInputOnlyRaisesIoExceptions() {
        Random r = new Random(7);
        for (int t = 0; t < 8000; t++) {
            int n = r.nextInt(200);
            byte[] d = new byte[n];
            r.nextBytes(d);
            if (t % 2 == 0 && n >= 4) {
                d[0] = 0x55;
                d[1] = (byte) 0xAA;
                d[2] = 0;
                d[3] = (byte) (6 + r.nextInt(Math.max(1, n - 4)));
            }
            if (t % 4 == 0 && n >= 10) {
                int len = n - 4;
                d[2] = (byte) (len >> 8);
                d[3] = (byte) len;
                int crc = KjCodec.crc16(d, 4, len - 2);
                d[n - 2] = (byte) (crc >> 8);
                d[n - 1] = (byte) crc;
            }
            DataInputStream s = in(d);
            for (int k = 0; k < 60; k++) {
                try {
                    KjCodec.read(s);
                } catch (EOFException e) {
                    break;
                } catch (IOException e) {
                    // 预期：单帧错误
                } catch (RuntimeException e) {
                    throw new AssertionError("第 " + t + " 组输入抛出运行时异常：" + e, e);
                }
            }
        }
    }

    @Test
    void bitErrorsOnlyLoseTheCorruptedFrame() throws IOException {
        Random r = new Random(42);
        int n = 2000;
        List<byte[]> frames = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            frames.add(KjCodec.encode(new KjFrame(FrameType.DATA, 1, i, dataPayload(r, i))));
        }
        for (int trial = 0; trial < 5; trial++) {
            Random rr = new Random(trial);
            Set<Integer> bad = new HashSet<>();
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            for (int i = 0; i < n; i++) {
                byte[] f = frames.get(i).clone();
                if (rr.nextDouble() < 0.05) {
                    f[rr.nextInt(f.length)] ^= (byte) (1 << rr.nextInt(8));
                    bad.add(i);
                }
                all.write(f);
            }
            DataInputStream s = in(all.toByteArray());
            Set<Integer> got = new HashSet<>();
            while (true) {
                try {
                    KjFrame f = KjCodec.read(s);
                    assertTrue(!bad.contains(f.seq()), "试验 " + trial + "：坏帧 " + f.seq() + " 被当作好帧接收");
                    got.add(f.seq());
                } catch (EOFException e) {
                    break;
                } catch (KjFrameException e) {
                    // 坏帧：丢弃
                }
            }
            assertEquals(n - bad.size(), got.size(), "试验 " + trial + "：完好帧应全部收到");
        }
    }

    @Test
    void corruptedLengthDoesNotSwallowFollowingFrames() throws IOException {
        byte[] a = KjCodec.encode(new KjFrame(FrameType.DATA, 1, 1, new byte[20]));
        byte[] b = KjCodec.encode(new KjFrame(FrameType.DATA, 1, 2, new byte[20]));
        byte[] c = KjCodec.encode(new KjFrame(FrameType.DATA, 1, 3, new byte[20]));
        a[2] = 0x10;   // 长度改为 4000 多字节，超过剩余数据
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        all.write(a);
        all.write(b);
        all.write(c);
        DataInputStream s = in(all.toByteArray());
        assertThrows(KjFrameException.class, () -> KjCodec.read(s));
        assertEquals(2, KjCodec.read(s).seq());
        assertEquals(3, KjCodec.read(s).seq());
    }

    @Test
    void syncPrecededBy0x55IsFound() throws IOException {
        byte[] f = KjCodec.encode(new KjFrame(FrameType.POLL, 1, 9, new byte[4]));
        byte[] d = new byte[f.length + 1];
        d[0] = 0x55;
        System.arraycopy(f, 0, d, 1, f.length);
        assertEquals(9, KjCodec.read(in(d)).seq(), "“55 55 AA …”中应找到第二个 55 开始的同步头");
    }

    @Test
    void unknownTypeWithValidCrcIsAFrameError() throws IOException {
        byte[] f = KjCodec.encode(new KjFrame(FrameType.POLL, 1, 1, new byte[4]));
        f[4] = 0x7F;
        int len = f.length - 4;
        int crc = KjCodec.crc16(f, 4, len - 2);
        f[f.length - 2] = (byte) (crc >> 8);
        f[f.length - 1] = (byte) crc;
        byte[] next = KjCodec.encode(new KjFrame(FrameType.POLL, 1, 2, new byte[4]));
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        all.write(f);
        all.write(next);
        DataInputStream s = in(all.toByteArray());
        assertThrows(KjFrameException.class, () -> KjCodec.read(s));
        assertEquals(2, KjCodec.read(s).seq());
    }

    @Test
    void oversizedPayloadIsRejectedAtEncode() {
        assertThrows(IllegalArgumentException.class, () -> KjCodec.encode(new KjFrame(FrameType.HISTORY, 1, 1, new byte[70_000])));
        byte[] ok = KjCodec.encode(new KjFrame(FrameType.HISTORY, 1, 1, new byte[0xFFFF - 6]));
        assertEquals(0xFFFF + 4, ok.length);
    }

    @Test
    void sampleCountsAreCheckedAgainstConfig() throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        new Sample(1, 0, new float[]{0.1f, 0.2f}, new byte[2], new byte[]{1}).write(new DataOutputStream(b));
        byte[] d = b.toByteArray();
        assertEquals(2, Sample.read(in(d), 2, 1).values().length);
        assertThrows(KjFrameException.class, () -> Sample.read(in(d), 3, 1));
        assertThrows(KjFrameException.class, () -> Sample.read(in(d), 2, 2));
        byte[] cut = Arrays.copyOf(d, d.length - 3);
        assertThrows(KjFrameException.class, () -> Sample.read(in(cut), 2, 1));
        assertArrayEquals(new byte[]{1}, Sample.read(in(d), 2, 1).relays());
    }
}
