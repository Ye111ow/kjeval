package cn.edu.cumt.kjeval.datasource.hw;

import cn.edu.cumt.kjeval.datasource.DatasetReplaySource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 启动硬件配置中定义的全部仿真 I/O 站。用法：IoStationCli config/hw-dev.json
 * 模拟量由公开数据集回放提供；没有真实 I/O 模块时用它代替，接上真实模块后不再运行本程序，并删去配置中的 simulators 即可。
 */
public final class IoStationCli {
    private IoStationCli() {
    }

    public static void main(String[] args) throws Exception {
        HwConfig cfg = HwConfig.load(Path.of(args.length > 0 ? args[0] : "config/hw-dev.json"));
        List<IoStationSimulator> started = new ArrayList<>();
        int k = 0;
        for (HwConfig.SimSpec s : cfg.simulators()) {
            DeviceSpec d = cfg.device(s.device());
            IoStationSimulator io = new IoStationSimulator(d, cfg.profile(d.profile()), s, DatasetReplaySource.builtin(1, 3600L * k++));
            io.start();
            started.add(io);
            System.out.println("仿真 I/O 站已启动：" + d.id() + "（" + cfg.profile(d.profile()).name() + "）" + d.endpoint()
                    + "，从站 " + d.unitId());
        }
        if (started.isEmpty()) {
            System.out.println("配置中没有 simulators，未启动任何仿真 I/O 站");
            return;
        }
        Thread.currentThread().join();
    }
}
