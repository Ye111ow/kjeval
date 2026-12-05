package cn.edu.cumt.kjeval.proxy;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

/** 常用分帧器：按行、按长度头、定长、不分帧。 */
public final class Framers {
    private Framers() {
    }

    /** 根据 framing 描述创建分帧器工厂，例如 "line"、"length:4"、"fixed:16"、"raw"。 */
    public static Supplier<Framer> fromSpec(String spec) {
        String s = spec == null ? "raw" : spec.trim().toLowerCase();
        if (s.equals("line")) {
            return LineFramer::new;
        }
        if (s.equals("kj")) {
            return KjFramer::new;
        }
        if (s.startsWith("length:")) {
            int n = Integer.parseInt(s.substring(7));
            return () -> new LengthPrefixFramer(n);
        }
        if (s.startsWith("fixed:")) {
            int n = Integer.parseInt(s.substring(6));
            return () -> new FixedFramer(n);
        }
        return RawFramer::new;
    }

    /** 以 '\n' 结尾的文本行，换行符保留在消息里。 */
    public static final class LineFramer implements Framer {
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();

        @Override
        public List<byte[]> feed(byte[] data, int off, int len) {
            List<byte[]> out = new ArrayList<>();
            for (int i = off; i < off + len; i++) {
                buf.write(data[i]);
                if (data[i] == '\n') {
                    out.add(buf.toByteArray());
                    buf.reset();
                }
            }
            return out;
        }

        @Override
        public byte[] remainder() {
            return buf.toByteArray();
        }
    }

    /** 大端无符号长度头 + 载荷，长度头字节数为 1~4。 */
    public static final class LengthPrefixFramer implements Framer {
        private final int headerBytes;
        private byte[] pending = new byte[0];

        public LengthPrefixFramer(int headerBytes) {
            if (headerBytes < 1 || headerBytes > 4) {
                throw new IllegalArgumentException("长度头只支持 1~4 字节");
            }
            this.headerBytes = headerBytes;
        }

        @Override
        public List<byte[]> feed(byte[] data, int off, int len) {
            byte[] merged = Arrays.copyOf(pending, pending.length + len);
            System.arraycopy(data, off, merged, pending.length, len);
            List<byte[]> out = new ArrayList<>();
            int pos = 0;
            while (merged.length - pos >= headerBytes) {
                long body = 0;
                for (int i = 0; i < headerBytes; i++) {
                    body = (body << 8) | (merged[pos + i] & 0xFF);
                }
                long total = headerBytes + body;
                if (merged.length - pos < total) {
                    break;
                }
                out.add(Arrays.copyOfRange(merged, pos, (int) (pos + total)));
                pos += (int) total;
            }
            pending = Arrays.copyOfRange(merged, pos, merged.length);
            return out;
        }

        @Override
        public byte[] remainder() {
            return pending;
        }

        @Override
        public int headerLength() {
            return headerBytes;
        }
    }

    /**
     * 矿井监控分站—中心站链路帧：同步头 0x55 0xAA + 2 字节长度 + 内容（长度字段不含同步头和自身）。
     * 同步头之前的杂散字节作为一条独立“消息”原样转发，不影响后续分帧。
     */
    public static final class KjFramer implements Framer {
        private byte[] pending = new byte[0];

        @Override
        public List<byte[]> feed(byte[] data, int off, int len) {
            byte[] merged = Arrays.copyOf(pending, pending.length + len);
            System.arraycopy(data, off, merged, pending.length, len);
            List<byte[]> out = new ArrayList<>();
            int pos = 0;
            while (merged.length - pos >= 4) {
                if ((merged[pos] & 0xFF) != 0x55 || (merged[pos + 1] & 0xFF) != 0xAA) {
                    int next = pos + 1;
                    while (next + 1 < merged.length && !((merged[next] & 0xFF) == 0x55 && (merged[next + 1] & 0xFF) == 0xAA)) {
                        next++;
                    }
                    out.add(Arrays.copyOfRange(merged, pos, next));
                    pos = next;
                    continue;
                }
                int body = ((merged[pos + 2] & 0xFF) << 8) | (merged[pos + 3] & 0xFF);
                if (merged.length - pos < 4 + body) {
                    break;
                }
                out.add(Arrays.copyOfRange(merged, pos, pos + 4 + body));
                pos += 4 + body;
            }
            pending = Arrays.copyOfRange(merged, pos, merged.length);
            return out;
        }

        @Override
        public byte[] remainder() {
            return pending;
        }

        @Override
        public int headerLength() {
            return 4;
        }
    }

    /** 每条消息固定 N 字节。 */
    public static final class FixedFramer implements Framer {
        private final LengthlessBuffer buffer;

        public FixedFramer(int size) {
            this.buffer = new LengthlessBuffer(size);
        }

        @Override
        public List<byte[]> feed(byte[] data, int off, int len) {
            return buffer.feed(data, off, len);
        }

        @Override
        public byte[] remainder() {
            return buffer.remainder();
        }

        private static final class LengthlessBuffer {
            private final int size;
            private final ByteArrayOutputStream buf = new ByteArrayOutputStream();

            LengthlessBuffer(int size) {
                this.size = size;
            }

            List<byte[]> feed(byte[] data, int off, int len) {
                List<byte[]> out = new ArrayList<>();
                for (int i = off; i < off + len; i++) {
                    buf.write(data[i]);
                    if (buf.size() == size) {
                        out.add(buf.toByteArray());
                        buf.reset();
                    }
                }
                return out;
            }

            byte[] remainder() {
                return buf.toByteArray();
            }
        }
    }

    /** 不识别协议，每次读到的数据块直接视为一条消息。 */
    public static final class RawFramer implements Framer {
        @Override
        public List<byte[]> feed(byte[] data, int off, int len) {
            List<byte[]> out = new ArrayList<>();
            if (len > 0) {
                out.add(Arrays.copyOfRange(data, off, off + len));
            }
            return out;
        }

        @Override
        public byte[] remainder() {
            return new byte[0];
        }
    }
}
