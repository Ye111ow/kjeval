package cn.edu.cumt.kjeval.proxy;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 线程安全的事件记录器。 */
public final class EventRecorder {
    private static final int PREVIEW_LIMIT = 48;
    private static final int LIMIT = 20000;
    private final long startNanos = System.nanoTime();
    private final long startEpoch = System.currentTimeMillis();
    private final List<ProxyEvent> events = new ArrayList<>();

    public void record(int conn, Direction dir, String kind, byte[] data, int off, int len, String note) {
        String preview = data == null ? "" : preview(data, off, len);
        long t = (System.nanoTime() - startNanos) / 1000;
        synchronized (events) {
            events.add(new ProxyEvent(t, conn, dir, kind, len, preview, note));
            if (events.size() > LIMIT) {
                events.subList(0, events.size() - LIMIT).clear();
            }
        }
    }

    public void note(int conn, Direction dir, String kind, String note) {
        record(conn, dir, kind, null, 0, 0, note);
    }

    /** 记录器启动时刻（epoch 毫秒），用于把相对时间换算成绝对时间。 */
    public long startEpochMillis() {
        return startEpoch;
    }

    public List<ProxyEvent> snapshot() {
        synchronized (events) {
            return new ArrayList<>(events);
        }
    }

    static String preview(byte[] data, int off, int len) {
        int n = Math.min(len, PREVIEW_LIMIT);
        boolean printable = true;
        for (int i = off; i < off + n; i++) {
            int b = data[i] & 0xFF;
            if (b < 0x20 && b != '\n' && b != '\r' && b != '\t' || b == 0x7F) {
                printable = false;
                break;
            }
        }
        String text;
        if (printable) {
            text = new String(data, off, n, StandardCharsets.UTF_8).replace("\r", "\\r").replace("\n", "\\n");
        } else {
            StringBuilder sb = new StringBuilder();
            for (int i = off; i < off + n; i++) {
                sb.append(String.format("%02x", data[i] & 0xFF));
                if (i < off + n - 1) {
                    sb.append(' ');
                }
            }
            text = sb.toString();
        }
        return len > n ? text + "…" : text;
    }
}
