package cn.edu.cumt.kjeval.datasource;

/**
 * 一个数据通道的读数。
 *
 * @param channel 通道名（数据集列名、模拟通道名或寄存器别名）
 * @param value   数值
 * @param valid   是否有效；断线、通信失败时为 false
 * @param time    数据时间（毫秒）
 * @param quality 读数质量；valid 为 true 当且仅当 quality 为 GOOD
 */
public record Reading(String channel, double value, boolean valid, long time, Quality quality) {
    public Reading {
        quality = quality == null ? (valid ? Quality.GOOD : Quality.NO_CONNECTION) : quality;
        valid = quality == Quality.GOOD;
    }

    public Reading(String channel, double value, boolean valid, long time) {
        this(channel, value, valid, time, valid ? Quality.GOOD : Quality.NO_CONNECTION);
    }

    public static Reading invalid(String channel, long time) {
        return new Reading(channel, Double.NaN, false, time);
    }

    public static Reading bad(String channel, double value, long time, Quality q) {
        return new Reading(channel, value, false, time, q);
    }
}
