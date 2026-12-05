package cn.edu.cumt.kjeval.common;

import java.util.HashMap;
import java.util.Map;

/** 命令行参数：形如 --name value 的成对参数，统一解析与取默认值。 */
public final class Args {
    private final Map<String, String> values;

    private Args(Map<String, String> values) {
        this.values = values;
    }

    public static Args parse(String[] args) {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i + 1 < args.length; i += 2) {
            m.put(args[i].replaceFirst("^--", ""), args[i + 1]);
        }
        return new Args(m);
    }

    public String get(String name, String def) {
        return values.getOrDefault(name, def);
    }

    public String get(String name) {
        return values.get(name);
    }

    public boolean has(String name) {
        return values.containsKey(name);
    }

    public boolean flag(String name, boolean def) {
        return values.containsKey(name) ? Boolean.parseBoolean(values.get(name)) : def;
    }

    public long num(String name, long def) {
        return values.containsKey(name) ? Long.parseLong(values.get(name)) : def;
    }

    public Map<String, String> asMap() {
        return Map.copyOf(values);
    }
}
