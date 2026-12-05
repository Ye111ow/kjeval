package cn.edu.cumt.kjeval.datasource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 公开数据集回放。读取每秒一行的 CSV（首列为时间，其余为各通道数值），
 * 按“启动后经过的时间 × 回放倍速”定位当前行，循环播放。
 * 默认数据为 Kozielski 等公开的 Methane 数据集片段（CC BY 4.0，DOI 10.17632/yd7vw4c5mk.1）。
 */
public final class DatasetReplaySource implements SensorSource {
    public static final String BUILTIN = "data/methane_20140412_0400-0800.csv";
    private final String location;
    private final double speed;
    private final long offsetRows;
    private String[] columns;
    private String[] times;
    private double[][] values;
    private long startMillis;

    /**
     * @param location   CSV 路径；以 "classpath:" 开头时从类路径读取
     * @param speed      回放倍速，1 表示真实时间
     * @param offsetRows 从第几行开始播放
     */
    public DatasetReplaySource(String location, double speed, long offsetRows) {
        this.location = location;
        this.speed = speed <= 0 ? 1 : speed;
        this.offsetRows = Math.max(0, offsetRows);
    }

    public static DatasetReplaySource builtin(double speed, long offsetRows) {
        return new DatasetReplaySource("classpath:" + BUILTIN, speed, offsetRows);
    }

    @Override
    public String name() {
        return "公开数据集回放";
    }

    @Override
    public String provenance() {
        return "Kozielski M. 等, Methane 数据集（波兰煤矿，1s），Mendeley Data, DOI 10.17632/yd7vw4c5mk.1, CC BY 4.0；"
                + "回放倍速 " + speed + "；文件 " + location;
    }

    @Override
    public void start() throws IOException {
        List<String> lines = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(open(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.isBlank()) {
                    lines.add(line);
                }
            }
        }
        columns = lines.get(0).replace("\"", "").split(",");
        times = new String[lines.size() - 1];
        values = new double[lines.size() - 1][columns.length];
        for (int i = 1; i < lines.size(); i++) {
            String[] p = lines.get(i).replace("\"", "").split(",");
            times[i - 1] = p[0];
            for (int c = 1; c < columns.length && c < p.length; c++) {
                try {
                    values[i - 1][c] = Double.parseDouble(p[c]);
                } catch (NumberFormatException e) {
                    values[i - 1][c] = Double.NaN;
                }
            }
        }
        startMillis = System.currentTimeMillis();
    }

    private InputStream open() throws IOException {
        if (location.startsWith("classpath:")) {
            InputStream in = DatasetReplaySource.class.getResourceAsStream(location.substring("classpath:".length()));
            if (in == null) {
                throw new IOException("类路径中找不到 " + location);
            }
            return in;
        }
        return Files.newInputStream(Path.of(location));
    }

    /** 当前播放到的行号。 */
    public int currentRow() {
        long elapsed = System.currentTimeMillis() - startMillis;
        return (int) ((offsetRows + (long) (elapsed / 1000.0 * speed)) % values.length);
    }

    /** 当前行在原数据中的时间戳，用于界面显示“数据时间”。 */
    public String currentDataTime() {
        return times[currentRow()];
    }

    public int rows() {
        return values.length;
    }

    @Override
    public Map<String, Reading> sample() {
        int row = currentRow();
        long now = System.currentTimeMillis();
        Map<String, Reading> out = new HashMap<>();
        for (int c = 1; c < columns.length; c++) {
            double v = values[row][c];
            out.put(columns[c], Double.isNaN(v) ? Reading.invalid(columns[c], now) : new Reading(columns[c], v, true, now));
        }
        return out;
    }
}
