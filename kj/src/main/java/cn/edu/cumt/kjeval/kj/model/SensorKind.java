package cn.edu.cumt.kjeval.kj.model;

/**
 * 测点类型。编码与单位取自安监总厅规划〔2016〕138 号附件表 2～表 4：
 * MN 模拟量、KG 开关量；0001 环境瓦斯、0002 风速、0003 环境温度、0004 一氧化碳、
 * 1001 局部通风机、1004 设备开停、1009 断电器、1011 馈电器、0016 频率。
 */
public enum SensorKind {
    METHANE("甲烷", "%CH4", "MN", "0001", 0, 4),
    WIND("风速", "m/s", "MN", "0002", -15, 15),
    TEMP("温度", "℃", "MN", "0003", 0, 40),
    CO("一氧化碳", "ppm", "MN", "0004", 0, 500),
    FAN("局部通风机开停", "", "KG", "1001", 0, 1),
    EQUIPMENT("设备开停", "", "KG", "1004", 0, 1),
    /** 采煤机牵引速度（变频器频率，Hz；数据论文：100Hz 约合 20m/min）。138 号文表 3 编码 0016“频率”。 */
    FREQ("牵引速度", "Hz", "MN", "0016", 0, 100),
    /** 采煤机牵引方向（1 向左 / 0 向右）。138 号文无专门编码，借用 1004“设备开停”。 */
    SHEARER_DIR("采煤机牵引方向", "", "KG", "1004", 0, 1);

    private final String label;
    private final String unit;
    private final String valueType;
    private final String typeCode;
    private final double low;
    private final double high;

    SensorKind(String label, String unit, String valueType, String typeCode, double low, double high) {
        this.label = label;
        this.unit = unit;
        this.valueType = valueType;
        this.typeCode = typeCode;
        this.low = low;
        this.high = high;
    }

    public String label() {
        return label;
    }

    public String unit() {
        return unit;
    }

    public String valueType() {
        return valueType;
    }

    public String typeCode() {
        return typeCode;
    }

    /** 量程下限（低浓度载体催化甲烷传感器按 0～4%CH4）。 */
    public double low() {
        return low;
    }

    public double high() {
        return high;
    }

    public boolean analog() {
        return "MN".equals(valueType);
    }
}
