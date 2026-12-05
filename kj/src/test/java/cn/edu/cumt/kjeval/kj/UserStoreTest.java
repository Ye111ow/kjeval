package cn.edu.cumt.kjeval.kj;

import cn.edu.cumt.kjeval.kj.center.UserStore;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 操作权限管理（AQ 6201—2019 第5.6.1条）：口令摘要、登录与会话过期、连续失败锁定、角色授权。 */
class UserStoreTest {
    @Test
    void passwordsAreHashedWithSalt() {
        UserStore.User a = UserStore.create("u1", "甲", "值班员", "same");
        UserStore.User b = UserStore.create("u2", "乙", "值班员", "same");
        assertNotEquals(a.hash(), b.hash(), "同一口令因盐不同摘要不同");
        assertFalse(a.hash().contains("same"));
        assertThrows(IllegalArgumentException.class, () -> new UserStore(List.of(UserStore.create("x", "x", "不存在的角色", "p"))));
    }

    @Test
    void loginSessionLockoutAndPermissions() {
        UserStore s = new UserStore(List.of(UserStore.create("zb", "张值班", "值班员", "Zb@1"),
                UserStore.create("dd", "王调度", "调度主任", "Dd@1")));
        long t = 1_000_000L;
        UserStore.Session se = s.login("zb", "Zb@1", t);
        assertNotNull(s.session(se.token(), t + 1000));
        assertNull(s.session(se.token(), t + 9 * 3_600_000L), "一个班（8h）后会话过期");
        for (int i = 0; i < 4; i++) {
            final int k = i;
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> s.login("dd", "wrong", t + k));
            assertTrue(e.getMessage().contains("还可尝试"));
        }
        assertTrue(assertThrows(IllegalArgumentException.class, () -> s.login("dd", "wrong", t + 10)).getMessage().contains("锁定"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> s.login("dd", "Dd@1", t + 20)).getMessage().contains("已锁定"),
                "锁定期间正确口令也不能登录");
        assertEquals("王调度", s.login("dd", "Dd@1", t + 6 * 60_000L).name(), "5 分钟后解锁");
        assertTrue(UserStore.permits("调度主任", "REMOTE_CONTROL"));
        assertFalse(UserStore.permits("值班员", "REMOTE_CONTROL"));
        assertFalse(UserStore.permits("安全监控工", "BACKUP"));
        s.logout(se.token());
        assertNull(s.session(se.token(), t + 2000));
    }
}
