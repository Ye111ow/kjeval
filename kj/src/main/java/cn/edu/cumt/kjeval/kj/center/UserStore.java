package cn.edu.cumt.kjeval.kj.center;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.spec.InvalidKeySpecException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 用户、角色与会话（AQ 6201—2019 第5.6.1条：软件应具有操作权限管理功能，对参数设置、控制等应使用密码操作，并具有操作记录；
 * 第5.5.2.5条：地面中心站手动遥控断电/复电，具有操作权限管理和操作记录功能）。
 * <ul>
 *   <li>口令以 PBKDF2-HMAC-SHA256（随机盐，65536 次迭代）存储，不保存明文；</li>
 *   <li>登录成功发放随机会话令牌，有效期一个班（8 小时）；连续 5 次口令错误锁定 5 分钟；</li>
 *   <li>各写操作按角色授权；遥控断电/复电还须再次输入口令确认。</li>
 * </ul>
 */
public final class UserStore {
    /** 用户记录（配置文件中的一行）。 */
    public record User(String username, String name, String role, String salt, String hash) {
    }

    public record Session(String token, String username, String name, String role, long expires) {
    }

    /** 角色与可执行的写操作。 */
    public static final Map<String, Set<String>> ROLES = new LinkedHashMap<>();

    static {
        ROLES.put("值班员", Set.of("HANDLE"));
        ROLES.put("安全监控工", Set.of("HANDLE", "DEVICE_RECORD"));
        ROLES.put("调度主任", Set.of("HANDLE", "DEVICE_RECORD", "REMOTE_CONTROL"));
        ROLES.put("系统管理员", Set.of("HANDLE", "DEVICE_RECORD", "REMOTE_CONTROL", "BACKUP"));
    }

    static final long SESSION_MS = 8 * 3_600_000L;
    static final int MAX_FAILS = 5;
    static final long LOCK_MS = 5 * 60_000L;
    private static final int ITER = 65_536;

    private final Map<String, User> users = new LinkedHashMap<>();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Map<String, int[]> fails = new ConcurrentHashMap<>();
    private final Map<String, Long> lockedUntil = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();

    public UserStore(List<User> list) {
        for (User u : list) {
            if (!ROLES.containsKey(u.role())) {
                throw new IllegalArgumentException("用户 " + u.username() + " 的角色 " + u.role() + " 不存在，可选 " + ROLES.keySet());
            }
            users.put(u.username(), u);
        }
    }

    public static UserStore load(Path p) throws IOException {
        return new UserStore(new ObjectMapper().readValue(p.toFile(), new TypeReference<List<User>>() {
        }));
    }

    /** 生成一条用户记录（随机盐 + PBKDF2 摘要），用于建立用户配置文件。 */
    public static User create(String username, String name, String role, String password) {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        return new User(username, name, role, HexFormat.of().formatHex(salt), hash(password, salt));
    }

    private static String hash(String password, byte[] salt) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, ITER, 256);
            return HexFormat.of().formatHex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded());
        } catch (NoSuchAlgorithmException | InvalidKeySpecException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 校验口令（常量时间比较），不改变失败计数。 */
    boolean verify(String username, String password) {
        User u = users.get(username);
        if (u == null || password == null) {
            return false;
        }
        byte[] want = HexFormat.of().parseHex(u.hash());
        byte[] got = HexFormat.of().parseHex(hash(password, HexFormat.of().parseHex(u.salt())));
        return MessageDigest.isEqual(want, got);
    }

    /** 登录：成功返回会话；口令错误抛出 IllegalArgumentException（含剩余次数或锁定信息）。 */
    public Session login(String username, String password, long now) {
        Long until = lockedUntil.get(username);
        if (until != null && now < until) {
            throw new IllegalArgumentException("账号 " + username + " 已锁定，" + ((until - now) / 1000 + 1) + " 秒后再试");
        }
        if (!verify(username, password)) {
            int[] c = fails.computeIfAbsent(username, k -> new int[1]);
            c[0]++;
            if (c[0] >= MAX_FAILS) {
                lockedUntil.put(username, now + LOCK_MS);
                c[0] = 0;
                throw new IllegalArgumentException("用户名或口令错误，已连续 " + MAX_FAILS + " 次，账号锁定 5 分钟");
            }
            throw new IllegalArgumentException("用户名或口令错误（还可尝试 " + (MAX_FAILS - c[0]) + " 次）");
        }
        fails.remove(username);
        lockedUntil.remove(username);
        byte[] t = new byte[24];
        random.nextBytes(t);
        User u = users.get(username);
        Session s = new Session(HexFormat.of().formatHex(t), u.username(), u.name(), u.role(), now + SESSION_MS);
        sessions.put(s.token(), s);
        return s;
    }

    public void logout(String token) {
        if (token != null) {
            sessions.remove(token);
        }
    }

    /** 有效会话；令牌不存在或过期时返回 null。 */
    public Session session(String token, long now) {
        if (token == null) {
            return null;
        }
        Session s = sessions.get(token);
        if (s == null || now > s.expires()) {
            sessions.remove(token == null ? "" : token);
            return null;
        }
        return s;
    }

    public static boolean permits(String role, String op) {
        return ROLES.getOrDefault(role, Set.of()).contains(op);
    }

    public int size() {
        return users.size();
    }

    /** 命令行：生成用户配置。用法：UserStore 输出文件 用户名:姓名:角色:口令 …… */
    public static void main(String[] args) throws IOException {
        List<User> out = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            String[] f = args[i].split(":", 4);
            out.add(create(f[0], f[1], f[2], f[3]));
        }
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(Path.of(args[0]).toFile(), out);
        System.out.println("已写入 " + args[0] + "，" + out.size() + " 个用户");
    }
}
