package cn.edu.cumt.kjeval.common;

/** IPv4 地址与整数之间的转换工具。 */
public final class Ipv4 {
    private Ipv4() {
    }

    public static long toLong(String ip) {
        String[] parts = ip.trim().split("\\.");
        if (parts.length != 4) {
            throw new IllegalArgumentException("不是合法的 IPv4 地址: " + ip);
        }
        long value = 0;
        for (String p : parts) {
            int octet = Integer.parseInt(p);
            if (octet < 0 || octet > 255) {
                throw new IllegalArgumentException("IPv4 字段越界: " + ip);
            }
            value = (value << 8) | octet;
        }
        return value;
    }

    public static String fromLong(long value) {
        return ((value >> 24) & 0xFF) + "." + ((value >> 16) & 0xFF) + "."
                + ((value >> 8) & 0xFF) + "." + (value & 0xFF);
    }

    public static boolean isValid(String ip) {
        try {
            toLong(ip);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 返回地址所在 /24 网段的前三段，例如 172.22.18.10 返回 172.22.18。 */
    public static String subnet24(String ip) {
        return ip.substring(0, ip.lastIndexOf('.'));
    }
}
