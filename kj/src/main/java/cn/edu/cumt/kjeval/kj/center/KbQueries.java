package cn.edu.cumt.kjeval.kj.center;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.kj.kb.ClauseCorpus;
import cn.edu.cumt.kjeval.kj.kb.KbGraph;
import cn.edu.cumt.kjeval.kj.kb.KbLibrary;
import cn.edu.cumt.kjeval.kj.kb.KbModel;
import cn.edu.cumt.kjeval.kj.kb.TextIndex;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Set;

/**
 * 中心站的知识查询接口：条款检索（KB_SEARCH）、条款详情与关联（KB_CLAUSE）、报警处置指引（KB_PLAYBOOK）。
 * 值班终端通过网络调用，返回的每一条结论都带出处、条号和核实级别。
 */
final class KbQueries {
    private final KbLibrary lib;
    private final MineConfig mine;

    KbQueries(KbLibrary lib, MineConfig mine) {
        this.lib = lib;
        this.mine = mine;
    }

    /** 请求：q 查询；k 条数（默认 8，最多 30）；type 条款/规则/处置（空为全部）；source 出处编号（可空）。 */
    Packet search(Packet req) {
        String q = req.str("q", "").strip();
        if (q.isEmpty()) {
            return Packet.error("查询不能为空");
        }
        int k = (int) Math.max(1, Math.min(30, req.num("k", 8)));
        String type = req.str("type", "");
        String source = req.str("source", "");
        TextIndex.Result r = lib.index().search(q, k, type.isEmpty() ? null : Set.of(type), source.isEmpty() ? null : source);
        ArrayNode items = Json.MAPPER.createArrayNode();
        for (TextIndex.Hit h : r.hits()) {
            ObjectNode o = items.addObject();
            TextIndex.Doc d = h.doc();
            o.put("id", d.id()).put("type", d.type()).put("score", Math.round(h.score() * 100) / 100.0)
                    .put("coverage", Math.round(h.coverage() * 100) / 100.0).put("exact", h.exact()).put("snippet", h.snippet());
            ArrayNode marks = o.putArray("marks");
            h.marks().forEach(m -> marks.addArray().add(m[0]).add(m[1]));
            describe(o, d.id(), d.type());
        }
        return Packet.ok().put("grounded", r.grounded()).put("note", r.note()).putNode("items", items);
    }

    /** 请求：id 条款编号（如 GZ2025#193）。返回全文与关系图中的直接关联。 */
    Packet clause(Packet req) {
        String id = req.str("id", "");
        ClauseCorpus.Clause c = lib.corpus().get(id);
        if (c == null) {
            return Packet.error("没有条款 " + id);
        }
        ObjectNode o = Json.MAPPER.createObjectNode();
        describe(o, id, "条款");
        o.put("text", c.text());
        ArrayNode rel = o.putArray("relations");
        for (KbGraph.Edge e : lib.graph().around("C:" + id)) {
            String other = e.from().equals("C:" + id) ? e.to() : e.from();
            KbGraph.Node n = lib.graph().get(other);
            rel.addObject().put("rel", e.rel()).put("out", e.from().equals("C:" + id)).put("id", other)
                    .put("type", n.type()).put("label", n.label()).put("note", e.note());
        }
        return Packet.ok().putNode("clause", o);
    }

    /**
     * 处置指引。请求：code 异常编码、region 与 target 用于查测点类型，或 rule 知识库规则编号。
     * 返回适用的预案，每一步附依据条款的原文（定位到项）。
     */
    Packet playbook(Packet req) {
        String code = req.str("code", null);
        String rule = req.str("rule", null);
        String kind = null;
        String target = req.str("target", "");
        int region = (int) req.num("region", 0);
        if (region > 0 && !target.isEmpty()) {
            PointConfig p = mine.region(region).points().stream().filter(x -> x.id().equals(target)).findFirst().orElse(null);
            kind = p == null ? null : p.kind().name();
        }
        ArrayNode items = Json.MAPPER.createArrayNode();
        for (KbModel.Playbook p : lib.playbooksFor(code, kind, rule)) {
            ObjectNode o = items.addObject().put("id", p.id()).put("name", p.name());
            ArrayNode steps = o.putArray("steps");
            for (KbLibrary.ResolvedStep s : lib.resolve(p)) {
                ObjectNode so = steps.addObject().put("who", s.step().who()).put("do", s.step().text());
                ArrayNode cites = so.putArray("cites");
                for (ClauseCorpus.Cite c : s.cites()) {
                    ClauseCorpus.Clause cl = lib.corpus().get(c.clauseId());
                    KbModel.Source src = lib.source(cl.source());
                    String item = cl.item(c.sub());
                    cites.addObject().put("id", cl.id()).put("cite", shortTitle(src) + " " + cl.label() + c.sub())
                            .put("verify", src.verify()).put("text", item.isEmpty() ? abbreviate(cl.text(), 160) : item);
                }
            }
        }
        return Packet.ok().put("kind", kind == null ? "" : kind).putNode("items", items);
    }

    private void describe(ObjectNode o, String id, String type) {
        switch (type) {
            case "条款" -> {
                ClauseCorpus.Clause c = lib.corpus().get(id);
                KbModel.Source s = lib.source(c.source());
                o.put("source", c.source()).put("sourceTitle", s.title()).put("verify", s.verify()).put("label", c.label())
                        .put("title", c.title()).put("path", String.join(" › ", c.path()))
                        .put("cite", shortTitle(s) + " " + c.label() + (c.title().isEmpty() ? "" : "（" + c.title() + "）"));
                ArrayNode rules = o.putArray("rules");
                lib.graph().neighbors("C:" + id, "规则").forEach(n -> rules.add(n.id().substring(2)));
                ArrayNode pbs = o.putArray("playbooks");
                lib.graph().neighbors("C:" + id, "预案").forEach(n -> pbs.add(n.label()));
            }
            case "规则" -> {
                KbGraph.Node n = lib.graph().get("R:" + id);
                o.put("label", id).put("title", n.label().substring(id.length()).strip()).put("cite", n.label())
                        .put("verify", "").put("path", "规则库");
            }
            default -> {
                KbGraph.Node n = lib.graph().get("P:" + id);
                o.put("label", id).put("title", n.label()).put("cite", n.label()).put("verify", "").put("path", "处置预案");
            }
        }
    }

    /** 出处的简称：书名号内的名称，或标准号。 */
    static String shortTitle(KbModel.Source s) {
        String t = s.title();
        int a = t.indexOf('《');
        int b = t.indexOf('》');
        if (s.id().equals("AQ6201P")) {
            return "AQ 6201 报批稿";
        }
        if (s.id().equals("AQ1029")) {
            return "AQ 1029-2019";
        }
        if (a >= 0 && b > a) {
            String name = t.substring(a, b + 1);
            return s.id().equals("GZ2025") ? name + "(2025)" : s.id().startsWith("N") ? "矿山安监局" + s.date() + "通知" : name;
        }
        return t;
    }

    private static String abbreviate(String s, int n) {
        String one = s.replace('\n', ' ');
        return one.length() <= n ? one : one.substring(0, n) + "…";
    }
}
