package cn.edu.cumt.kjeval.datasource.hw;

import cn.edu.cumt.kjeval.datasource.Quality;

/**
 * 设备模板中的一个点位（参照 EdgeX device profile 的 deviceResources、Neuron 的 tag）。
 *
 * @param name      点位名，在设备内唯一，如 CH4、DO1、FEED1
 * @param table     Modbus 数据区：COIL（线圈，可写开关量）、DISCRETE（离散输入）、INPUT（输入寄存器）、HOLDING（保持寄存器）
 * @param offset    数据区内地址，从 0 开始（协议地址；手册上的 40001 对应 HOLDING 0）
 * @param type      数据类型：BOOL、INT16、UINT16、INT32、UINT32、FLOAT32
 * @param wordOrder 32 位类型的字序：AB（高字在前，默认）或 BA
 * @param access    R、W 或 RW
 * @param unit      工程单位，如 %CH4、m/s、℃、ppm
 * @param rawLow    原始量程下限（如 4～20mA 信号按 µA 计时为 4000）
 * @param rawHigh   原始量程上限（如 20000）
 * @param engLow    工程量程下限（如 0 %CH4）
 * @param engHigh   工程量程上限（如 4 %CH4）。四个量程都为空时不换算
 * @param faultBelow 原始值低于此值判为传感器故障（断线），可空
 * @param overAbove  原始值高于此值判为超量程，可空
 * @param desc      说明
 */
public record Resource(String name, Table table, int offset, DataType type, String wordOrder, String access,
                       String unit, Double rawLow, Double rawHigh, Double engLow, Double engHigh,
                       Double faultBelow, Double overAbove, String desc) {
    public enum Table { COIL, DISCRETE, INPUT, HOLDING }

    public enum DataType { BOOL, INT16, UINT16, INT32, UINT32, FLOAT32 }

    public Resource {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("点位名不能为空");
        }
        if (table == null || type == null) {
            throw new IllegalArgumentException("点位 " + name + " 缺少 table 或 type");
        }
        if ((table == Table.COIL || table == Table.DISCRETE) != (type == DataType.BOOL)) {
            throw new IllegalArgumentException("点位 " + name + "：线圈与离散输入只能是 BOOL，寄存器不能是 BOOL");
        }
        if (offset < 0 || offset > 0xFFFF) {
            throw new IllegalArgumentException("点位 " + name + " 地址越界：" + offset);
        }
        boolean anyRange = rawLow != null || rawHigh != null || engLow != null || engHigh != null;
        boolean allRange = rawLow != null && rawHigh != null && engLow != null && engHigh != null;
        if (anyRange && !allRange) {
            throw new IllegalArgumentException("点位 " + name + "：rawLow、rawHigh、engLow、engHigh 要么都给出，要么都不给");
        }
        if (allRange && rawHigh.doubleValue() == rawLow.doubleValue()) {
            throw new IllegalArgumentException("点位 " + name + "：原始量程上下限相同");
        }
        wordOrder = wordOrder == null ? "AB" : wordOrder;
        access = access == null ? "R" : access;
        if ((table == Table.DISCRETE || table == Table.INPUT) && access.contains("W")) {
            throw new IllegalArgumentException("点位 " + name + "：离散输入和输入寄存器只读");
        }
    }

    /** 占用的寄存器数（开关量为 1 位）。 */
    public int width() {
        return switch (type) {
            case INT32, UINT32, FLOAT32 -> 2;
            default -> 1;
        };
    }

    public boolean writable() {
        return access.contains("W");
    }

    /** 由寄存器（或位）原始字解码为原始数值。words 长度等于 width()。 */
    public double decode(int[] words) {
        return switch (type) {
            case BOOL -> words[0] != 0 ? 1 : 0;
            case INT16 -> (short) words[0];
            case UINT16 -> words[0] & 0xFFFF;
            case INT32 -> join(words);
            case UINT32 -> join(words) & 0xFFFFFFFFL;
            case FLOAT32 -> Float.intBitsToFloat(join(words));
        };
    }

    /** 由原始数值编码为寄存器字（写输出、仿真设备用）。 */
    public int[] encode(double raw) {
        return switch (type) {
            case BOOL -> new int[]{raw != 0 ? 1 : 0};
            case INT16, UINT16 -> new int[]{(int) Math.round(raw) & 0xFFFF};
            case INT32, UINT32 -> split((int) Math.round(raw));
            case FLOAT32 -> split(Float.floatToIntBits((float) raw));
        };
    }

    private int join(int[] w) {
        int hi = wordOrder.equals("BA") ? w[1] : w[0];
        int lo = wordOrder.equals("BA") ? w[0] : w[1];
        return ((hi & 0xFFFF) << 16) | (lo & 0xFFFF);
    }

    private int[] split(int v) {
        int hi = (v >>> 16) & 0xFFFF;
        int lo = v & 0xFFFF;
        return wordOrder.equals("BA") ? new int[]{lo, hi} : new int[]{hi, lo};
    }

    /** 原始值线性换算为工程量；未给量程时原样返回。 */
    public double toEng(double raw) {
        if (rawLow == null) {
            return raw;
        }
        return engLow + (raw - rawLow) * (engHigh - engLow) / (rawHigh - rawLow);
    }

    /** 工程量反算为原始值。 */
    public double toRaw(double eng) {
        if (rawLow == null) {
            return eng;
        }
        return rawLow + (eng - engLow) * (rawHigh - rawLow) / (engHigh - engLow);
    }

    /** 按原始值判断质量：低于断线判据为传感器故障，高于超量程判据为超量程。 */
    public Quality judge(double raw) {
        if (Double.isNaN(raw)) {
            return Quality.SENSOR_FAULT;
        }
        if (faultBelow != null && raw < faultBelow) {
            return Quality.SENSOR_FAULT;
        }
        if (overAbove != null && raw > overAbove) {
            return Quality.OVER_RANGE;
        }
        return Quality.GOOD;
    }
}
