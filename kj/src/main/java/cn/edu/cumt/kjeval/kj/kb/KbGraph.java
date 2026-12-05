package cn.edu.cumt.kjeval.kj.kb;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 知识关系图（内存邻接表）。节点：出处、条款、规则、角色、地点、测点类型、级别、预案、测评项；
 * 边：条款—出自→出处、规则—引用→条款、规则—作用于→角色/测点类型/地点、角色—位于→地点、地点—上风侧→地点、
 * 规则—输出→级别、预案—处置→规则/测点类型、预案—依据→条款、条款—提及→地点/测点类型、测评项—依据→条款。
 * <p>参考 Neo4j 词法图（Document←PART_OF←Chunk，实体挂在块上）的组织方式，每个实体都能回溯到所在的原文条款；
 * 实体用本体词典匹配得到，结果确定、可复现。
 */
public final class KbGraph {
    public record Node(String id, String type, String label, String detail) {
    }

    public record Edge(String from, String rel, String to, String note) {
    }

    private final Map<String, Node> nodes = new LinkedHashMap<>();
    private final List<Edge> edges = new ArrayList<>();
    private final Map<String, List<Edge>> adj = new LinkedHashMap<>();

    public Node node(String id, String type, String label, String detail) {
        return nodes.computeIfAbsent(id, k -> new Node(id, type, label, detail));
    }

    /** 加一条边；两端节点必须已存在，重复的边忽略。 */
    public void edge(String from, String rel, String to, String note) {
        if (!nodes.containsKey(from) || !nodes.containsKey(to)) {
            throw new IllegalArgumentException("关系图中没有节点 " + (nodes.containsKey(from) ? to : from));
        }
        Edge e = new Edge(from, rel, to, note == null ? "" : note);
        List<Edge> list = adj.computeIfAbsent(from, k -> new ArrayList<>());
        if (list.stream().anyMatch(x -> x.rel().equals(rel) && x.to().equals(to))) {
            return;
        }
        list.add(e);
        adj.computeIfAbsent(to, k -> new ArrayList<>()).add(e);
        edges.add(e);
    }

    public Node get(String id) {
        return nodes.get(id);
    }

    public List<Node> nodes() {
        return List.copyOf(nodes.values());
    }

    public List<Edge> edges() {
        return List.copyOf(edges);
    }

    /** 与某节点直接相连的边（出边与入边）。 */
    public List<Edge> around(String id) {
        return List.copyOf(adj.getOrDefault(id, List.of()));
    }

    /** 某节点的邻居中指定类型的节点。 */
    public List<Node> neighbors(String id, String type) {
        List<Node> out = new ArrayList<>();
        for (Edge e : around(id)) {
            Node n = nodes.get(e.from().equals(id) ? e.to() : e.from());
            if (n != null && (type == null || n.type().equals(type)) && !out.contains(n)) {
                out.add(n);
            }
        }
        return out;
    }

    public Map<String, Integer> nodeCounts() {
        Map<String, Integer> m = new TreeMap<>();
        nodes.values().forEach(n -> m.merge(n.type(), 1, Integer::sum));
        return m;
    }

    public Map<String, Integer> edgeCounts() {
        Map<String, Integer> m = new TreeMap<>();
        edges.forEach(e -> m.merge(e.rel(), 1, Integer::sum));
        return m;
    }
}
