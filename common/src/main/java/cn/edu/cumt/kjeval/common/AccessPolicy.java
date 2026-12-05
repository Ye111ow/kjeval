package cn.edu.cumt.kjeval.common;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.List;

/**
 * 控制类接口的来源地址访问控制。
 * 中心站查询接口中的写操作（报警处置、模拟主机故障）、分站测试接口、链路故障服务控制接口都能改变被测系统状态，
 * 只允许两类来源：本机（同一主机上的进程），或者白名单网段（lab 模式为地面核心区 172.22.17.0/24）。
 * 依据：《煤矿安全规程》(2025)第527条要求安全监控网络经网络安全设备与其他网络互联，
 * 本平台在应用层对控制入口做同样的网段限制，被拒绝的连接写入审计记录。
 */
public final class AccessPolicy {
    private final List<int[]> nets = new ArrayList<>();
    private final String spec;

    private AccessPolicy(String spec) {
        this.spec = spec;
        for (String part : spec.split(",")) {
            String p = part.trim();
            if (p.isEmpty()) {
                continue;
            }
            String[] ab = p.split("/");
            int bits = ab.length > 1 ? Integer.parseInt(ab[1]) : 32;
            int mask = bits == 0 ? 0 : -1 << (32 - bits);
            nets.add(new int[]{(int) Ipv4.toLong(ab[0]) & mask, mask});
        }
    }

    /** 解析形如 “127.0.0.0/8,172.22.17.0/24” 的白名单。 */
    public static AccessPolicy of(String spec) {
        return new AccessPolicy(spec);
    }

    /** 按运行模式取默认白名单：两种模式都允许本机回环，lab 模式另外允许地面核心区网段。 */
    public static AccessPolicy forMode(boolean lab) {
        return of(lab ? "127.0.0.0/8,172.22.17.0/24" : "127.0.0.0/8");
    }

    /** 来源地址在白名单网段内，或者是本机某个网卡上的地址（同机进程），则允许。 */
    public boolean allows(InetAddress remote) {
        if (remote == null) {
            return false;
        }
        if (remote instanceof Inet4Address) {
            int a = (int) Ipv4.toLong(remote.getHostAddress());
            for (int[] n : nets) {
                if ((a & n[1]) == n[0]) {
                    return true;
                }
            }
        }
        if (remote.isLoopbackAddress()) {
            return true;
        }
        try {
            return NetworkInterface.getByInetAddress(remote) != null;
        } catch (SocketException e) {
            return false;
        }
    }

    @Override
    public String toString() {
        return spec + "（及本机地址）";
    }
}
