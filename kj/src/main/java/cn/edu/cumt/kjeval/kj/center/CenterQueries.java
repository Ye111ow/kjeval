package cn.edu.cumt.kjeval.kj.center;

import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.kj.kb.KbEngine;
import cn.edu.cumt.kjeval.kj.kb.KbLibrary;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.PointConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.RelayConfig;
import cn.edu.cumt.kjeval.kj.protocol.Sample;
import cn.edu.cumt.kjeval.kj.protocol.Status;
import cn.edu.cumt.kjeval.kj.upload.UploadWriter;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** 查询接口的只读操作：状态、实时快照、历史序号、曲线、报警台账。 */
final class CenterQueries {
    private final CenterStation center;
    private final MineConfig mine;
    private final RealtimeStore store;
    private final AlarmBook alarms;
    private final UploadWriter upload;
    private final KbEngine kb;

    CenterQueries(CenterStation center, MineConfig mine, RealtimeStore store, AlarmBook alarms, UploadWriter upload,
                  KbEngine kb) {
        this.kb = kb;
        this.center = center;
        this.mine = mine;
        this.store = store;
        this.alarms = alarms;
        this.upload = upload;
    }

    Packet status(Packet req) {
        ArrayNode st = Json.MAPPER.createArrayNode();
        for (RegionConfig r : mine.regions()) {
            RealtimeStore.StationState s = store.state(r.id());
            st.addObject().put("region", r.id()).put("name", r.name()).put("station", r.stationNo())
                    .put("online", s.online).put("since", s.since).put("lastSeq", s.lastSeq).put("polls", s.polls)
                    .put("failures", s.failures).put("resynced", s.resynced).put("badFrames", s.badFrames).put("connects", s.connects).put("lastReplyAt", s.lastReplyAt)
                    .put("clockOffsetMs", s.clockOffsetMs).put("clockResidualMs", s.clockResidualMs)
                    .put("clockRttMs", s.clockRttMs).put("clockSyncedAt", s.clockSyncedAt);
        }
        return Packet.ok().put("role", String.valueOf(center.role())).put("active", center.active())
                .put("activeSince", center.activeSince()).put("pollMs", mine.pollMs()).put("mode", mine.mode())
                .put("bus", center.serialBus() ? "serial" : "parallel").put("replicaAt", center.replicaAt())
                .put("defects", Json.write(mine.defects())).putNode("stations", st);
    }

    Packet snapshot(Packet req) {
        ArrayNode regions = Json.MAPPER.createArrayNode();
        long now = System.currentTimeMillis();
        for (RegionConfig r : mine.regions()) {
            RealtimeStore.StationState st = store.state(r.id());
            Sample s = st.latest;
            ObjectNode o = regions.addObject();
            o.put("region", r.id()).put("name", r.name()).put("station", r.stationNo()).put("online", st.online)
                    .put("receivedAt", st.latestReceivedAt).put("sampleTime", s == null ? 0 : s.time())
                    .put("age", s == null ? -1 : now - st.latestReceivedAt);
            ArrayNode pts = o.putArray("points");
            for (int i = 0; i < r.points().size(); i++) {
                PointConfig p = r.points().get(i);
                ObjectNode po = pts.addObject();
                po.put("id", p.id()).put("name", p.name()).put("kind", p.kind().label()).put("unit", p.kind().unit())
                        .put("location", p.location()).put("value", s == null ? Double.NaN : s.values()[i])
                        .put("status", s == null ? Status.STATION_FAULT : s.status()[i] & 0xFF)
                        .put("statusText", s == null ? "无数据" : Status.describe(s.status()[i] & 0xFF))
                        .put("code", upload.pointCode(r, p));
                if (p.thresholds() != null) {
                    po.put("alarm", p.thresholds().alarm());
                    if (p.thresholds().cut() != null) {
                        po.put("cut", p.thresholds().cut()).put("restore", p.thresholds().restore());
                    }
                    po.put("basis", p.thresholds().basis());
                }
            }
            ArrayNode rel = o.putArray("relays");
            for (int k = 0; k < r.relays().size(); k++) {
                RelayConfig rc = r.relays().get(k);
                int b = s == null ? 0 : s.relays()[k] & 0xFF;
                rel.addObject().put("id", rc.id()).put("name", rc.name()).put("area", rc.area())
                        .put("power", (b & Status.RELAY_POWER) != 0).put("feed", (b & Status.RELAY_FEED) != 0)
                        .put("fanLocked", (b & Status.RELAY_FAN_LOCK) != 0);
            }
        }
        return Packet.ok().put("active", center.active()).put("role", String.valueOf(center.role())).putNode("regions", regions);
    }

    Packet historySeq(Packet req) {
        int region = (int) req.num("region", 0);
        long from = req.num("from", 0);
        long to = req.num("to", Long.MAX_VALUE);
        ArrayNode a = Json.MAPPER.createArrayNode();
        store.history(region).subMap(from, true, to, true).keySet().forEach(a::add);
        return Packet.ok().putNode("seqs", a).put("duplicates", store.duplicates(region));
    }

    Packet series(Packet req) {
        int region = (int) req.num("region", 0);
        RegionConfig r = mine.region(region);
        int i = r.pointIndex(req.str("point"));
        long from = System.currentTimeMillis() - req.num("seconds", 600) * 1000;
        ArrayNode a = Json.MAPPER.createArrayNode();
        for (Sample s : store.history(region).values()) {
            if (s.time() >= from && i < s.values().length) {
                a.addObject().put("t", s.time()).put("v", s.values()[i]).put("s", s.status()[i] & 0xFF);
            }
        }
        return Packet.ok().putNode("points", a);
    }

    /** 知识库告警：since 之后开始或仍在进行的告警实例。 */
    Packet kbAlerts(Packet req) {
        long since = req.num("since", 0);
        ArrayNode a = Json.MAPPER.createArrayNode();
        for (KbEngine.Alert x : kb.alerts()) {
            if (x.start < since && !x.open() && x.end < since) {
                continue;
            }
            ObjectNode o = a.addObject().put("id", x.id).put("rule", x.ruleId).put("name", x.ruleName).put("region", x.region)
                    .put("binding", x.binding).put("start", x.start).put("end", x.end).put("level", x.level)
                    .put("maxLevel", x.maxLevel).put("evidence", x.evidence).put("action", x.action)
                    .put("references", x.references);
            ArrayNode pbs = o.putArray("playbooks");
            KbLibrary.shared().playbooksFor(null, null, x.ruleId).forEach(pb -> pbs.add(pb.id()));
        }
        return Packet.ok().putNode("items", a);
    }

    Packet alarmList(Packet req) {
        long since = req.num("since", 0);
        ArrayNode a = Json.MAPPER.createArrayNode();
        for (AlarmBook.Record r : alarms.all()) {
            if (r.start < since && !r.open() && r.end < since) {
                continue;
            }
            a.addObject().put("id", r.id).put("region", r.region).put("target", r.target).put("name", r.targetName)
                    .put("code", r.code).put("type", r.typeName).put("start", r.start).put("end", r.end)
                    .put("max", r.max == Double.NEGATIVE_INFINITY ? Double.NaN : r.max).put("current", r.current)
                    .put("alarmTh", r.alarmTh).put("releaseTh", r.releaseTh).put("cause", r.cause).put("measure", r.measure)
                    .put("handler", r.handler).put("handledAt", r.handledAt);
        }
        return Packet.ok().putNode("items", a);
    }
}
