package cn.iocoder.yudao.module.infra.service.ops.alert;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.infra.service.ops.log.OpsLogEntry;
import cn.iocoder.yudao.module.infra.service.ops.performance.OpsPerformance;
import com.google.common.hash.Hashing;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.util.*;

import static cn.iocoder.yudao.module.infra.service.ops.alert.AlertLifecycle.*;

@Service
@ConditionalOnProperty(name = "fazemes.ops.enabled", havingValue = "true")
public class AlertEngine {
    private final JdbcTemplate jdbc;
    private final OpsAlerts alerts;
    private final OpsPerformance performance;
    private final long tenant;
    private final String instance;

    public AlertEngine(JdbcTemplate jdbc, OpsAlerts alerts, OpsPerformance performance,
                       @Value("${fazemes.ops.tenant-id:1}") long tenant,
                       @Value("${fazemes.ops.instance-id}") String instance) {
        this.jdbc = jdbc;
        this.alerts = alerts;
        this.performance = performance;
        this.tenant = tenant;
        this.instance = instance;
    }

    record Progress(Map<String, Long> cursors, Map<String, Observation> pending) {}
    private static final Set<String> REASONS = Set.of("OK", "INVALID_RESPONSE", "TIMEOUT", "CONNECTION_FAILED",
            "HTTP_ERROR", "CHECK_FAILED");

    /** Checkpoint, observation counters and incident changes commit or roll back together. */
    @Transactional(rollbackFor = Exception.class)
    public void tick(long before) {
        var rules = alerts.rules(true);
        if (rules.isEmpty()) return;
        long start = rules.stream().mapToLong(Rule::changedAt).min().orElseThrow();
        var prior = jdbc.query("""
                SELECT progress FROM infra_ops_alert_checkpoint WHERE tenant_id=? AND instance_id=? FOR UPDATE
                """, (rs, i) -> JsonUtils.parseObject(rs.getString(1), Progress.class), tenant, instance);
        var progress = prior.isEmpty() ? new Progress(new HashMap<>(), new HashMap<>()) : prior.get(0);
        var batch = new Batch(progress, rules, alerts.openForUpdate());
        services(batch, start);
        resources(batch, start);
        apis(batch, start, before);
        jdbc.update("""
                INSERT INTO infra_ops_alert_checkpoint(tenant_id,instance_id,progress,evaluated_at)
                VALUES (?,?,?,NOW(3)) ON DUPLICATE KEY UPDATE progress=VALUES(progress),evaluated_at=NOW(3)
                """, tenant, instance, JsonUtils.toJsonString(progress));
    }

    private class Batch {
        final Progress progress;
        final Map<String, Rule> rules = new HashMap<>();
        final Map<String, Event> active = new HashMap<>();
        Batch(Progress progress, List<Rule> source, List<Event> open) {
            this.progress = progress;
            source.forEach(r -> rules.put(r.metric(), r));
            open.forEach(e -> active.put(e.key(), e));
        }

        void accept(String metric, String subject, Reading sample) {
            var rule = rules.get(metric);
            if (rule == null || sample.at() < rule.changedAt()) return;
            String key = rule.id() + ":" + Hashing.sha256().hashString(subject, StandardCharsets.UTF_8);
            var outcome = evaluate(rule, key, subject, sample, progress.pending().get(key), active.get(key));
            if (outcome.pending() == null) progress.pending().remove(key);
            else progress.pending().put(key, outcome.pending());
            if (outcome.event() == null) {
                if (outcome.action() != null)
                    alerts.publish(outcome.pending().traceId(), metric, 0, outcome.action(), sample.at());
                return;
            }
            var saved = alerts.save(outcome.event());
            if (saved.recoveredAt() == null) active.put(key, saved);
            else active.remove(key);
            if (outcome.action() != null)
                alerts.publish(saved.evidence().traceId(), metric, saved.id(), outcome.action(), sample.at());
        }
    }

    private record Target(long id, String key) {}
    private record Check(long at, String status, String reason) {}

    private void services(Batch batch, long start) {
        var targets = jdbc.query("""
                SELECT id,target_ref FROM infra_ops_service WHERE tenant_id=? AND deleted=0 AND enabled=1
                AND instance_id=CONCAT(?,':',target_ref) ORDER BY id LIMIT 32
                """, (r, i) -> new Target(r.getLong(1), r.getString(2)), tenant, instance);
        for (var target : targets) {
            String cursor = "service:" + target.id();
            var checks = jdbc.query("""
                    SELECT checked_at,status,reason FROM infra_ops_service_check
                    WHERE tenant_id=? AND service_id=? AND checked_at>? ORDER BY checked_at LIMIT 240
                    """, (r, i) -> new Check(r.getTimestamp(1).getTime(), r.getString(2), r.getString(3)),
                    tenant, target.id(), new Timestamp(batch.progress.cursors().getOrDefault(cursor, start - 1)));
            for (var check : checks) {
                if (Set.of("UP", "DOWN").contains(check.status())) {
                    var reason = check.reason() != null && REASONS.contains(check.reason()) ? check.reason() : "CHECK_FAILED";
                    batch.accept("service", target.key(), new Reading(check.at(),
                            "UP".equals(check.status()) ? 0 : 1, reason, 0, 0, null));
                }
                batch.progress.cursors().put(cursor, check.at());
            }
        }
    }

    private record Snapshot(long at, Map<?, ?> data) {}

    private void resources(Batch batch, long start) {
        var cursor = batch.progress.cursors();
        var snapshots = jdbc.query("""
                SELECT sampled_at,metrics FROM infra_ops_metric_snapshot
                WHERE tenant_id=? AND instance_id=? AND interval_seconds=5 AND sampled_at>? ORDER BY sampled_at LIMIT 240
                """, (r, i) -> new Snapshot(r.getTimestamp(1).getTime(), JsonUtils.parseObject(r.getString(2), Map.class)),
                tenant, instance, new Timestamp(cursor.getOrDefault("host", start - 1)));
        for (var snapshot : snapshots) {
            long at = snapshot.at();
            var data = snapshot.data();
            long interval = at - cursor.getOrDefault("host", at);
            if (data.get("gcTimeDelta") instanceof Number ms && interval > 0 && interval < 15_000) {
                batch.accept("gcRatio", instance, new Reading(at, ms.doubleValue() * 100 / interval, null, 0, 0, null));
            }
            for (String metric : List.of("cpu", "memory", "heap", "deadlocked", "disk", "poolUsage")) {
                if (!(data.get(metric) instanceof Number n)) continue;
                long time = at;
                if (metric.equals("disk") || metric.equals("poolUsage")) {
                    String key = metric.equals("disk") ? "diskSampleAt" : "poolSampleAt";
                    if (!(data.get(key) instanceof Number timestamp)) continue;
                    time = timestamp.longValue();
                    if (time <= cursor.getOrDefault(key, 0L)) continue;
                    cursor.put(key, time);
                }
                batch.accept(metric, instance, new Reading(time, n.doubleValue(), null, 0, 0, null));
            }
            cursor.put("host", at);
        }
    }

    private void apis(Batch batch, long start, long before) {
        var cursor = batch.progress.cursors();
        long from = cursor.getOrDefault("api", ((start + 59_999) / 60_000) * 60_000);
        if (from >= before) return;
        long until = Math.min(before, from + 30 * 60_000);
        for (var row : performance.minutes(from, until)) {
            if (OpsLogEntry.safeRoute(row.route()) == null || OpsLogEntry.safeMethod(row.method()) == null) continue;
            String subject = row.method() + " " + row.route();
            String trace = row.trace() != null && row.trace().matches("[0-9a-f]{32}") ? row.trace() : null;
            // The event time is the end of the observed minute. Skip partial windows after a policy change.
            long at = row.at() + 60_000;
            for (String metric : List.of("p95", "errorRate")) {
                var rule = batch.rules.get(metric);
                if (rule == null || rule.changedAt() > row.at()) continue;
                double value = metric.equals("p95") ? row.p95() : row.errorRate();
                batch.accept(metric, subject, new Reading(at, value, null, row.requests(), row.errors(), trace));
            }
        }
        cursor.put("api", until);
    }
}
