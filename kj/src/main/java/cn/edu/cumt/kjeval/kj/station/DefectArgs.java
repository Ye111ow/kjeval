package cn.edu.cumt.kjeval.kj.station;

import cn.edu.cumt.kjeval.kj.model.Defects;

import java.util.Set;

/** 命令行缺陷参数：none、all，或逗号分隔的名称（noLocalControl,noResume,naiveFraming,noReadTimeout,slowFailover,noTimeSync,dropOnBadFrame,noHistSync）。 */
public final class DefectArgs {
    private DefectArgs() {
    }

    public static Defects parse(String s) {
        if (s == null || s.isBlank() || s.equals("none")) {
            return Defects.none();
        }
        if (s.equals("all")) {
            return Defects.all();
        }
        Set<String> k = Set.of(s.split(","));
        return new Defects(k.contains("noLocalControl"), k.contains("noResume"), k.contains("naiveFraming"),
                k.contains("noReadTimeout"), k.contains("slowFailover"), k.contains("noTimeSync"),
                k.contains("dropOnBadFrame"), k.contains("noHistSync"));
    }
}
