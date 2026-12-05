package cn.edu.cumt.kjeval.common;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 控制接口来源地址白名单。 */
class AccessPolicyTest {
    @Test
    void labAllowsCoreSubnetAndLoopbackOnly() throws Exception {
        AccessPolicy lab = AccessPolicy.forMode(true);
        assertTrue(lab.allows(InetAddress.getByName("172.22.17.20")), "测评控制台所在核心区网段");
        assertTrue(lab.allows(InetAddress.getByName("172.22.17.31")));
        assertTrue(lab.allows(InetAddress.getByName("127.0.0.1")), "本机");
        assertFalse(lab.allows(InetAddress.getByName("172.22.25.7")), "井下区域网段不能发起控制");
        assertFalse(lab.allows(InetAddress.getByName("10.1.2.3")), "其他网络");
        assertFalse(lab.allows(null));
    }

    @Test
    void devAllowsOnlyLocal() throws Exception {
        AccessPolicy dev = AccessPolicy.forMode(false);
        assertTrue(dev.allows(InetAddress.getByName("127.0.0.1")));
        assertFalse(dev.allows(InetAddress.getByName("172.22.17.20")));
    }

    @Test
    void customSpecMasks() throws Exception {
        AccessPolicy p = AccessPolicy.of("172.22.16.0/20");
        assertTrue(p.allows(InetAddress.getByName("172.22.31.255")));
        assertFalse(p.allows(InetAddress.getByName("172.22.32.1")));
    }
}
