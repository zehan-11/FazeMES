package cn.iocoder.yudao.module.infra.service.ops.alert;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.BAD_REQUEST;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.infra.service.ops.alert.AlertLifecycle.*;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@Service
@ConditionalOnProperty(name = "fazemes.ops.enabled", havingValue = "true")
public class OpsAlerts {
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher publisher;
    private final long tenant;
    private final String instance;

    public OpsAlerts(JdbcTemplate jdbc, ApplicationEventPublisher publisher,
                     @Value("${fazemes.ops.tenant-id:1}") long tenant,
                     @Value("${fazemes.ops.instance-id}") String instance) {
        this.jdbc = jdbc;
        this.publisher = publisher;
        this.tenant = tenant;
        this.instance = instance;
    }

    public record Page(String instance, long now, Long evaluatedAt, long active, long critical,
                       long recovered, List<Event> items) {}
    public record Diagnosis(long id, String status, long at) {}
    public record Detail(String instance, long now, Event event, List<Diagnosis> diagnoses) {}
    record Notice(String trace, String metric, long id, String action, long time) {}

    public List<Rule> rules(boolean lock) {
        return jdbc.query("""
                SELECT id,name,metric,severity,conditions,update_time FROM infra_ops_alert_rule
                WHERE tenant_id=? AND enabled=1 AND deleted=0 ORDER BY id
                """ + (lock ? " FOR UPDATE" : ""), (r, i) -> new Rule(r.getLong(1), r.getString(2), r.getString(3),
                        r.getString(4), JsonUtils.parseObject(r.getString(5), Policy.class), r.getTimestamp(6).getTime()), tenant);
    }

    @Transactional
    public void change(long id, Policy policy, long actor) {
        var rule = rules(true).stream().filter(r -> r.id() == id).findFirst().orElseThrow(() -> exception(BAD_REQUEST));
        if (policy == null || !policy.valid(rule.metric())) throw exception(BAD_REQUEST);
        // A tenant rule is shared by its instances. Never let editing a limit close an ongoing incident.
        if (jdbc.queryForObject("""
                SELECT COUNT(*) FROM infra_ops_alert_event WHERE tenant_id=? AND rule_id=? AND recovered_at IS NULL
                """, Long.class, tenant, id) > 0) throw exception(BAD_REQUEST);
        jdbc.update("""
                UPDATE infra_ops_alert_rule SET conditions=?,updater=?,update_time=CURRENT_TIMESTAMP
                WHERE tenant_id=? AND id=? AND deleted=0
                """, JsonUtils.toJsonString(policy), Long.toString(actor), tenant, id);
    }

    private static Long millis(Timestamp value) { return value == null ? null : value.getTime(); }
    private static final String SELECT = """
            SELECT id,rule_id,event_key,state,severity,started_at,last_seen_at,occurrences,
                   acknowledged_by,acknowledged_at,recovered_at,evidence
            FROM infra_ops_alert_event WHERE tenant_id=? AND instance_id=?
            """;
    private static Event read(ResultSet r, int i) throws SQLException {
        return new Event(r.getLong(1), r.getLong(2), r.getString(3), State.valueOf(r.getString(4)), r.getString(5),
                r.getTimestamp(6).getTime(), r.getTimestamp(7).getTime(), r.getInt(8), r.getObject(9, Long.class),
                millis(r.getTimestamp(10)), millis(r.getTimestamp(11)), JsonUtils.parseObject(r.getString(12), Evidence.class));
    }

    public Page page(boolean history, int page) {
        if (page < 1 || page > 100000) throw exception(BAD_REQUEST);
        var counts = jdbc.queryForObject("""
                SELECT COUNT(*),COUNT(recovered_at),COUNT(CASE WHEN recovered_at IS NULL AND severity='CRITICAL' THEN 1 END)
                FROM infra_ops_alert_event WHERE tenant_id=? AND instance_id=?
                """, (r, i) -> new long[]{r.getLong(1), r.getLong(2), r.getLong(3)}, tenant, instance);
        var evaluated = jdbc.queryForObject("""
                SELECT MAX(evaluated_at) FROM infra_ops_alert_checkpoint WHERE tenant_id=? AND instance_id=?
                """, Timestamp.class, tenant, instance);
        String order = history ? " AND recovered_at IS NOT NULL ORDER BY recovered_at DESC,id DESC"
                : " AND recovered_at IS NULL ORDER BY id DESC";
        var items = jdbc.query(SELECT + order + " LIMIT 20 OFFSET ?", OpsAlerts::read, tenant, instance, (page - 1) * 20);
        return new Page(instance, System.currentTimeMillis(), millis(evaluated), counts[0] - counts[1],
                counts[2], counts[1], items);
    }

    private Event find(long id, boolean lock) {
        var rows = jdbc.query(SELECT + " AND id=?" + (lock ? " FOR UPDATE" : ""), OpsAlerts::read, tenant, instance, id);
        if (rows.isEmpty()) throw exception(BAD_REQUEST);
        return rows.get(0);
    }

    /** Scope and match by the recorded target, including incidents beyond the first page. */
    public Optional<Event> latest(String metric, String subject, long since) {
        String filter = " AND last_seen_at>=?";
        List<Object> args = new ArrayList<>(List.of(tenant, instance, new Timestamp(since)));
        if (metric != null) {
            filter += " AND evidence->>'$.metric'=?";
            args.add(metric);
        }
        if ("redisAny".equals(subject)) {
            filter += " AND evidence->>'$.subject' IN ('redis','demoRedis')";
        } else if (subject != null) {
            filter += " AND evidence->>'$.subject'=?";
            args.add(subject);
        }
        return jdbc.query(SELECT + filter + " ORDER BY started_at DESC,id DESC LIMIT 1", OpsAlerts::read,
                args.toArray()).stream().findFirst();
    }

    public Detail detail(long id) {
        var event = find(id, false);
        var diagnoses = jdbc.query("""
                SELECT id,status,create_time FROM infra_ops_diagnosis WHERE tenant_id=? AND alert_id=? AND creator=?
                AND evidence->>'$.instance'=?
                ORDER BY create_time DESC LIMIT 20
                """, (r, i) -> new Diagnosis(r.getLong(1), r.getString(2), r.getTimestamp(3).getTime()),
                tenant, id, String.valueOf(getLoginUserId()), instance);
        return new Detail(instance, System.currentTimeMillis(), event, diagnoses);
    }

    @Transactional
    public Event acknowledge(long id, long actor) {
        var current = find(id, true);
        if (current.recoveredAt() != null) throw exception(BAD_REQUEST);
        if (current.acknowledgedAt() != null) return current;
        var next = current.acknowledge(actor, System.currentTimeMillis());
        jdbc.update("""
                UPDATE infra_ops_alert_event SET state=?,acknowledged_by=?,acknowledged_at=?,evidence=?
                WHERE tenant_id=? AND instance_id=? AND id=? AND recovered_at IS NULL
                """, next.state().name(), actor, new Timestamp(next.acknowledgedAt()), JsonUtils.toJsonString(next.evidence()),
                tenant, instance, id);
        publish(next.evidence().traceId(), next.evidence().metric(), id, "告警确认", next.acknowledgedAt());
        return next;
    }

    void publish(String trace, String metric, long id, String action, long time) {
        publisher.publishEvent(new Notice(trace, metric, id, action, time));
    }

    List<Event> openForUpdate() {
        return jdbc.query(SELECT + " AND recovered_at IS NULL FOR UPDATE", OpsAlerts::read, tenant, instance);
    }

    Event save(Event event) {
        var json = JsonUtils.toJsonString(event.evidence());
        if (event.id() == 0) {
            jdbc.update("""
                    INSERT INTO infra_ops_alert_event
                    (tenant_id,rule_id,instance_id,event_key,state,severity,started_at,last_seen_at,occurrences,evidence)
                    VALUES (?,?,?,?,?,?,?,?,?,?)
                    """, tenant, event.ruleId(), instance, event.key(), event.state().name(), event.severity(),
                    new Timestamp(event.startedAt()), new Timestamp(event.lastSeenAt()), event.occurrences(), json);
            // Same transactional connection, including when replaying several transitions in a single batch.
            return find(jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class), false);
        }
        jdbc.update("""
                UPDATE infra_ops_alert_event SET state=?,last_seen_at=?,occurrences=?,recovered_at=?,evidence=?
                WHERE tenant_id=? AND instance_id=? AND id=? AND recovered_at IS NULL
                """, event.state().name(), new Timestamp(event.lastSeenAt()), event.occurrences(),
                event.recoveredAt() == null ? null : new Timestamp(event.recoveredAt()), json, tenant, instance, event.id());
        return event;
    }
}
