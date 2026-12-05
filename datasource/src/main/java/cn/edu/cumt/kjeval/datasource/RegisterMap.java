package cn.edu.cumt.kjeval.datasource;

/**
 * Modbus 寄存器到数据通道的映射。保持寄存器为 16 位，实际值 = 原始值 / scale。
 * 常见约定：甲烷 ×100（分辨率 0.01%CH4），风速 ×100，温度 ×10，一氧化碳 ×1（ppm）。
 *
 * @param channel 通道名
 * @param unitId  从站地址
 * @param address 保持寄存器地址（从 0 开始）
 * @param scale   缩放系数
 * @param signed  是否按有符号数解析
 */
public record RegisterMap(String channel, int unitId, int address, double scale, boolean signed) {
    public double decode(int raw16) {
        int v = signed ? (short) raw16 : raw16 & 0xFFFF;
        return v / scale;
    }

    public int encode(double value) {
        return ((int) Math.round(value * scale)) & 0xFFFF;
    }
}
