package cn.edu.cumt.kjeval.kj;

import cn.edu.cumt.kjeval.kj.protocol.FrameType;
import cn.edu.cumt.kjeval.kj.protocol.KjCodec;
import cn.edu.cumt.kjeval.kj.protocol.KjFrame;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class KjCodecTest {
    @Test
    void encodeThenDecodeIsIdentity() throws IOException {
        KjFrame f = new KjFrame(FrameType.DATA, 1, 4660, new byte[]{1, 2, 3, 4, 5});
        byte[] wire = KjCodec.encode(f);
        assertEquals(0x55, wire[0] & 0xFF);
        assertEquals(0xAA, wire[1] & 0xFF);
        assertEquals(wire.length - 4, ((wire[2] & 0xFF) << 8) | (wire[3] & 0xFF));
        KjFrame g = KjCodec.read(new DataInputStream(new ByteArrayInputStream(wire)));
        assertEquals(f.type(), g.type());
        assertEquals(f.station(), g.station());
        assertEquals(f.seq(), g.seq());
        assertArrayEquals(f.payload(), g.payload());
    }

    @Test
    void crcDetectsCorruption() {
        byte[] wire = KjCodec.encode(new KjFrame(FrameType.POLL, 2, 7, new byte[]{9, 9}));
        wire[8] ^= 0x01;
        assertThrows(IOException.class, () -> KjCodec.read(new DataInputStream(new ByteArrayInputStream(wire))));
    }

    @Test
    void resynchronizesAfterGarbage() throws IOException {
        byte[] frame = KjCodec.encode(new KjFrame(FrameType.CTRL, 3, 1, new byte[]{0, 0}));
        byte[] wire = new byte[frame.length + 5];
        wire[0] = 0x12;
        wire[1] = 0x55;
        wire[2] = 0x00;
        wire[3] = 0x34;
        wire[4] = 0x56;
        System.arraycopy(frame, 0, wire, 5, frame.length);
        KjFrame g = KjCodec.read(new DataInputStream(new ByteArrayInputStream(wire)));
        assertEquals(FrameType.CTRL, g.type());
        assertEquals(3, g.station());
    }

    @Test
    void naiveReaderFailsWhenFrameArrivesInTwoReads() {
        byte[] frame = KjCodec.encode(new KjFrame(FrameType.DATA, 1, 1, new byte[40]));
        InputStream split = new InputStream() {
            private int pos;

            @Override
            public int read() {
                return pos < frame.length ? frame[pos++] & 0xFF : -1;
            }

            @Override
            public int read(byte[] b, int off, int len) {
                int limit = pos < 7 ? 7 : frame.length;
                int n = Math.min(len, limit - pos);
                if (n <= 0) {
                    return -1;
                }
                System.arraycopy(frame, pos, b, off, n);
                pos += n;
                return n;
            }
        };
        assertThrows(IOException.class, () -> KjCodec.readNaive(split));
    }

    @Test
    void standardReaderHandlesSameSplit() throws IOException {
        byte[] frame = KjCodec.encode(new KjFrame(FrameType.DATA, 1, 1, new byte[40]));
        InputStream split = new InputStream() {
            private int pos;

            @Override
            public int read() {
                return pos < frame.length ? frame[pos++] & 0xFF : -1;
            }

            @Override
            public int read(byte[] b, int off, int len) {
                int limit = pos < 7 ? 7 : frame.length;
                int n = Math.min(len, limit - pos);
                if (n <= 0) {
                    return -1;
                }
                System.arraycopy(frame, pos, b, off, n);
                pos += n;
                return n;
            }
        };
        assertEquals(40, KjCodec.read(new DataInputStream(split)).payload().length);
    }

    @Test
    void crc16ModbusKnownValue() {
        byte[] data = "123456789".getBytes();
        assertEquals(0x4B37, KjCodec.crc16(data, 0, data.length));
    }
}
