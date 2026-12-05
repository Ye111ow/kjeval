package cn.edu.cumt.kjeval.kj.center;

import cn.edu.cumt.kjeval.common.AccessPolicy;
import cn.edu.cumt.kjeval.common.Args;
import cn.edu.cumt.kjeval.common.Json;
import cn.edu.cumt.kjeval.common.Log;
import cn.edu.cumt.kjeval.common.Net;
import cn.edu.cumt.kjeval.common.Packet;
import cn.edu.cumt.kjeval.datasource.hw.HwConfig;
import cn.edu.cumt.kjeval.kj.kb.KbEngine;
import cn.edu.cumt.kjeval.kj.kb.KbLibrary;
import cn.edu.cumt.kjeval.kj.kb.KnowledgeBase;
import cn.edu.cumt.kjeval.kj.model.MineConfig;
import cn.edu.cumt.kjeval.kj.model.RegionConfig;
import cn.edu.cumt.kjeval.kj.model.Topology;
import cn.edu.cumt.kjeval.kj.protocol.Sample;
import cn.edu.cumt.kjeval.kj.station.DefectArgs;
import cn.edu.cumt.kjeval.kj.upload.UploadRetention;
import cn.edu.cumt.kjeval.kj.upload.UploadWriter;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * 地面中心站（仿真），以主机 A / 主机 B 双机热备方式运行。本类只负责把各部分组装起来：
 * <ul>
 *   <li>{@link HaController}：主备判定、心跳、备用期间复制对端状态、接管；</li>
 *   <li>{@link StationLink}：每个分站一条主从轮询链路（对时、轮询、续传、控制命令）；</li>
 *   <li>{@link ControlEngine}：报警台账更新、异地断电规则；</li>
 *   <li>{@link UploadScheduler}：按 138 号文生成联网上传文件；</li>
 *   <li>{@link ApiServer} 与 {@link CenterQueries}：供界面和测评平台使用的查询接口。</li>
 * </ul>
 */
public final class CenterStation implements AutoCloseable {
    private final MineConfig mine;
    private final char role;
    /** 串行总线轮询方式（模拟 RS485 主从总线：同一时刻只与一个分站通信）；false 为以太网各分站并行轮询。 */
    private final boolean serialBus;
    private final Semaphore bus = new Semaphore(1, true);
    private final Topology topo;
    private final RealtimeStore store;
    private final AlarmBook alarms;
    private final Events events = new Events();
    private final Map<Integer, StationLink> links = new ConcurrentHashMap<>();
    private final HaController ha;
    private final ControlEngine control;
    private final ApiServer api;
    /** 知识库规则引擎：对实时数据做多级、多条件分析（AQ 1029-2019 第4.9条：伪数据标注、异常数据分析、预测预警）。 */
    private final KbEngine kb;
    private DeviceLedger ledger;
    private Historian hist;
    private HistSync histSync;
    private UserStore users;
    private Path backupDir = Path.of("runtime/backup");
    /** 是否开放测试钩子（CRASH 模拟主机故障）。测评台架开启，现场部署应关闭。 */
    private volatile boolean testHooks;
    private UploadWriter upload;
    /** 上传根目录下保留的运行目录个数。 */
    static final int UPLOAD_KEEP = 10;

    /** 历史库（须在 start 之前调用）。 */
    public CenterStation historian(Historian h, Path backupDir) {
        this.hist = h.origin(role);
        this.backupDir = backupDir;
        this.histSync = new HistSync(h, req -> ha.callPeer(req, 10_000), events);
        ha.history(histSync);
        return this;
    }

    /** 用户与操作权限（须在 start 之前调用）。 */
    public CenterStation users(UserStore u) {
        this.users = u;
        return this;
    }

    /** 设备台账（来自硬件配置），维护记录写入 logFile。须在 start 之前调用。 */
    public CenterStation ledger(HwConfig hw, Path logFile) throws IOException {
        this.ledger = new DeviceLedger(hw, logFile);
        return this;
    }

    public CenterStation(MineConfig mine, char role) {
        this(mine, role, false);
    }

    public CenterStation(MineConfig mine, char role, boolean serialBus) {
        this.mine = mine;
        this.role = role;
        this.serialBus = serialBus;
        this.topo = mine.topology();
        this.store = new RealtimeStore(mine);
        this.alarms = new AlarmBook(mine);
        this.ha = new HaController(mine, role, events, this::takeover);
        this.control = new ControlEngine(mine, alarms, events, this::sendCommand);
        this.kb = new KbEngine(KnowledgeBase.load(), mine);
        this.kb.addListener(t -> {
            if (!t.to().equals(KbEngine.NORMAL) || !t.from().equals(KbEngine.ANNOTATED)) {
                events.add("知识库", t.region(), t.ruleName() + "：" + t.from() + "→" + t.to()
                        + (t.evidence().isEmpty() ? "" : "（" + t.evidence() + "）"));
            }
        });
        this.api = new ApiServer(AccessPolicy.forMode(topo.lab()), events);
    }

    public CenterStation testHooks(boolean on) {
        this.testHooks = on;
        return this;
    }

    public RealtimeStore store() {
        return store;
    }

    public AlarmBook alarms() {
        return alarms;
    }

    public Events events() {
        return events;
    }

    public boolean active() {
        return ha.active();
    }

    long activeSince() {
        return ha.activeSince();
    }

    long replicaAt() {
        return ha.replicaAt();
    }

    char role() {
        return role;
    }

    boolean serialBus() {
        return serialBus;
    }

    Semaphore bus() {
        return bus;
    }

    public void start() throws Exception {
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        int pruned = UploadRetention.prune(Path.of(mine.uploadDir()), UPLOAD_KEEP);
        upload = new UploadWriter(mine.withUploadDir(Path.of(mine.uploadDir(), stamp + "-host" + role).toString()));
        if (pruned > 0) {
            events.add("上传", 0, "保留最近 " + UPLOAD_KEEP + " 次运行的上传目录，清理较早的 " + pruned + " 个");
        }
        CenterQueries q = new CenterQueries(this, mine, store, alarms, upload, kb);
        KbQueries kq = new KbQueries(KbLibrary.shared(), mine);
        api.route("STATUS", q::status)
                .route("SNAPSHOT", q::snapshot)
                .route("HISTORY_SEQ", q::historySeq)
                .route("SERIES", q::series)
                .route("ALARMS", q::alarmList)
                .route("EVENTS", r -> Packet.ok().putObject("items", events.since(r.num("since", 0))))
                .route("UPLOAD_DIR", r -> Packet.ok().put("dir", upload.dir().toAbsolutePath().toString()))
                .route("KB_ALERTS", q::kbAlerts)
                .route("KB_BINDINGS", r -> Packet.ok().putObject("bindings", kb.bindingsByRule()))
                .route("KB_SEARCH", kq::search)
                .route("KB_CLAUSE", kq::clause)
                .route("KB_PLAYBOOK", kq::playbook)
                .route("DEVICES", r -> ledger == null ? Packet.ok().putObject("items", List.of()).putObject("spares", List.of())
                        : Packet.ok().putObject("items", ledger.views(System.currentTimeMillis()))
                        .putObject("spares", ledger.spares(System.currentTimeMillis())))
                .route("DEVICE_LOG", r -> ledger == null ? Packet.ok().putObject("items", List.of())
                        : Packet.ok().putObject("items", ledger.entries(r.str("device", null))))
                .writeRoute("DEVICE_RECORD", this::deviceRecord)
                .writeRoute("REMOTE_CONTROL", this::remoteControl)
                .writeRoute("BACKUP", this::backup)
                .route("HIST_INFO", r -> hist == null ? Packet.error("未启用历史库") : wrap(() -> Packet.ok().putObject("counts", hist.counts())
                        .put("dir", hist.dir().toAbsolutePath().toString()).putObject("sync", histSync.status())))
                // 历史库主备同步：增量拉取、时间段摘要、取一段原始值（见 HistSync）
                .route("HIST_PULL", r -> hist == null ? Packet.error("未启用历史库") : wrap(() -> HistSync.servePull(hist, r)))
                .route("HIST_DIGEST", r -> hist == null ? Packet.error("未启用历史库") : wrap(() -> HistSync.serveDigest(hist, r)))
                .route("HIST_ROWS", r -> hist == null ? Packet.error("未启用历史库") : wrap(() -> HistSync.serveRows(hist, r)))
                .writeRoute("HIST_VERIFY", this::histVerify)
                .route("SEAL_STATUS", r -> hist == null ? Packet.error("未启用历史库") : wrap(() -> Packet.ok().putObject("seal", hist.sealStatus())))
                .route("HIST_SERIES", r -> hist == null ? Packet.error("未启用历史库") : wrap(() -> Packet.ok().putObject("points",
                        hist.series((int) r.num("region", 0), r.str("point", ""), r.num("from", 0), r.num("to", System.currentTimeMillis()),
                                (int) r.num("points", 300)))))
                .route("HIST_STATS", r -> hist == null ? Packet.error("未启用历史库") : wrap(() -> Packet.ok().putObject("items",
                        hist.stats((int) r.num("region", 0), r.str("point", ""), r.num("from", 0), r.num("to", System.currentTimeMillis())))))
                .route("HIST_RECORDS", r -> hist == null ? Packet.error("未启用历史库") : wrap(() -> Packet.ok().putObject("items",
                        hist.records(r.str("codes", "").isBlank() ? List.of() : List.of(r.str("codes", "").split(",")),
                                r.num("from", 0), r.num("to", System.currentTimeMillis())))))
                .route("REPORT", this::report)
                .route("OPLOG", r -> hist == null ? Packet.error("未启用历史库") : wrap(() -> Packet.ok().putObject("items",
                        hist.ops(r.num("from", 0), r.num("to", Long.MAX_VALUE)))))
                .writeRoute("HANDLE", this::handle)
                .writeRoute("CRASH", this::crash);
        api.start(topo.centerHost(role), topo.centerApiPort(role));
        events.add("系统", 0, "中心站主机" + role + "启动，查询接口 " + topo.centerHost(role) + ":" + topo.centerApiPort(role)
                + (mine.defects().any() ? "，缺陷配置 " + mine.defects() : "，合规配置")
                + (serialBus ? "，串行总线轮询" : "") + (testHooks ? "，测试钩子已开启" : ""));
        if (users != null) {
            api.users(users, hist);
        }
        if (hist != null) {
            hist.start();
            Thread.ofPlatform().daemon().name("hist-records").start(() -> {
                while (true) {
                    Pause.sleep(5000);
                    try {
                        hist.syncRecords(alarms.all());
                    } catch (RuntimeException e) {
                        Log.warn("记录同步失败：" + e);
                    }
                }
            });
        }
        ha.start();
    }

    /** 成为工作主机：导入备用期间复制的对端状态，建立各分站链路，启动联网上传。 */
    private void takeover(String why, HaController.Replica replica) {
        if (hist != null) {
            try {
                long maxId = hist.maxRecordId();
                long replicaMax = 0;
                if (replica != null) {
                    for (JsonNode x : replica.alarms()) {
                        replicaMax = Math.max(replicaMax, x.path("id").asLong());
                    }
                }
                alarms.seedIds(Math.max(maxId, replicaMax));
            } catch (SQLException e) {
                Log.warn("读取历史库最大记录编号失败：" + e.getMessage());
            }
        }
        if (replica != null) {
            int n = alarms.importRecords(replica.alarms());
            long handled = alarms.all().stream().filter(AlarmBook.Record::handled).count();
            StringBuilder seqs = new StringBuilder();
            for (RegionConfig r : mine.regions()) {
                long last = replica.lastSeq().getOrDefault(r.id(), 0L);
                store.state(r.id()).lastSeq = last;
                seqs.append(" 区域").append(r.id()).append(":").append(last);
            }
            events.add("热备", 0, "导入对端报警台账 " + n + " 条（已处置 " + handled + " 条），复制时刻距今 "
                    + (System.currentTimeMillis() - replica.at()) + "ms；各分站从已收序号之后续传：" + seqs);
        }
        if (hist != null) {
            try {
                Set<Long> open = new HashSet<>();
                for (AlarmBook.Record r : alarms.all()) {
                    if (r.open()) {
                        open.add(r.id);
                    }
                }
                int closed = hist.closeOrphans(open, System.currentTimeMillis());
                if (closed > 0) {
                    events.add("历史库", 0, "上次运行停止时有 " + closed + " 条记录未结束，结束时刻按停止前最后一条采样的时刻记");
                }
            } catch (SQLException e) {
                Log.warn("结束遗留记录失败：" + e.getMessage());
            }
        }
        for (RegionConfig r : mine.regions()) {
            StationLink l = new StationLink(this, mine, r);
            links.put(r.id(), l);
            l.start();
        }
        new UploadScheduler(upload, store, alarms, events, ha::active).start();
    }

    /** 每收到一次实时采样后由链路调用。 */
    /** 归档一条收到的采样（每条都归档，含断线续传补来的历史采样）。 */
    void archive(RegionConfig region, Sample s) {
        if (hist != null) {
            hist.sample(region, s);
        }
    }

    void onSample(RegionConfig region, Sample s, long now) {
        control.onSample(region, s, now);
        kb.onSample(region.id(), s.time(), s.values(), s.status());
    }

    private boolean sendCommand(int region, int relayIndex, boolean cut) {
        StationLink l = links.get(region);
        if (l == null) {
            return false;
        }
        l.command(relayIndex, cut);
        return true;
    }

    /** 查询类接口的统一异常处理（数据库错误转为错误应答）。 */
    private interface Query {
        Packet run() throws Exception;
    }

    private static Packet wrap(Query q) {
        try {
            return q.run();
        } catch (IllegalArgumentException e) {
            return Packet.error(e.getMessage());
        } catch (Exception e) {
            return Packet.error("查询失败：" + e.getMessage());
        }
    }

    /** 日（班）报表（AQ 6201—2019 第5.6.14条）。format=json（默认）、csv、html。 */
    private Packet report(Packet r) {
        if (hist == null) {
            return Packet.error("未启用历史库");
        }
        return wrap(() -> {
            long to = r.num("to", System.currentTimeMillis());
            long from = r.num("from", to - 86_400_000L);
            Reports.Report rep = Reports.build(r.str("kind", "analog"), hist, mine, from, to, r.str("point", null));
            String fmt = r.str("format", "json");
            Packet p = Packet.ok().putObject("report", rep);
            if (fmt.equals("csv")) {
                p.put("content", Reports.csv(rep));
            } else if (fmt.equals("html")) {
                p.put("content", Reports.html(rep, mine.mineName()));
            }
            return p;
        });
    }

    /**
     * 地面中心站手动遥控断电/复电（AQ 6201—2019 第5.5.2.5条；须登录、有权并再次输入口令，由接口层校验并写操作记录）。
     * 请求：region、relay（断电器编号）、cut（true 断电 / false 复电）、reason（原因）。
     */
    private Packet remoteControl(Packet req) {
        int region = (int) req.num("region", 0);
        String relay = req.str("relay", "");
        String reason = req.str("reason", "").strip();
        if (reason.isEmpty()) {
            return Packet.error("遥控操作须填写原因");
        }
        RegionConfig rc = mine.regions().stream().filter(x -> x.id() == region).findFirst().orElse(null);
        if (rc == null || rc.relays().stream().noneMatch(k -> k.id().equals(relay))) {
            return Packet.error("没有断电器 " + region + "/" + relay);
        }
        boolean cut = req.flag("cut");
        if (!sendCommand(region, rc.relayIndex(relay), cut)) {
            return Packet.error("区域 " + region + " 链路不可用");
        }
        events.add("控制", region, req.str("_name", "未登录") + "遥控" + (cut ? "断电" : "复电") + " " + relay + "，原因：" + reason);
        return Packet.ok().put("t", System.currentTimeMillis());
    }

    /**
     * 历史库主备一致性校验（第5.6.6条）：与对端比对 hours 小时内各时间段的摘要。备用主机按工作主机补齐与恢复，工作主机只比对。
     */
    private Packet histVerify(Packet req) {
        if (hist == null) {
            return Packet.error("未启用历史库");
        }
        int hours = (int) Math.max(1, Math.min(req.num("hours", 2), 168));
        HistSync.Verify v = histSync.verifyRecent(hours, !ha.active());
        if (v.error() != null) {
            return Packet.error(v.summary());
        }
        return Packet.ok().putObject("verify", v).put("summary", v.summary());
    }

    /** 数据备份（第5.5.11条）：历史库在线备份为 zip。 */
    private Packet backup(Packet req) {
        if (hist == null) {
            return Packet.error("未启用历史库");
        }
        return wrap(() -> {
            String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
            Path f = hist.backup(backupDir.resolve("history-" + role + "-" + stamp + ".zip"));
            events.add("备份", 0, "历史库已备份：" + f.getFileName() + "（" + Files.size(f) / 1024 + " KB）");
            return Packet.ok().put("file", f.toAbsolutePath().toString()).put("bytes", Files.size(f));
        });
    }

    private Packet handle(Packet req) {
        AlarmBook.Record r = alarms.handle(req.num("id", 0), req.str("cause", ""), req.str("measure", ""),
                req.str("_name", req.str("handler", "")), System.currentTimeMillis(), events);
        return Packet.ok().put("id", r.id).put("handledAt", r.handledAt);
    }

    /** 录入一条设备维护记录（调校、对照检查、巡检、故障登记、检修、状态变更）。 */
    private Packet deviceRecord(Packet req) {
        if (ledger == null) {
            return Packet.error("中心站未加载设备台账（--hardware）");
        }
        Map<String, Double> v = new LinkedHashMap<>();
        JsonNode n = req.node("values");
        if (n != null) {
            n.fields().forEachRemaining(e -> v.put(e.getKey(), e.getValue().asDouble()));
        }
        JsonNode pass = req.node("pass");
        try {
            DeviceLedger.Entry e = ledger.add(req.str("device", ""), DeviceLedger.Kind.valueOf(req.str("kind", "INSPECTION")),
                    System.currentTimeMillis(), req.str("_name", req.str("person", "")), req.str("content", ""),
                    pass == null || pass.isNull() ? null : pass.asBoolean(), v, req.str("state", null));
            events.add("台账", 0, e.device() + " " + e.kind().label() + "：" + e.content()
                    + (e.pass() == null ? "" : (e.pass() ? "（合格）" : "（不合格）")) + "，记录人 " + e.person());
            return Packet.ok().put("id", e.id());
        } catch (IllegalArgumentException | IOException ex) {
            return Packet.error(ex.getMessage());
        }
    }

    /** 测试钩子：模拟主机故障（相当于主机掉电），进程立即终止，不做任何清理。 */
    private Packet crash(Packet req) {
        if (!testHooks) {
            return Packet.error("测试钩子未开启（--test-hooks false），不支持 CRASH");
        }
        events.add("热备", 0, "收到测试命令：模拟主机" + role + "故障");
        Thread.ofPlatform().name("crash-hook").start(() -> {
            Pause.sleep(100);
            Runtime.getRuntime().halt(137);          // 137 = 128 + SIGKILL(9)：模拟进程被强制终止，不执行关闭钩子
        });
        return Packet.ok().put("t", System.currentTimeMillis());
    }

    @Override
    public void close() {
        links.values().forEach(StationLink::stop);
        ha.close();
        try {
            api.close();
        } catch (IOException ignored) {
            // 关闭阶段
        }
    }

    /**
     * 用法：CenterStation --config config/mine-dev.json --role A|B [--defects ...] [--bus parallel|serial]
     * [--hardware config/hw-dev.json] [--ledger-log runtime/hw/maintenance-A.jsonl]
     * [--users runtime/demo-users.json] [--history on|off] [--hist-dir runtime/hist/center-A] [--raw-days 92] [--record-days 730]
     * [--test-hooks true|false]（默认 false；测评台架启动脚本传 true）
     * [--seal-pub runtime/keys/seal-pub.pem] [--seal-keygen true|false]（关键记录加密存档的公钥；keygen 为 true 且文件不存在时生成演示密钥对）
     */
    public static void main(String[] args) throws Exception {
        Args a = Args.parse(args);
        MineConfig mine = Json.read(Path.of(a.get("config", "config/mine-dev.json")), MineConfig.class);
        mine = mine.withDefects(DefectArgs.parse(a.get("defects", "none")));
        char role = a.get("role", "A").charAt(0);
        Log.init("center-" + role);
        Net.setLocalNode(mine.topology().centerHost(role));
        CenterStation c = new CenterStation(mine, role, "serial".equalsIgnoreCase(a.get("bus", "parallel")))
                .testHooks(a.flag("test-hooks", false));
        if (!a.get("history", "on").equals("off")) {
            Historian h = new Historian(mine, Path.of(a.get("hist-dir", "runtime/hist/center-" + role)),
                    Integer.parseInt(a.get("raw-days", "92")), Integer.parseInt(a.get("record-days", "730")));
            if (a.has("seal-pub")) {
                Path pub = Path.of(a.get("seal-pub"));
                if (!Files.exists(pub) && a.flag("seal-keygen", false)) {
                    Path priv = pub.resolveSibling("seal-priv.pem");
                    SealedArchive.save(SealedArchive.generate(), pub, priv);
                    Log.warn("已生成演示用存档密钥对：" + pub + "、" + priv + "（现场应由安全监控管理部门生成并离线保管私钥）");
                }
                h.seal(SealedArchive.loadPublic(pub));
            }
            c.historian(h, Path.of(a.get("backup-dir", "runtime/backup")));
        }
        if (a.has("users")) {
            c.users(UserStore.load(Path.of(a.get("users"))));
        }
        if (a.has("hardware")) {
            c.ledger(HwConfig.load(Path.of(a.get("hardware"))),
                    Path.of(a.get("ledger-log", "runtime/hw/maintenance-" + role + ".jsonl")));
        }
        c.start();
        Thread.currentThread().join();
    }
}
