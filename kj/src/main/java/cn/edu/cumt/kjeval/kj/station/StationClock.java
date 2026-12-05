package cn.edu.cumt.kjeval.kj.station;

/**
 * 分站时钟。分站的实时时钟上电后与中心站存在误差（仿真中按区域号给出固定的初始误差，幅度 1.5～3.5s，属于模拟值），
 * 中心站对时后加上校正量。采样时间戳、事件时间都取校正后的时间，因此报警记录和联网上传文件中的时刻与中心站一致。
 */
public final class StationClock {
    private final long skewMs;
    private volatile long correctionMs;

    public StationClock(long skewMs) {
        this.skewMs = skewMs;
    }

    /** 仿真用的初始误差：由区域号确定，便于复现。 */
    public static long simulatedSkew(int region) {
        long magnitude = 1500 + Math.floorMod(region * 7919L, 2001L);
        return region % 2 == 0 ? magnitude : -magnitude;
    }

    /** 分站当前时间（含初始误差与对时校正）。 */
    public long now() {
        return System.currentTimeMillis() + skewMs + correctionMs;
    }

    /** 按中心站给出的偏差调整：offset 为“分站时间 − 中心站时间”的估计值。 */
    public void adjust(long offsetMs) {
        correctionMs -= offsetMs;
    }

    public long skewMs() {
        return skewMs;
    }

    public long correctionMs() {
        return correctionMs;
    }
}
