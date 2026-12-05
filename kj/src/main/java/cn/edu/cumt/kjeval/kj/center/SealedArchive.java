package cn.edu.cumt.kjeval.kj.center;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 关键记录加密存档（AQ 6201—2019 第5.5.4.2条：采掘工作面瓦斯超限报警、断电、馈电异常等数据应加密存储，宜采用 RSA 加密算法；
 * 第5.6.6条：防止修改历史数据等存储内容）。
 * <p>
 * 加密：每个存档条目随机生成一个 AES-256 密钥，用 AES/GCM 加密记录快照，再用 RSA-3072（OAEP，SHA-256）公钥加密这个 AES 密钥。
 * 中心站主机只有公钥，能写入但读不出存档内容；私钥由安全监控管理部门离线保管，用于核查（{@link #audit}）。
 * <p>
 * 防篡改：条目按序号排成哈希链 h<sub>n</sub> = SHA-256(h<sub>n−1</sub> ‖ 序号 ‖ 时刻 ‖ 记录号 ‖ 密钥密文 ‖ IV ‖ 密文)。
 * 删除、改动或调换任何条目，从该处起链就对不上（{@link #verifyChain}，不需要私钥）。链头每 10 分钟写入一次操作记录（SEAL_HEAD），
 * 操作记录会复制到对端主机，日（班）报表也打印链头；只改一台主机并重算整条链，与对端或纸质报表上的链头比对即可发现。
 * <p>
 * 存档时机：记录出现、结束、录入处置时各存一份快照（异常进行中最大值、平均值不断变化，不逐次存档）。
 * 核查时用私钥解密每条记录最新的快照，与明文记录表逐字段比对，找出被直接修改的记录。
 */
public final class SealedArchive {
    /** 需要加密存档的记录类型：001 超限报警、002 断电、003 馈电异常。 */
    public static final Set<String> CODES = Set.of("001", "002", "003");
    /** 链头写入操作记录的间隔。 */
    public static final long ANCHOR_MS = 10 * 60_000L;

    private static final String RSA = "RSA/ECB/OAEPPadding";
    private static final OAEPParameterSpec OAEP = new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256,
            PSource.PSpecified.DEFAULT);
    private static final String AES = "AES/GCM/NoPadding";
    private static final byte[] ZERO = new byte[32];
    private static final SecureRandom RNG = new SecureRandom();

    private final Connection db;
    private final PublicKey pub;
    private final String fingerprint;
    /** 每条记录最近一次存档时的阶段（是否结束、处置时刻），阶段不变不重复存档。 */
    private final Map<Long, String> stage = new HashMap<>();
    private long seq;
    private byte[] head;
    private long lastSealAt;

    SealedArchive(Connection db, PublicKey pub) throws SQLException {
        this.db = db;
        this.pub = pub;
        this.fingerprint = fingerprint(pub);
        try (Statement s = db.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS sealed(seq BIGINT PRIMARY KEY, t BIGINT, rec_id BIGINT, ek VARBINARY(512),"
                    + " iv VARBINARY(12), ct VARBINARY(4096), h VARBINARY(32))");
            s.execute("CREATE INDEX IF NOT EXISTS ix_sealed_rec ON sealed(rec_id, seq)");
            // 链的起点：清理过期条目后，起点移到最后删除的那一条
            s.execute("MERGE INTO meta KEY(k) SELECT 'sealBaseSeq', '0' WHERE NOT EXISTS(SELECT 1 FROM meta WHERE k='sealBaseSeq')");
            s.execute("MERGE INTO meta KEY(k) SELECT 'sealBaseHash', '" + HexFormat.of().formatHex(ZERO)
                    + "' WHERE NOT EXISTS(SELECT 1 FROM meta WHERE k='sealBaseHash')");
            s.execute("MERGE INTO meta KEY(k) SELECT 'sealSince', '" + System.currentTimeMillis()
                    + "' WHERE NOT EXISTS(SELECT 1 FROM meta WHERE k='sealSince')");
            s.execute("MERGE INTO meta KEY(k) VALUES('sealKey', '" + fingerprint + "')");
            try (ResultSet rs = s.executeQuery("SELECT seq, h, t FROM sealed ORDER BY seq DESC LIMIT 1")) {
                if (rs.next()) {
                    seq = rs.getLong(1);
                    head = rs.getBytes(2);
                    lastSealAt = rs.getLong(3);
                } else {
                    seq = Long.parseLong(meta(db, "sealBaseSeq"));
                    head = HexFormat.of().parseHex(meta(db, "sealBaseHash"));
                }
            }
        }
    }

    // ===================================================================== 写入

    /** 记录写入历史库后调用：类型在 {@link #CODES} 内、且到了新的阶段（出现、结束、录入处置）时存一份快照。返回是否存档。 */
    synchronized boolean offer(Historian.Rec r, long now) throws SQLException {
        if (!CODES.contains(r.code())) {
            return false;
        }
        String st = (r.end() > 0) + "|" + r.handledAt();
        if (st.equals(stage.get(r.id()))) {
            return false;
        }
        byte[] plain = canon(r).getBytes(StandardCharsets.UTF_8);
        long n = seq + 1;
        byte[][] enc = encrypt(pub, n, now, r.id(), plain);
        byte[] ek = enc[0];
        byte[] iv = enc[1];
        byte[] ct = enc[2];
        byte[] h = link(head, n, now, r.id(), ek, iv, ct);
        try (PreparedStatement ps = db.prepareStatement("INSERT INTO sealed VALUES(?,?,?,?,?,?,?)")) {
            ps.setLong(1, n);
            ps.setLong(2, now);
            ps.setLong(3, r.id());
            ps.setBytes(4, ek);
            ps.setBytes(5, iv);
            ps.setBytes(6, ct);
            ps.setBytes(7, h);
            ps.executeUpdate();
        }
        seq = n;
        head = h;
        lastSealAt = now;
        stage.put(r.id(), st);
        return true;
    }

    /** 按保存期限清理：删除 before 之前的条目，链的起点移到最后删除的那一条。 */
    synchronized int cleanup(long before) throws SQLException {
        long baseSeq;
        byte[] baseHash;
        try (PreparedStatement ps = db.prepareStatement("SELECT seq, h FROM sealed WHERE t < ? ORDER BY seq DESC LIMIT 1")) {
            ps.setLong(1, before);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return 0;
                }
                baseSeq = rs.getLong(1);
                baseHash = rs.getBytes(2);
            }
        }
        int n;
        try (PreparedStatement ps = db.prepareStatement("DELETE FROM sealed WHERE seq <= ?")) {
            ps.setLong(1, baseSeq);
            n = ps.executeUpdate();
        }
        setMeta("sealBaseSeq", String.valueOf(baseSeq));
        setMeta("sealBaseHash", HexFormat.of().formatHex(baseHash));
        return n;
    }

    // ===================================================================== 状态与核查

    /** 链头：序号与哈希（十六进制）。 */
    public record Head(long seq, String hash, long at) {
        public String shortHash() {
            return hash.length() > 16 ? hash.substring(0, 16) : hash;
        }
    }

    public synchronized Head head() {
        return new Head(seq, HexFormat.of().formatHex(head), lastSealAt);
    }

    public String fingerprint() {
        return fingerprint;
    }

    /** 链校验结果：条目数、第一处断开的序号（0 表示完整）、说明。 */
    public record ChainCheck(long entries, long firstBad, String detail) {
        public boolean ok() {
            return firstBad == 0;
        }
    }

    /** 从起点重算整条哈希链（不需要私钥）。 */
    public synchronized ChainCheck verifyChain() throws SQLException {
        return verifyChain(db);
    }

    static ChainCheck verifyChain(Connection db) throws SQLException {
        long expect = Long.parseLong(meta(db, "sealBaseSeq")) + 1;
        byte[] h = HexFormat.of().parseHex(meta(db, "sealBaseHash"));
        long n = 0;
        try (Statement s = db.createStatement();
             ResultSet rs = s.executeQuery("SELECT seq, t, rec_id, ek, iv, ct, h FROM sealed ORDER BY seq")) {
            while (rs.next()) {
                long sq = rs.getLong(1);
                if (sq != expect) {
                    return new ChainCheck(n, expect, "缺少第 " + expect + " 条（下一条是第 " + sq + " 条），条目被删除");
                }
                byte[] calc = link(h, sq, rs.getLong(2), rs.getLong(3), rs.getBytes(4), rs.getBytes(5), rs.getBytes(6));
                if (!MessageDigest.isEqual(calc, rs.getBytes(7))) {
                    return new ChainCheck(n, sq, "第 " + sq + " 条的链哈希对不上，条目内容或顺序被改动");
                }
                h = calc;
                expect++;
                n++;
            }
        }
        return new ChainCheck(n, 0, "共 " + n + " 条，链完整");
    }

    /**
     * 用操作记录里的链头（SEAL_HEAD）核对链：anchorsDb 中来源为 origin 的链头所记哈希，应与 chainDb 中同序号条目的哈希一致。
     * 两个参数可以是同一个库，也可以分别是本机库与对端库（对端库里有复制过去的本机链头）。返回 [核对条数, 不一致条数]。
     */
    static long[] checkAnchors(Connection anchorsDb, Connection chainDb, String origin) throws SQLException {
        long checked = 0;
        long bad = 0;
        if (origin == null) {
            return new long[]{0, 0};
        }
        try (PreparedStatement ps = anchorsDb.prepareStatement("SELECT target, detail FROM oplog WHERE op='SEAL_HEAD' AND origin=?");
             PreparedStatement q = chainDb.prepareStatement("SELECT h FROM sealed WHERE seq=?")) {
            ps.setString(1, origin);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long sq = Long.parseLong(rs.getString(1).replace("seq=", ""));
                    String hex = rs.getString(2).replace("h=", "");
                    q.setLong(1, sq);
                    try (ResultSet r2 = q.executeQuery()) {
                        if (!r2.next()) {
                            continue;            // 已按保存期限清理
                        }
                        checked++;
                        if (!HexFormat.of().formatHex(r2.getBytes(1)).equals(hex)) {
                            bad++;
                        }
                    }
                }
            }
        }
        return new long[]{checked, bad};
    }

    /** 核查结果中的一条差异。 */
    public record Finding(long recordId, String kind, String detail) {
    }

    /** 核查结果：anchors 为本库链头核对 [条数, 不一致]，peerAnchors 为对端库中本机链头的核对（未给对端库时为 null）。 */
    public record Audit(String origin, ChainCheck chain, long[] anchors, long[] peerAnchors, int decrypted, int matched,
                        List<Finding> findings) {
        public boolean ok() {
            return chain.ok() && anchors[1] == 0 && (peerAnchors == null || peerAnchors[1] == 0)
                    && findings.stream().allMatch(f -> f.kind().equals("启用前"));
        }
    }

    /**
     * 用私钥核查一个历史库（可以是停机后的库目录，也可以是在线备份）：校验哈希链与链头，解密每条存档，
     * 以每条记录最新的快照与明文记录表比对。差异类型：被修改、被删除、未存档、启用前（存档功能启用前已有的记录）、解密失败。
     */
    public static Audit audit(Connection db, PrivateKey priv, Connection peer) throws SQLException {
        String origin = meta(db, "origin");
        ChainCheck chain = verifyChain(db);
        long[] anchors = checkAnchors(db, db, origin);
        long[] peerAnchors = peer == null ? null : checkAnchors(peer, db, origin);
        Map<Long, String> latest = new LinkedHashMap<>();
        List<Finding> findings = new ArrayList<>();
        int dec = 0;
        try (Statement s = db.createStatement();
             ResultSet rs = s.executeQuery("SELECT seq, t, rec_id, ek, iv, ct FROM sealed ORDER BY seq")) {
            while (rs.next()) {
                try {
                    latest.put(rs.getLong(3), decrypt(priv, rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getBytes(4), rs.getBytes(5),
                            rs.getBytes(6)));
                    dec++;
                } catch (GeneralSecurityException e) {
                    findings.add(new Finding(rs.getLong(3), "解密失败", "第 " + rs.getLong(1) + " 条：" + e.getClass().getSimpleName()
                            + "（私钥不对，或密文被改动）"));
                }
            }
        }
        long since = Long.parseLong(meta(db, "sealSince"));
        Map<Long, Historian.Rec> rows = new HashMap<>();
        try (Statement s = db.createStatement();
             ResultSet rs = s.executeQuery(Historian.REC_SELECT + " FROM records WHERE code IN ('001','002','003')")) {
            while (rs.next()) {
                Historian.Rec r = Historian.rec(rs);
                rows.put(r.id(), r);
            }
        }
        int matched = 0;
        for (Map.Entry<Long, String> e : latest.entrySet()) {
            Historian.Rec r = rows.get(e.getKey());
            if (r == null) {
                findings.add(new Finding(e.getKey(), "被删除", "存档中有这条记录，记录表中没有"));
                continue;
            }
            String diff = diff(e.getValue(), canon(r));
            if (diff.isEmpty()) {
                matched++;
            } else {
                findings.add(new Finding(r.id(), "被修改", r.name() + " " + r.kind() + "：" + diff));
            }
        }
        for (Historian.Rec r : rows.values()) {
            if (!latest.containsKey(r.id())) {
                findings.add(new Finding(r.id(), r.start() < since ? "启用前" : "未存档", r.name() + " " + r.kind()));
            }
        }
        findings.sort(Comparator.comparingLong(Finding::recordId));
        return new Audit(origin, chain, anchors, peerAnchors, dec, matched, findings);
    }

    // ===================================================================== 记录快照

    private static final String[] FIELDS = {"记录号", "区域", "对象", "名称", "类型编码", "类型", "开始", "结束", "最大值", "最大值时刻",
            "平均值", "报警门限", "解除门限", "异常原因", "措施", "录入人", "录入时间"};

    /** 记录快照的规范文本：各字段按固定顺序用单元分隔符连接，浮点数按位模式记录（NaN 统一）。 */
    static String canon(Historian.Rec r) {
        Object[] v = {r.id(), r.region(), r.target(), r.name(), r.code(), r.kind(), r.start(), r.end(), d(r.max()), r.maxT(), d(r.avg()),
                d(r.alarmTh()), d(r.releaseTh()), r.cause(), r.measure(), r.handler(), r.handledAt()};
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.length; i++) {
            if (i > 0) {
                sb.append('\u001f');
            }
            sb.append(v[i] == null ? "" : v[i]);
        }
        return sb.toString();
    }

    private static String d(double x) {
        return Double.isNaN(x) || Double.isInfinite(x) ? "NaN" : Double.toString(x);
    }

    /**
     * 比较存档快照与当前记录。存档时记录尚未结束的，最大值、平均值等会继续变化，只比较不会变的字段
     * （记录号、区域、对象、名称、类型、开始时刻、门限）；结束状态与录入时刻一致的，比较全部字段。
     */
    static String diff(String sealed, String now) {
        String[] a = sealed.split("\u001f", -1);
        String[] b = now.split("\u001f", -1);
        boolean sameStage = a[7].equals(b[7]) && a[16].equals(b[16]);
        boolean ongoing = "0".equals(a[7]);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < FIELDS.length; i++) {
            boolean stable = i <= 6 || i == 11 || i == 12;
            boolean compare = sameStage ? true : (stable || !ongoing && i <= 12);
            if (compare && !a[i].equals(b[i])) {
                sb.append(sb.isEmpty() ? "" : "；").append(FIELDS[i]).append(" 存档为 ").append(show(i, a[i])).append("，现为 ").append(show(i, b[i]));
            }
        }
        return sb.toString();
    }

    private static String show(int field, String v) {
        if ((field == 6 || field == 7 || field == 9 || field == 16) && !v.isEmpty() && !"0".equals(v)) {
            return DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
                    .format(Instant.ofEpochMilli(Long.parseLong(v)));
        }
        if ((field == 8 || field == 10 || field == 11 || field == 12) && !v.equals("NaN") && !v.isEmpty()) {
            return String.format("%.2f", Double.parseDouble(v));
        }
        return v.isEmpty() ? "（空）" : v;
    }

    // ===================================================================== 密码学工具

    private static byte[] aad(long seq, long t, long recId) {
        return ByteBuffer.allocate(24).putLong(seq).putLong(t).putLong(recId).array();
    }

    static byte[] link(byte[] prev, long seq, long t, long recId, byte[] ek, byte[] iv, byte[] ct) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(prev);
            md.update(aad(seq, t, recId));
            md.update(ek);
            md.update(iv);
            md.update(ct);
            return md.digest();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 混合加密一条快照：返回 {RSA 加密的 AES 密钥, IV, AES-GCM 密文}；序号、时刻、记录号作为附加认证数据。 */
    static byte[][] encrypt(PublicKey pub, long seq, long t, long recId, byte[] plain) throws SQLException {
        try {
            KeyGenerator kg = KeyGenerator.getInstance("AES");
            kg.init(256, RNG);
            SecretKey k = kg.generateKey();
            byte[] iv = new byte[12];
            RNG.nextBytes(iv);
            Cipher aes = Cipher.getInstance(AES);
            aes.init(Cipher.ENCRYPT_MODE, k, new GCMParameterSpec(128, iv));
            aes.updateAAD(aad(seq, t, recId));
            byte[] ct = aes.doFinal(plain);
            Cipher rsa = Cipher.getInstance(RSA);
            rsa.init(Cipher.ENCRYPT_MODE, pub, OAEP);
            return new byte[][]{rsa.doFinal(k.getEncoded()), iv, ct};
        } catch (GeneralSecurityException e) {
            throw new SQLException("记录加密失败：" + e.getMessage(), e);
        }
    }

    static String decrypt(PrivateKey priv, long seq, long t, long recId, byte[] ek, byte[] iv, byte[] ct) throws GeneralSecurityException {
        Cipher rsa = Cipher.getInstance(RSA);
        rsa.init(Cipher.DECRYPT_MODE, priv, OAEP);
        SecretKey k = new SecretKeySpec(rsa.doFinal(ek), "AES");
        Cipher aes = Cipher.getInstance(AES);
        aes.init(Cipher.DECRYPT_MODE, k, new GCMParameterSpec(128, iv));
        aes.updateAAD(aad(seq, t, recId));
        return new String(aes.doFinal(ct), StandardCharsets.UTF_8);
    }

    /** 生成 RSA-3072 密钥对。 */
    public static KeyPair generate() throws GeneralSecurityException {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(3072, RNG);
        return g.generateKeyPair();
    }

    /** 公钥写成 PEM（X.509 SubjectPublicKeyInfo），私钥写成 PEM（PKCS#8）。 */
    public static void save(KeyPair kp, Path pubFile, Path privFile) throws IOException {
        Files.createDirectories(pubFile.toAbsolutePath().getParent());
        Files.createDirectories(privFile.toAbsolutePath().getParent());
        Files.writeString(pubFile, pem("PUBLIC KEY", kp.getPublic().getEncoded()));
        Files.writeString(privFile, pem("PRIVATE KEY", kp.getPrivate().getEncoded()));
        try {
            Files.setPosixFilePermissions(privFile, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException ignored) {
            // Windows 文件系统不支持 POSIX 权限
        }
    }

    public static PublicKey loadPublic(Path p) throws IOException, GeneralSecurityException {
        return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(unpem(Files.readString(p))));
    }

    public static PrivateKey loadPrivate(Path p) throws IOException, GeneralSecurityException {
        return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(unpem(Files.readString(p))));
    }

    private static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n" + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der)
                + "\n-----END " + type + "-----\n";
    }

    private static byte[] unpem(String text) {
        return Base64.getMimeDecoder().decode(text.replaceAll("-----[A-Z ]+-----", ""));
    }

    /** 公钥指纹：SubjectPublicKeyInfo 的 SHA-256 前 16 位十六进制。 */
    public static String fingerprint(PublicKey k) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(k.getEncoded())).substring(0, 16);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static String meta(Connection db, String k) throws SQLException {
        try (PreparedStatement ps = db.prepareStatement("SELECT v FROM meta WHERE k=?")) {
            ps.setString(1, k);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private void setMeta(String k, String v) throws SQLException {
        try (PreparedStatement ps = db.prepareStatement("MERGE INTO meta KEY(k) VALUES(?, ?)")) {
            ps.setString(1, k);
            ps.setString(2, v);
            ps.executeUpdate();
        }
    }
}
