package cn.edu.cumt.kjeval.kj.center;

import cn.edu.cumt.kjeval.common.Args;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.sql.Connection;
import java.sql.DriverManager;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;

/**
 * 关键记录加密存档的管理工具（安全监控管理部门使用）。
 * <pre>
 *   keygen DIR                                   生成 RSA-3072 密钥对：DIR/seal-pub.pem（部署到中心站）、DIR/seal-priv.pem（离线保管）
 *   status --db 历史库目录或备份 zip              校验哈希链与链头（不需要私钥）
 *   audit  --db 历史库目录或备份 zip --key 私钥 [--peer 对端历史库目录或备份 zip]
 *                                                解密全部存档，与记录表逐字段比对；给出对端库时，用对端保存的本机链头核对本机的链
 * </pre>
 * 历史库目录须在中心站停机后打开；运行中请先在界面或接口执行在线备份，再核查备份文件。
 */
public final class SealCli {
    private SealCli() {
    }

    public static void main(String[] argv) throws Exception {
        if (argv.length == 0) {
            usage();
            return;
        }
        String cmd = argv[0];
        Args a = Args.parse(Arrays.copyOfRange(argv, 1, argv.length));
        switch (cmd) {
            case "keygen" -> {
                Path dir = Path.of(argv.length > 1 ? argv[1] : "runtime/keys");
                Path pub = dir.resolve("seal-pub.pem");
                Path priv = dir.resolve("seal-priv.pem");
                if (Files.exists(pub) || Files.exists(priv)) {
                    System.out.println("密钥文件已存在，未覆盖：" + dir.toAbsolutePath());
                    return;
                }
                SealedArchive.save(SealedArchive.generate(), pub, priv);
                System.out.println("公钥 " + pub + "（指纹 " + SealedArchive.fingerprint(SealedArchive.loadPublic(pub)) + "）");
                System.out.println("私钥 " + priv + "（请离线保管，中心站主机上不要保留）");
            }
            case "status" -> {
                try (Connection db = open(a.get("db", null))) {
                    SealedArchive.ChainCheck c = SealedArchive.verifyChain(db);
                    long[] an = SealedArchive.checkAnchors(db, db, SealedArchive.meta(db, "origin"));
                    System.out.println("主机 " + SealedArchive.meta(db, "origin") + "，公钥指纹 " + SealedArchive.meta(db, "sealKey"));
                    System.out.println("哈希链：" + c.detail());
                    System.out.println("操作记录中的链头：核对 " + an[0] + " 处，不一致 " + an[1] + " 处");
                    System.exit(c.ok() && an[1] == 0 ? 0 : 1);
                }
            }
            case "audit" -> {
                PrivateKey key = SealedArchive.loadPrivate(Path.of(a.get("key", "runtime/keys/seal-priv.pem")));
                try (Connection db = open(a.get("db", null)); Connection peer = a.has("peer") ? open(a.get("peer")) : null) {
                    SealedArchive.Audit r = SealedArchive.audit(db, key, peer);
                    System.out.println("主机 " + r.origin() + "，存档 " + r.chain().entries() + " 条，解密 " + r.decrypted() + " 条，"
                            + "与记录表一致 " + r.matched() + " 条");
                    System.out.println("哈希链：" + r.chain().detail());
                    System.out.println("本库操作记录中的链头：核对 " + r.anchors()[0] + " 处，不一致 " + r.anchors()[1] + " 处");
                    if (r.peerAnchors() != null) {
                        System.out.println("对端库保存的本机链头：核对 " + r.peerAnchors()[0] + " 处，不一致 " + r.peerAnchors()[1] + " 处");
                    }
                    SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
                    System.out.println("核查时间 " + f.format(new Date()) + "，结论：" + (r.ok() ? "未发现改动" : "发现问题"));
                    long before = r.findings().stream().filter(x -> x.kind().equals("启用前")).count();
                    if (before > 0) {
                        System.out.println("  存档功能启用前已有的记录 " + before + " 条（没有存档，不作判断）");
                    }
                    for (SealedArchive.Finding x : r.findings()) {
                        if (!x.kind().equals("启用前")) {
                            System.out.println("  [" + x.kind() + "] 记录 " + x.recordId() + "：" + x.detail());
                        }
                    }
                    System.exit(r.ok() ? 0 : 1);
                }
            }
            default -> usage();
        }
    }

    /** 打开历史库：目录（停机后）或在线备份生成的 zip，均以只读方式打开。 */
    static Connection open(String path) throws Exception {
        if (path == null) {
            throw new IllegalArgumentException("缺少 --db");
        }
        Path p = Path.of(path).toAbsolutePath();
        String url = p.toString().endsWith(".zip") ? "jdbc:h2:zip:" + p + "!/history"
                : "jdbc:h2:file:" + p.resolve("history") + ";ACCESS_MODE_DATA=r;IFEXISTS=TRUE";
        return DriverManager.getConnection(url, "sa", "");
    }

    private static void usage() {
        System.out.println("用法：kj-seal.sh keygen DIR | status --db 库目录或备份zip | audit --db 库目录或备份zip --key 私钥 [--peer 对端库]");
    }
}
