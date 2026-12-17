package cn.iocoder.yudao.module.mes.service.ops.report;

import cn.iocoder.yudao.framework.security.core.service.SecurityFrameworkService;
import cn.iocoder.yudao.module.infra.service.ops.OpsMonitor;
import cn.iocoder.yudao.module.infra.service.ops.alert.OpsAlerts;
import cn.iocoder.yudao.module.infra.service.ops.log.OpsLogSearch;
import cn.iocoder.yudao.module.infra.service.ops.performance.OpsPerformance;
import cn.iocoder.yudao.module.mes.service.ops.OpsAssistant;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Statement;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.*;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.mes.service.ops.report.OpsReport.*;

@Service
@ConditionalOnProperty(name = "fazemes.ops.enabled", havingValue = "true")
public class OpsReports {
    private final JdbcTemplate jdbc;
    private final OpsMonitor monitor;
    private final OpsPerformance performance;
    private final OpsAssistant assistant;
    private final OpsAlerts alerts;
    private final OpsLogSearch logs;
    private final SecurityFrameworkService security;
    private final String instance;
    private final long tenant;
    private final List<Comparison> benchmark;

    public OpsReports(JdbcTemplate jdbc, OpsMonitor monitor, OpsPerformance performance, OpsAssistant assistant,
                      OpsAlerts alerts, OpsLogSearch logs, SecurityFrameworkService security,
                      @Value("${fazemes.ops.instance-id}") String instance,
                      @Value("${fazemes.ops.tenant-id:1}") long tenant) throws IOException {
        this.jdbc = jdbc;
        this.monitor = monitor;
        this.performance = performance;
        this.assistant = assistant;
        this.alerts = alerts;
        this.logs = logs;
        this.security = security;
        this.instance = instance;
        this.tenant = tenant;
        try (var stream = new ClassPathResource("ops/dashboard-benchmark.json").getInputStream()) {
            benchmark = List.of(new ObjectMapper().readValue(stream, Comparison[].class));
        }
    }

    public record Create(String type, String range, Long diagnosisId) {}
    public record Detail(long id, Document document) {}
    public record Entry(long id, long at, String sha256, String range, Long alertId, Long diagnosisId) {}
    public record Page(long total, List<Entry> items) {}
    public record Source(long id, long alertId, long at, String status, String title) {}

    // Native MySQL JSON numbers can lose the last digit of a double. Keep canonical JSON text intact.
    // Only the fields used for filtering/paging are also stored as individually queryable values.
    private record Archive(String instance, long generatedAt, String range, Long alertId,
                           Long diagnosisId, String payload) {}

    static String archive(OpsReport report) {
        var performance = report.performance();
        var diagnosis = report.diagnosis();
        var stored = new Archive(report.instance(), report.generatedAt(),
                performance == null ? null : performance.range(), diagnosis == null ? null : diagnosis.alert().id(),
                diagnosis == null ? null : diagnosis.diagnosisId(),
                new String(OpsReportCodec.bytes(report), StandardCharsets.UTF_8));
        return new String(OpsReportCodec.bytes(stored), StandardCharsets.UTF_8);
    }

    private Kind allowed(String name) {
        if (name == null) throw exception(BAD_REQUEST);
        Kind type;
        try {
            type = Kind.valueOf(name);
        } catch (IllegalArgumentException e) {
            throw exception(BAD_REQUEST);
        }
        if (type != Kind.MONITOR && !security.hasPermission("infra:ops:performance")
                || type == Kind.DIAGNOSIS && (!security.hasPermission("infra:ops:agent")
                || !security.hasPermission("infra:ops:alert") || !security.hasPermission("infra:ops:log")))
            throw exception(FORBIDDEN);
        return type;
    }

    private static final String SCOPE = """
            FROM infra_ops_report WHERE tenant_id=? AND creator=? AND content->>'$.instance'=?
            """;
    private static final String SOURCE = """
            FROM infra_ops_diagnosis WHERE tenant_id=? AND creator=? AND evidence->>'$.instance'=?
            AND alert_id IS NOT NULL AND evidence->>'$.plan.intent' IN ('INCIDENT','RECOVERY')
            """;

    public List<Source> sources(long user) {
        allowed("DIAGNOSIS");
        return jdbc.query("SELECT id,alert_id,create_time,status,evidence->>'$.title' " + SOURCE
                        + " ORDER BY id DESC LIMIT 50", (rs, i) -> new Source(rs.getLong(1), rs.getLong(2),
                        rs.getTimestamp(3).getTime(), rs.getString(4), rs.getString(5)), tenant, Long.toString(user), instance);
    }

    public Page page(String type, int page, long user) {
        allowed(type);
        if (page < 1 || page > 100000) throw exception(BAD_REQUEST);
        String filter = SCOPE + " AND report_type=?";
        String creator = Long.toString(user);
        long total = jdbc.queryForObject("SELECT COUNT(*) " + filter, Long.class, tenant, creator, instance, type);
        var items = jdbc.query("""
                SELECT id,content->>'$.generatedAt',sha256,
                       COALESCE(content->>'$.range',content->>'$.performance.range'),
                       COALESCE(content->>'$.alertId',content->>'$.diagnosis.alert.id'),
                       COALESCE(content->>'$.diagnosisId',content->>'$.diagnosis.diagnosisId')
                """ + filter + " ORDER BY id DESC LIMIT 10 OFFSET ?", (rs, i) -> new Entry(rs.getLong(1),
                rs.getLong(2), rs.getString(3), rs.getString(4), rs.getObject(5, Long.class), rs.getObject(6, Long.class)),
                tenant, creator, instance, type, (page-1)*10);
        return new Page(total, items);
    }

    public Detail detail(long id, long user) {
        if (id <= 0) throw exception(BAD_REQUEST);
        var rows = jdbc.query("""
                SELECT report_type,schema_version,COALESCE(content->>'$.payload',CAST(content AS CHAR)),sha256
                """ + SCOPE + " AND id=?", (rs, i) -> {
            var kind = allowed(rs.getString(1));
            var doc = OpsReportCodec.restore(rs.getString(3), rs.getString(4));
            if (doc.report().type() != kind || rs.getInt(2) != VERSION || !instance.equals(doc.report().instance()))
                throw exception(BAD_REQUEST);
            return new Detail(id, doc);
        }, tenant, Long.toString(user), instance, id);
        if (rows.isEmpty()) throw exception(BAD_REQUEST);
        return rows.get(0);
    }

    public byte[] download(long id, long user) {
        return OpsReportCodec.bytes(detail(id, user).document());
    }

    // No table writes or model calls. Never follow references supplied by the file.
    public OpsReportCodec.Inspection inspect(byte[] input) {
        var inspected = OpsReportCodec.inspect(input);
        if (inspected.valid()) allowed(inspected.document().report().type().name());
        return inspected;
    }

    @Transactional(rollbackFor = Exception.class)
    public Detail create(Create input, long user) {
        if (input == null) throw exception(BAD_REQUEST);
        Kind kind = allowed(input.type());
        if ((kind == Kind.PERFORMANCE) != (input.range() != null)
                || (kind == Kind.DIAGNOSIS) != (input.diagnosisId() != null)) throw exception(BAD_REQUEST);
        Monitor host = kind == Kind.MONITOR ? snapshot() : null;
        Performance traffic = kind == Kind.PERFORMANCE ? traffic(input.range()) : null;
        Diagnosis incident = kind == Kind.DIAGNOSIS ? incident(input.diagnosisId(), user) : null;
        var report = new OpsReport(VERSION, kind, instance, System.currentTimeMillis(), kind.label, host, traffic, incident);
        var document = OpsReportCodec.seal(report);
        var key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var ps = connection.prepareStatement("""
                    INSERT INTO infra_ops_report (tenant_id,report_type,schema_version,title,content,sha256,creator)
                    VALUES (?,?,?,?,?,?,?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, tenant);
            ps.setString(2, kind.name());
            ps.setInt(3, VERSION);
            ps.setString(4, report.title());
            ps.setString(5, archive(report));
            ps.setString(6, document.sha256());
            ps.setString(7, Long.toString(user));
            return ps;
        }, key);
        // Fail the transaction if MySQL JSON normalization changed any value.
        var stored = detail(Objects.requireNonNull(key.getKey()).longValue(), user);
        if (!document.equals(stored.document())) throw new IllegalStateException("Report round trip failed");
        return stored;
    }

    private Monitor snapshot() {
        var overview = monitor.overview();
        var sample = overview.sample();
        if (sample == null || overview.now() - sample.sampledAt() > 15000) throw exception(BAD_REQUEST);
        var server = sample.server();
        var metrics = new TreeMap<String, Double>();
        sample.metrics().forEach((k, v) -> metrics.put(k, v.doubleValue()));
        var disks = server.disks().stream().map(d -> new Disk(d.root().matches("[a-zA-Z]:.*")
                ? d.root().substring(0, 2) : "/", d.total(), d.usable())).toList();
        var pools = sample.pools().stream().map(p -> new Pool(Objects.toString(p.type(), "Druid"), p.enabled(),
                p.values().get("active").longValue(), p.values().get("idle").longValue(),
                p.values().get("maxActive").longValue(), p.values().get("waiting").longValue(),
                p.values().get("errors").longValue())).toList();
        var services = overview.services().stream().map(s -> {
            var point = s.checks().isEmpty() ? null : s.checks().get(0);
            return new ServiceState(s.key(), s.name(), s.status(), point == null ? null : point.checkedAt(),
                    point == null ? null : point.latencyMs(), point == null ? null : point.reason());
        }).toList();
        return new Monitor(sample.sampledAt(), sample.diskAt(), sample.databaseAt(), server.osName(),
                server.processors(), server.javaVersion(), server.uptimeMillis(), server.heapMax(),
                server.gcCount(), server.gcMillis(), metrics, sample.unavailable(), disks, pools, services);
    }

    private Performance traffic(String range) {
        if (!OpsReportCodec.RANGES.containsKey(range)) throw exception(BAD_REQUEST);
        var view = performance.view(range, null, null);
        var ranking = view.ranking().stream().limit(20).map(e -> new Route(e.method(), e.route(), e.stats())).toList();
        var minutes = view.trend().stream().filter(p -> p.stats() != null).map(p -> {
            var s = p.stats();
            return new Minute(p.at(), s.requests(), s.slowRequests(), s.systemErrors()+s.businessErrors()+s.denied(), s.p95());
        }).toList();
        return new Performance(range, view.from(), view.to(), view.slowMs(), view.delayed(), view.dropped(),
                view.legacyDashboard(), view.summary(), ranking, minutes, view.resources(), benchmark);
    }

    private Diagnosis incident(long id, long user) {
        if (id <= 0) throw exception(BAD_REQUEST);
        var ids = jdbc.query("SELECT alert_id " + SOURCE + " AND id=?", (rs, i) -> rs.getLong(1),
                tenant, Long.toString(user), instance, id);
        if (ids.isEmpty()) throw exception(BAD_REQUEST);
        var answer = assistant.detail(id, user);
        var then = answer.evidence();
        var event = alerts.detail(ids.get(0)).event();
        var ev = event.evidence();
        var alert = new Alert(event.id(), ev.name(), ev.metric(), ev.subject(), event.severity(), event.state(),
                event.startedAt(), event.lastSeenAt(), event.occurrences(), event.recoveredAt(), ev.healthy(),
                ev.policy().recoveries(), ev.traceId(), ev.steps());
        var page = logs.search(new OpsLogSearch.Query("alert", null, instance, null, null,
                ev.traceId(), "all", null, null, null, 1, 50), false);
        var entries = page.rows().stream().map(hit -> new Log(hit.entry().time(), hit.entry().level(),
                hit.entry().message())).toList();
        return new Diagnosis(id, then.at(), then.summary(), then.verification(), then.facts(), answer.result(),
                alert, entries, page.partial() || page.skipped() > 0 || page.total() > entries.size());
    }
}
