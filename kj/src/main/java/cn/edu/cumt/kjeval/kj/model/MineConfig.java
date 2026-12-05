package cn.edu.cumt.kjeval.kj.model;

import java.util.List;

/**
 * 整个仿真监控系统的配置。
 *
 * @param mineCode     矿井编码（20 位，138 号文测点编码的前缀；演示用虚拟编码）
 * @param mineName     矿井名称（虚拟）
 * @param systemModel  系统型号（写入联网上传 CDDY 文件首行）
 * @param mode         dev 或 lab，决定地址规划
 * @param pollMs       中心站巡检（轮询）周期
 * @param replaySpeed  数据集回放倍速
 * @param regions      井下区域
 * @param remoteRules  异地断电规则
 * @param defects      缺陷开关
 * @param uploadDir    联网上传文件输出目录
 */
public record MineConfig(String mineCode, String mineName, String systemModel, String mode, long pollMs,
                         double replaySpeed, List<RegionConfig> regions, List<RemoteRule> remoteRules,
                         Defects defects, String uploadDir) {
    public RegionConfig region(int id) {
        return regions.stream().filter(r -> r.id() == id).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("没有区域 " + id));
    }

    public Topology topology() {
        return new Topology("lab".equalsIgnoreCase(mode));
    }

    public MineConfig withDefects(Defects d) {
        return new MineConfig(mineCode, mineName, systemModel, mode, pollMs, replaySpeed, regions, remoteRules, d, uploadDir);
    }

    public MineConfig withMode(String m) {
        return new MineConfig(mineCode, mineName, systemModel, m, pollMs, replaySpeed, regions, remoteRules, defects, uploadDir);
    }

    public MineConfig withUploadDir(String dir) {
        return new MineConfig(mineCode, mineName, systemModel, mode, pollMs, replaySpeed, regions, remoteRules, defects, dir);
    }
}
