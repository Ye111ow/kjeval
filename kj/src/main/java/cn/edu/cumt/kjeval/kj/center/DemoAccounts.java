package cn.edu.cumt.kjeval.kj.center;

import cn.edu.cumt.kjeval.common.Json;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/** Creates per-installation demo accounts in the runtime directory. */
public final class DemoAccounts {
    private static final Path RUNTIME = Path.of("runtime");
    private static final Path CREDENTIALS = RUNTIME.resolve("demo-credentials.properties");
    private static final Path USERS = RUNTIME.resolve("demo-users.json");
    private static final Map<String, String> ROLES = Map.of(
            "zhiban", "值班员",
            "jiankong", "安全监控工",
            "diaodu", "调度主任",
            "admin", "系统管理员");

    private DemoAccounts() {
    }

    public static synchronized Path initialize() throws IOException {
        String configured = System.getenv("KJ_USERS");
        if (configured != null && !configured.isBlank()) {
            Path path = Path.of(configured);
            UserStore.load(path);
            return path;
        }

        Files.createDirectories(RUNTIME);
        try (var channel = FileChannel.open(RUNTIME.resolve(".demo-accounts.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            Properties credentials = readCredentials();
            if (Files.notExists(CREDENTIALS)) {
                SecureRandom random = new SecureRandom();
                for (String username : ROLES.keySet()) {
                    byte[] bytes = new byte[24];
                    random.nextBytes(bytes);
                    credentials.setProperty(username, Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
                }
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                credentials.store(data, "KJEval local demo accounts");
                writePrivate(CREDENTIALS, data.toByteArray());
            }

            List<UserStore.User> users = new ArrayList<>();
            for (var account : ROLES.entrySet()) {
                String password = credentials.getProperty(account.getKey(), "");
                if (password.isBlank()) {
                    throw new IOException("演示账号配置缺少口令：" + account.getKey());
                }
                users.add(UserStore.create(account.getKey(), account.getValue(), account.getValue(), password));
            }
            writePrivate(USERS, Json.pretty(users).getBytes(StandardCharsets.UTF_8));
        }
        return USERS;
    }

    public static String password(String username) throws IOException {
        String configured = System.getenv("KJ_USERS");
        if (configured != null && !configured.isBlank()) {
            return "";
        }
        return readCredentials().getProperty(username, "");
    }

    private static Properties readCredentials() throws IOException {
        Properties credentials = new Properties();
        if (Files.exists(CREDENTIALS)) {
            try (var in = Files.newInputStream(CREDENTIALS)) {
                credentials.load(in);
            }
        }
        return credentials;
    }

    private static void writePrivate(Path path, byte[] data) throws IOException {
        Path temporary = Files.getFileStore(RUNTIME).supportsFileAttributeView("posix")
                ? Files.createTempFile(RUNTIME, ".demo-", ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
                : Files.createTempFile(RUNTIME, ".demo-", ".tmp");
        try {
            Files.write(temporary, data);
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public static void main(String[] args) throws IOException {
        System.out.println(initialize());
    }
}
