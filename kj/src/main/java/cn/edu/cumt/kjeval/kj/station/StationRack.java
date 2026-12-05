package cn.edu.cumt.kjeval.kj.station;

import cn.edu.cumt.kjeval.common.Args;
import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.common.Log;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 分站机架：在一个进程中运行多台分站。每台分站仍然绑定自己的地址和端口（lab 模式为 172.22.N.10），
 * 对中心站而言与独立部署的分站没有区别。用于容量测评时一次启动多达 19 台分站，避免开 19 个虚拟机进程。
 */
public final class StationRack {
    private StationRack() {
    }

    /** 用法：StationRack --config 配置文件 [--regions 18-36 或 18,19,20] [--defects none] */
    public static void main(String[] args) throws Exception {
        Args a = Args.parse(args);
        Log.init("rack");
        MineConfig mine = Json.read(Path.of(a.get("config", "config/mine-dev.json")), MineConfig.class);
        mine = mine.withDefects(DefectArgs.parse(a.get("defects", "none")));
        List<Integer> ids = parse(a.get("regions"), mine);
        List<Substation> started = new ArrayList<>();
        for (int id : ids) {
            Substation s = new Substation(mine, id, null);
            s.start();
            started.add(s);
        }
        Log.info("分站机架已启动 " + started.size() + " 台分站：" + ids);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> started.forEach(Substation::close)));
        Thread.currentThread().join();
    }

    static List<Integer> parse(String spec, MineConfig mine) {
        List<Integer> out = new ArrayList<>();
        if (spec == null || spec.isBlank()) {
            mine.regions().forEach(r -> out.add(r.id()));
            return out;
        }
        for (String part : spec.split(",")) {
            if (part.contains("-")) {
                String[] ab = part.split("-");
                for (int i = Integer.parseInt(ab[0].trim()); i <= Integer.parseInt(ab[1].trim()); i++) {
                    out.add(i);
                }
            } else {
                out.add(Integer.parseInt(part.trim()));
            }
        }
        out.removeIf(id -> mine.regions().stream().map(RegionConfig::id).noneMatch(x -> x == id));
        return out;
    }
}
