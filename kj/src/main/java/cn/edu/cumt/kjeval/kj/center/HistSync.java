package cn.edu.cumt.kjeval.kj.center;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.common.Log;
import cn.edu.cumt.kjeval.common.Packet;
import com.fasterxml.jackson.databind.JsonNode;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 历史库主备同步与一致性校验。
 * <p>
 * 依据：AQ 6201—2019 第5.5.9条“系统主机应双机热备份”、AQ 1029—2019 第9.1.1条（备份主机 60s 内投入工作）——
 * 切换后新的工作主机上应能查到切换前的历史数据；第5.6.6条“防止修改实时数据和历史数据等存储内容”。
 * <ul>
 *   <li>增量复制：备用主机每个复制周期向工作主机发 HIST_PULL，带上已拉取到的位置（对端库标识＋原始值、记录、操作记录三个版本号），
 *       一次最多取 {@value #BATCH} 条原始值；原始值放在报文载荷里按二进制传输，记录和操作记录放在 JSON 头部。
 *       写入与位置更新在同一事务中完成，进程在任何时刻中断，下次都从已提交的位置继续，重复拉取也不会产生重复行。</li>
 *   <li>一致性校验：双方按 {@value #SLOT_MIN} 分钟一段计算条数与 SHA-256 摘要（HIST_DIGEST），不一致的时间段再取全部原始值（HIST_ROWS）逐条比对：
 *       本机缺的补入，值或状态不同的按工作主机恢复并计为“被改动”，本机多出的保留并计数。</li>
 * </ul>
 */
public final class HistSync {
    /** 一次拉取的原始值条数上限。 */
    public static final int BATCH = 5000;
    static final int SLOT_MIN = 10;
    /** 一致性校验的时间段长度。 */
    public static final long SLOT_MS = SLOT_MIN * 60_000L;
    /** 只校验此刻之前已稳定的时间段，留出复制延迟。 */
    public static final long SETTLE_MS = 30_000L;
    /** 一个复制周期内最多拉取的批数（追赶大量积压时分多个周期完成，不长时间占用复制线程）。 */
    static final int MAX_BATCHES = 20;

    /** 调用对端主机的查询接口；失败返回 null。 */
    public interface Peer {
        Packet call(Packet req);
    }

    /** 一次一致性校验的结果。 */
    public record Verify(long at, long from, long to, int slots, int mismatched, int missing, int changed, int extra,
                         boolean repaired, String error) {
        public String summary() {
            if (error != null) {
                return "校验失败：" + error;
            }
            if (mismatched == 0) {
                return slots + " 个时间段与对端一致";
            }
            return slots + " 个时间段中 " + mismatched + " 个不一致：本机缺 " + missing + " 条、值不同 " + changed + " 条、本机多出 " + extra + " 条"
                    + (repaired && missing + changed > 0 ? "；已按工作主机补齐与恢复" : "");
        }
    }

    private final Historian h;
    private final Peer peer;
    private final Events events;
    private volatile String peerDb = "";
    private volatile long lastPullAt;
    private volatile long pulledTotal;
    private volatile long lastBatchRows;
    private volatile boolean caughtUp;
    private volatile Verify lastVerify;

    public HistSync(Historian h, Peer peer, Events events) {
        this.h = h;
        this.peer = peer;
        this.events = events;
    }

    // ===================================================================== 备用主机：拉取

    /** 备用主机从工作主机拉取到追平为止（最多 {@value #MAX_BATCHES} 批），以对端为准；返回写入的原始值条数，对端不可用返回 -1。 */
    public int pull() throws SQLException {
        return pull(true);
    }

    /**
     * 工作主机从备用主机补回本机缺少的数据（例如对端曾作为工作主机运行、本机停机期间的数据），只补入、不改动本机已有的值。
     * 返回补入的原始值条数，对端不可用返回 -1。
     */
    public int backfill() throws SQLException {
        int n = pull(false);
        if (n > 0) {
            events.add("热备", 0, "从对端主机补回本机缺少的历史原始值 " + n + " 条");
        }
        return n;
    }

    private int pull(boolean overwrite) throws SQLException {
        int total = 0;
        for (int i = 0; i < MAX_BATCHES; i++) {
            long[] pos = h.position(peerDb);
            Packet r = peer.call(Packet.of("HIST_PULL").put("db", peerDb).put("rid", pos[0]).put("rv", pos[1]).put("opId", pos[2])
                    .put("limit", BATCH));
            if (r == null || !r.isOk()) {
                if (r != null) {
                    Log.warn("历史库复制被对端拒绝：" + r.str("message", ""));
                }
                return i == 0 ? -1 : total;
            }
            if (r.flag("mismatch")) {
                // 第一次连接，或对端库重建过：按对端库标识取各自的拉取位置后重新请求
                String was = peerDb;
                peerDb = r.str("dbId", "");
                if (!was.isEmpty()) {
                    events.add("热备", 0, "对端历史库标识变化（" + abbrev(was) + "→" + abbrev(peerDb) + "），按新库从记下的位置继续复制");
                }
                continue;
            }
            Historian.Changes c = new Historian.Changes(r.str("dbId", ""), null, (int) r.num("n", 0), r.num("sampleTo", 0), r.flag("more"),
                    list(r.node("records"), Historian.Rec.class), r.num("recordTo", 0), list(r.node("ops"), Historian.OpRow.class),
                    r.num("opTo", 0));
            int n = h.apply(c, r.body(), overwrite);
            total += n;
            pulledTotal += n;
            lastBatchRows = n;
            lastPullAt = System.currentTimeMillis();
            caughtUp = !c.more();
            if (!c.more()) {
                break;
            }
        }
        return total;
    }

    private static <T> List<T> list(JsonNode n, Class<T> type) {
        List<T> out = new ArrayList<>();
        if (n != null) {
            for (JsonNode x : n) {
                out.add(Json.MAPPER.convertValue(x, type));
            }
        }
        return out;
    }

    // ===================================================================== 一致性校验

    /**
     * 与对端比对 [from, to) 内各时间段的摘要；不一致的时间段逐条比对。repair 为 true 时按对端补齐与恢复
     * （只有备用主机这样做：工作主机的数据直接来自分站，以工作主机为准）。
     */
    public Verify verify(long from, long to, boolean repair) {
        long now = System.currentTimeMillis();
        Verify v;
        try {
            Packet d = peer.call(Packet.of("HIST_DIGEST").put("from", from).put("to", to).put("slot", SLOT_MS));
            if (d == null || !d.isOk()) {
                v = new Verify(now, from, to, 0, 0, 0, 0, 0, repair, d == null ? "对端不可用" : d.str("message", "对端拒绝"));
            } else {
                List<Historian.Digest> theirs = list(d.node("items"), Historian.Digest.class);
                List<Historian.Digest> ours = h.digest(from, to, SLOT_MS);
                int bad = 0;
                int missing = 0;
                int changed = 0;
                int extra = 0;
                for (int i = 0; i < ours.size() && i < theirs.size(); i++) {
                    Historian.Digest a = ours.get(i);
                    Historian.Digest b = theirs.get(i);
                    if (a.n() == b.n() && a.sha256().equals(b.sha256())) {
                        continue;
                    }
                    bad++;
                    Packet rows = peer.call(Packet.of("HIST_ROWS").put("from", a.t0()).put("to", a.t1()));
                    if (rows == null || !rows.isOk()) {
                        throw new IllegalStateException("取对端原始值失败");
                    }
                    Historian.Repair rp = h.repair(a.t0(), a.t1(), Historian.decode(rows.body()), repair);
                    missing += rp.missing();
                    changed += rp.changed();
                    extra += rp.extra();
                }
                v = new Verify(now, from, to, ours.size(), bad, missing, changed, extra, repair, null);
            }
        } catch (SQLException | RuntimeException e) {
            v = new Verify(now, from, to, 0, 0, 0, 0, 0, repair, e.getMessage());
        }
        lastVerify = v;
        if (v.error() == null && v.mismatched() > 0) {
            events.add("历史库", 0, "主备一致性校验：" + v.summary()
                    + (v.changed() > 0 ? "（值不同的可能是存储内容被修改，AQ 6201—2019 第5.6.6条）" : ""));
        }
        return v;
    }

    /** 校验最近 hours 小时内已稳定的完整时间段。 */
    public Verify verifyRecent(int hours, boolean repair) {
        long now = System.currentTimeMillis();
        long to = now - SETTLE_MS;
        to -= Math.floorMod(to, SLOT_MS);
        return verify(to - hours * 3_600_000L, to, repair);
    }

    // ===================================================================== 工作主机：应答

    static Packet servePull(Historian h, Packet req) throws SQLException {
        if (!h.dbId().equals(req.str("db", ""))) {
            return Packet.ok().put("dbId", h.dbId()).put("mismatch", true);
        }
        int limit = (int) Math.max(1, Math.min(req.num("limit", BATCH), 20_000));
        Historian.Changes c = h.changes(req.num("rid", 0), req.num("rv", 0), req.num("opId", 0), limit);
        return Packet.ok().put("dbId", c.dbId()).put("n", c.sampleCount()).put("sampleTo", c.sampleTo()).put("more", c.more())
                .putObject("records", c.records()).put("recordTo", c.recordTo()).putObject("ops", c.ops()).put("opTo", c.opTo())
                .withBody(c.samples());
    }

    static Packet serveDigest(Historian h, Packet req) throws SQLException {
        long from = req.num("from", 0);
        long to = req.num("to", System.currentTimeMillis());
        long slot = Math.max(60_000L, req.num("slot", SLOT_MS));
        if ((to - from) / slot > 24 * 6 * 7) {
            throw new IllegalArgumentException("校验区间过长（最多 7 天）");
        }
        return Packet.ok().putObject("items", h.digest(from, to, slot));
    }

    static Packet serveRows(Historian h, Packet req) throws SQLException {
        long from = req.num("from", 0);
        long to = req.num("to", 0);
        if (to - from > 3_600_000L) {
            throw new IllegalArgumentException("一次最多取 1 小时的原始值");
        }
        return Packet.ok().withBody(Historian.encode(h.rows(from, to)));
    }

    // ===================================================================== 状态

    public Map<String, Object> status() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dbId", h.dbId());
        m.put("peerDb", peerDb);
        m.put("lastPullAt", lastPullAt);
        m.put("pulledTotal", pulledTotal);
        m.put("lastBatchRows", lastBatchRows);
        m.put("caughtUp", caughtUp);
        Verify v = lastVerify;
        if (v != null) {
            m.put("verifyAt", v.at());
            m.put("verify", v.summary());
            m.put("verifyOk", v.error() == null && v.mismatched() == 0);
        }
        return m;
    }

    private static String abbrev(String id) {
        return id.length() > 8 ? id.substring(0, 8) : id;
    }
}
