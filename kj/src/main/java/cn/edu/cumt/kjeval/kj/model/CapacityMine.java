package cn.edu.cumt.kjeval.kj.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 容量测评用矿井配置：区域 18 起连续 n 个分站（最多 19 个，即 172.22.18～172.22.36 全部网段），每个分站 m 个测点。
 * 测点数据复用公开数据集的甲烷、风速、温度通道（各分站从数据片段的不同位置开始回放）；
 * 甲烷测点按表 19“采区回风巷”门限只报警，不关联断电，避免容量测评中出现与本实验无关的断电动作。
 * 单个分站测点数上限取 32，依据厂商公开参数（KJ370-F(B) 分站最多接入 32 个传感器）。
 */
public final class CapacityMine {
    public static final int MAX_STATIONS = 19;
    public static final int MAX_POINTS = 32;

    private static final String[][] CHANNELS = {
            {"MM252", "METHANE"}, {"MM261", "METHANE"}, {"MM262", "METHANE"}, {"MM263", "METHANE"},
            {"MM264", "METHANE"}, {"MM256", "METHANE"}, {"AN422", "WIND"}, {"AN423", "WIND"},
            {"AN311", "WIND"}, {"TP1711", "TEMP"}};

    private CapacityMine() {
    }

    public static MineConfig create(String mode, int stations, int pointsPerStation, long pollMs) {
        if (stations < 1 || stations > MAX_STATIONS) {
            throw new IllegalArgumentException("分站数应在 1～" + MAX_STATIONS + " 之间");
        }
        if (pointsPerStation < 1 || pointsPerStation > MAX_POINTS) {
            throw new IllegalArgumentException("每站测点数应在 1～" + MAX_POINTS + " 之间");
        }
        List<RegionConfig> regions = new ArrayList<>();
        for (int k = 0; k < stations; k++) {
            int id = 18 + k;
            List<PointConfig> pts = new ArrayList<>();
            for (int i = 0; i < pointsPerStation; i++) {
                String[] ch = CHANNELS[i % CHANNELS.length];
                SensorKind kind = SensorKind.valueOf(ch[1]);
                String pid = String.format("P%02d", i + 1);
                Thresholds th = kind == SensorKind.METHANE ? Table19.of("采区回风巷") : null;
                pts.add(new PointConfig(pid, "分站" + id + "-" + kind.label() + pid, kind, "采区回风巷", th,
                        "dataset:" + ch[0], List.of(), false));
            }
            regions.add(new RegionConfig(id, "容量测评分站" + id, String.format("%02d", k + 1), pts,
                    List.of(new RelayConfig("K1", "分站" + id + "断电器", "（容量测评不关联断电）", false)), null));
        }
        return new MineConfig("320311B0010000000001", "容量测评矿井（虚拟）", "KJEval-SIM", mode, pollMs, 1.0,
                regions, List.of(), Defects.none(), "runtime/capacity/upload");
    }

    /** 一个分站一次轮询事务在链路上传输的字节数（轮询帧 + 只含最新一条采样的数据帧）。 */
    public static int transactionBytes(int points, int relays) {
        int poll = 10 + 4;
        int sample = 4 + 8 + 1 + 5 * points + 1 + relays;
        int data = 10 + 2 + sample;
        return poll + data;
    }
}
