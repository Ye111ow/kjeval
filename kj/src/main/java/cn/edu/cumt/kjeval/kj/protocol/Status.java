package cn.edu.cumt.kjeval.kj.protocol;

/** 实时数据状态位（安监总厅规划〔2016〕138 号附件表 7）。 */
public final class Status {
    public static final int ALARM = 1;
    public static final int CUT = 1 << 1;
    public static final int CALIBRATE = 1 << 2;
    public static final int OVER_RANGE = 1 << 3;
    public static final int STATION_FAULT = 1 << 4;
    public static final int NOT_POLLED = 1 << 5;
    public static final int PAUSED = 1 << 6;
    public static final int SENSOR_FAULT = 1 << 7;

    public static final int RELAY_POWER = 1;
    public static final int RELAY_FEED = 1 << 1;
    public static final int RELAY_FAN_LOCK = 1 << 2;

    private Status() {
    }

    public static String describe(int s) {
        if (s == 0) {
            return "正常";
        }
        StringBuilder sb = new StringBuilder();
        String[] names = {"报警", "断电", "标校", "超量程", "分站故障", "不巡检", "暂停", "传感器故障"};
        for (int i = 0; i < 8; i++) {
            if ((s & (1 << i)) != 0) {
                sb.append(sb.isEmpty() ? "" : "、").append(names[i]);
            }
        }
        return sb.toString();
    }
}
