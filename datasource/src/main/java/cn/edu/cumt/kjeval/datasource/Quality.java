package cn.edu.cumt.kjeval.datasource;

/**
 * 读数质量（参照 OPC UA StatusCode 与 ioBroker 质量码的做法）。质量不好的读数不参与正常的超限判定，
 * 由分站按“传感器故障 / 超量程 / 通信中断”处理，并据此执行故障闭锁。
 */
public enum Quality {
    GOOD("正常"),
    NO_CONNECTION("通信中断"),
    SENSOR_FAULT("传感器故障（断线）"),
    OVER_RANGE("超量程"),
    STALE("数据过期"),
    CONFIG_ERROR("配置错误");

    private final String label;

    Quality(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
