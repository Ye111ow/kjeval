package cn.edu.cumt.kjeval.kj.model;

/**
 * 地址规划。lab 模式只使用指派网段 172.22.17～172.22.36：
 * <ul>
 *   <li>172.22.17.10 / .11：地面中心站主机 A / 主机 B（双机热备），.20 测评控制台；</li>
 *   <li>172.22.N.10：区域 N 的井下分站（数据端口 5100，测试接口 5101）；</li>
 *   <li>172.22.N.2：区域 N 分站—中心站链路上的故障注入代理（5100）。</li>
 * </ul>
 * dev 模式全部绑定 127.0.0.1，用端口区分。
 */
public record Topology(boolean lab) {
    public static final String CORE = "172.22.17";

    public String stationHost(int region) {
        return lab ? "172.22." + region + ".10" : "127.0.0.1";
    }

    public int stationDataPort(int region) {
        return lab ? 5100 : 6000 + region;
    }

    public int stationTestPort(int region) {
        return lab ? 5101 : 6100 + region;
    }

    /** 中心站连接分站时使用的链路地址（经过故障代理）。 */
    public String linkHost(int region) {
        return lab ? "172.22." + region + ".2" : "127.0.0.1";
    }

    public int linkPort(int region) {
        return lab ? 5100 : 6200 + region;
    }

    /** 测评控制台（桌面端与测评引擎所在节点）。 */
    public String consoleHost() {
        return lab ? CORE + ".20" : "127.0.0.1";
    }

    public String centerHost(char role) {
        return lab ? CORE + (role == 'A' ? ".10" : ".11") : "127.0.0.1";
    }

    /** 查询接口端口。避开 7000（macOS 隔空播放接收器占用）。 */
    public int centerApiPort(char role) {
        return lab ? 7400 : (role == 'A' ? 7400 : 7401);
    }

    public int centerHeartbeatPort(char role) {
        return lab ? 7500 : (role == 'A' ? 7500 : 7501);
    }
}
