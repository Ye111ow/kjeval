package cn.edu.cumt.kjeval.kj.model;

/**
 * 被测系统的缺陷开关（用于演示测评平台能够发现问题）。全部为 false 时为“合规配置”。
 *
 * @param noLocalControl 分站不做就地控制，断电依赖中心站下发（断网时不能断电）
 * @param noResume       分站不支持断线续传
 * @param naiveFraming   中心站把一次读取当作一帧（拆包、粘包时解析出错）
 * @param noReadTimeout  中心站轮询不设读超时（连接半开时长时间无法发现分站不通）
 * @param slowFailover   备机判定主机故障的时间过长（超过 60s）
 * @param noTimeSync     分站不执行中心站的对时命令（时钟误差一直保留）
 * @param dropOnBadFrame 中心站收到一帧校验失败的应答就断开并重建链路（单个误码即导致重连、重新对时）
 * @param noHistSync     备用主机不复制工作主机的历史库（切换后新工作主机上查不到切换前的历史数据）
 */
public record Defects(boolean noLocalControl, boolean noResume, boolean naiveFraming, boolean noReadTimeout,
                      boolean slowFailover, boolean noTimeSync, boolean dropOnBadFrame, boolean noHistSync) {
    public static Defects none() {
        return new Defects(false, false, false, false, false, false, false, false);
    }

    public static Defects all() {
        return new Defects(true, true, true, true, true, true, true, true);
    }

    public boolean any() {
        return noLocalControl || noResume || naiveFraming || noReadTimeout || slowFailover || noTimeSync || dropOnBadFrame || noHistSync;
    }
}
