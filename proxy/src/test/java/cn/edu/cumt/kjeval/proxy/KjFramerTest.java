package cn.edu.cumt.kjeval.proxy;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class KjFramerTest {
    private static byte[] frame(int bodyLen) {
        byte[] f = new byte[4 + bodyLen];
        f[0] = 0x55;
        f[1] = (byte) 0xAA;
        f[2] = (byte) (bodyLen >> 8);
        f[3] = (byte) bodyLen;
        for (int i = 4; i < f.length; i++) {
            f[i] = (byte) i;
        }
        return f;
    }

    @Test
    void splitsCoalescedFramesAndWaitsForPartial() {
        Framer fr = Framers.fromSpec("kj").get();
        byte[] a = frame(10);
        byte[] b = frame(6);
        byte[] both = new byte[a.length + b.length + 3];
        System.arraycopy(a, 0, both, 0, a.length);
        System.arraycopy(b, 0, both, a.length, b.length);
        both[a.length + b.length] = 0x55;
        both[a.length + b.length + 1] = (byte) 0xAA;
        both[a.length + b.length + 2] = 0;
        List<byte[]> out = fr.feed(both, 0, both.length);
        assertEquals(2, out.size());
        assertArrayEquals(a, out.get(0));
        assertArrayEquals(b, out.get(1));
        assertEquals(3, fr.remainder().length);
    }

    @Test
    void forwardsGarbageBeforeSyncAsSeparateMessage() {
        Framer fr = Framers.fromSpec("kj").get();
        byte[] f = frame(8);
        byte[] in = new byte[f.length + 2];
        in[0] = 1;
        in[1] = 2;
        System.arraycopy(f, 0, in, 2, f.length);
        List<byte[]> out = new ArrayList<>(fr.feed(in, 0, in.length));
        assertEquals(2, out.size());
        assertEquals(2, out.get(0).length);
        assertArrayEquals(f, out.get(1));
    }
}
