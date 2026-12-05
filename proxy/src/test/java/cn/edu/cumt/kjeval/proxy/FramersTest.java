package cn.edu.cumt.kjeval.proxy;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class FramersTest {
    @Test
    void lineFramerHandlesPartialAndMultipleLines() {
        Framer f = Framers.fromSpec("line").get();
        byte[] a = "ADD 1".getBytes(StandardCharsets.UTF_8);
        assertEquals(0, f.feed(a, 0, a.length).size());
        byte[] b = " 2\nMUL 3 4\nEC".getBytes(StandardCharsets.UTF_8);
        List<byte[]> msgs = f.feed(b, 0, b.length);
        assertEquals(2, msgs.size());
        assertEquals("ADD 1 2\n", new String(msgs.get(0), StandardCharsets.UTF_8));
        assertEquals("MUL 3 4\n", new String(msgs.get(1), StandardCharsets.UTF_8));
        assertEquals("EC", new String(f.remainder(), StandardCharsets.UTF_8));
    }

    @Test
    void lengthFramerWaitsForWholeFrame() {
        Framer f = Framers.fromSpec("length:4").get();
        byte[] frame = {0, 0, 0, 3, 'a', 'b', 'c', 0, 0};
        List<byte[]> msgs = f.feed(frame, 0, 2);
        assertEquals(0, msgs.size());
        msgs = f.feed(frame, 2, frame.length - 2);
        assertEquals(1, msgs.size());
        assertArrayEquals(new byte[]{0, 0, 0, 3, 'a', 'b', 'c'}, msgs.get(0));
        assertArrayEquals(new byte[]{0, 0}, f.remainder());
        assertEquals(4, f.headerLength());
    }
}
