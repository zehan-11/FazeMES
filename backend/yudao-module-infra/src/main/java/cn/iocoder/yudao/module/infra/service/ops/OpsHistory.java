package cn.iocoder.yudao.module.infra.service.ops;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.BAD_REQUEST;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;

@Service
@ConditionalOnProperty(name = "fazemes.ops.enabled", havingValue = "true")
public class OpsHistory {

    private static final Set<String> METRICS = Set.of("cpu", "processCpu", "memory", "heap", "heapUsed",
            "nonHeapUsed", "threads", "blocked", "deadlocked", "gcDelta", "gcTimeDelta", "disk",
            "connections", "poolUsage", "waiting", "sqlCount", "sqlErrors", "redisMemory", "redisClients",
            "redisHitRate");
    private static final Map<String, Integer> RANGES = Map.of("15m", 900, "30m", 1800, "1h", 3600,
            "6h", 21600, "24h", 86400, "7d", 604800);
    private static final long MINUTE = 60_000L;

    private final JdbcTemplate jdbc;
    private final long tenant;
    private final String instance;

    public OpsHistory(JdbcTemplate jdbc, @Value("${fazemes.ops.tenant-id:1}") long tenant,
                      @Value("${fazemes.ops.instance-id}") String instance) {
        this.jdbc = jdbc;
        this.tenant = tenant;
        this.instance = instance;
    }

    public record Point(long at, Double value) {}
    public record Series(String metric, String range, int stepSeconds, long from, long to, List<Point> points) {}
    public record Check(long checkedAt, String status, Integer latencyMs, String reason) {}
    public record Target(String key, String name, String type, String status, List<Check> checks) {}

    // Only the single sampler writes. Restarting in the middle of a minute retains its earlier raw samples.
    private long lastRollup;
    public void append(long at, Map<String, Number> metrics, Map<String, Map<String, Number>> pools) {
        long currentMinute = at / MINUTE * MINUTE;
        save(at, 5, null, metrics);
        for (var pool : pools.entrySet()) save(at, 10, pool.getKey(), pool.getValue());
        if (lastRollup == currentMinute) return;
        // Catch up after downtime. Only minutes containing actual samples produce a row.
        Long latest = jdbc.queryForObject("""
                SELECT MAX(UNIX_TIMESTAMP(sampled_at)*1000) FROM infra_ops_metric_snapshot
                WHERE tenant_id=? AND instance_id=? AND interval_seconds=60
                """, Long.class, tenant, instance);
        long first = Math.max(currentMinute - 86_400_000L, latest == null ? 0 : latest + MINUTE);
        if (first < currentMinute) {
            rollup(first, currentMinute, true);
            rollup(first, currentMinute, false);
        }
        lastRollup = currentMinute;
    }

    private void save(long at, int seconds, String pool, Map<String, ? extends Number> data) {
        String json = JsonUtils.toJsonString(data);
        if (pool == null) {
            jdbc.update("""
                    INSERT INTO infra_ops_metric_snapshot (tenant_id,instance_id,sampled_at,interval_seconds,metrics)
                    VALUES (?,?,?,?,?) ON DUPLICATE KEY UPDATE metrics=VALUES(metrics)
                    """, tenant, instance, new Timestamp(at), seconds, json);
        } else {
            jdbc.update("""
                    INSERT INTO infra_ops_database_snapshot (tenant_id,instance_id,pool_id,sampled_at,interval_seconds,metrics)
                    VALUES (?,?,?,?,?,?) ON DUPLICATE KEY UPDATE metrics=VALUES(metrics)
                    """, tenant, instance, pool, new Timestamp(at), seconds, json);
        }
    }

    private record Bucket(long at, String pool) {}

    private void rollup(long from, long until, boolean database) {
        String query = database
                ? "SELECT sampled_at,pool_id,metrics FROM infra_ops_database_snapshot "
                : "SELECT sampled_at,NULL,metrics FROM infra_ops_metric_snapshot ";
        Map<Bucket, Map<String, DoubleSummaryStatistics>> buckets = new LinkedHashMap<>();
        jdbc.query(query + """
                WHERE tenant_id=? AND instance_id=? AND interval_seconds=? AND sampled_at>=? AND sampled_at<?
                ORDER BY sampled_at
                """, (RowCallbackHandler) rs -> {
            long minute = rs.getTimestamp(1).getTime() / MINUTE * MINUTE;
            var key = new Bucket(minute, rs.getString(2));
            var values = buckets.computeIfAbsent(key, ignored -> new TreeMap<>());
            Map<?, ?> stored = JsonUtils.parseObject(rs.getString(3), Map.class);
            stored.forEach((name, value) -> {
                if (value == null) return;
                double n = Double.parseDouble(value.toString());
                values.computeIfAbsent(name.toString(), ignored -> new DoubleSummaryStatistics()).accept(n);
            });
        }, tenant, instance, database ? 10 : 5, new Timestamp(from), new Timestamp(until));
        buckets.forEach((key, data) -> {
            Map<String, Number> means = new TreeMap<>();
            data.forEach((name, stats) -> means.put(name, stats.getAverage()));
            save(key.at(), 60, key.pool(), means);
        });
    }

    public Series series(String metric, String range) {
        if (!METRICS.contains(metric) || !RANGES.containsKey(range)) throw exception(BAD_REQUEST);
        long now = System.currentTimeMillis();
        long from = now - RANGES.get(range) * 1000L;
        int step = switch (range) {
            case "7d" -> 900;
            case "24h" -> 60;
            default -> 5;
        };
        List<Point> points = new ArrayList<>();
        // Read the raw tail after the last persisted mean, even if the sampler is still
        // closing the previous minute or has just restarted. Never include a bucket twice.
        long boundary = step == 5 ? from : now / MINUTE * MINUTE;
        String query = """
                SELECT sampled_at,JSON_UNQUOTE(JSON_EXTRACT(metrics, ?)) FROM infra_ops_metric_snapshot
                WHERE tenant_id=? AND instance_id=? AND interval_seconds=? AND sampled_at>=? AND sampled_at<?
                ORDER BY sampled_at
                """;
        RowCallbackHandler collect = rs -> {
            String value = rs.getString(2);
            Double number = value == null || "null".equals(value) ? null : Double.valueOf(value);
            points.add(new Point(rs.getTimestamp(1).getTime(), number));
        };
        if (step > 5) {
            jdbc.query(query, collect, "$." + metric, tenant, instance, 60, new Timestamp(from), new Timestamp(boundary));
            long rolledUntil = points.isEmpty() ? from : points.get(points.size() - 1).at() + MINUTE;
            boundary = Math.max(rolledUntil, now - 86_400_000L);
        }
        jdbc.query(query, collect, "$." + metric, tenant, instance, 5, new Timestamp(boundary), new Timestamp(now + 1));
        return new Series(metric, range, step, from, now, step == 5 ? points : group(points, step));
    }

    static List<Point> group(List<Point> input, int stepSeconds) {
        Map<Long, DoubleSummaryStatistics> groups = new TreeMap<>();
        long step = stepSeconds * 1000L;
        for (Point point : input) {
            var stats = groups.computeIfAbsent(point.at() / step * step, ignored -> new DoubleSummaryStatistics());
            if (point.value() != null) stats.accept(point.value());
        }
        return groups.entrySet().stream().map(e -> new Point(e.getKey(),
                e.getValue().getCount() == 0 ? null : e.getValue().getAverage())).toList();
    }

    public List<Target> services() {
        var entries = jdbc.query("""
                SELECT id,name,check_type,target_ref,enabled,interval_seconds FROM infra_ops_service
                WHERE tenant_id=? AND deleted=0 AND instance_id=CONCAT(?,':',target_ref) ORDER BY id LIMIT 32
                """, (rs, row) -> new Registration(rs.getLong(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getBoolean(5), rs.getInt(6)), tenant, instance);
        List<Target> result = new ArrayList<>();
        for (var reg : entries) {
            List<Check> recent = reg.enabled() ? jdbc.query("""
                    SELECT checked_at,status,latency_ms,reason FROM infra_ops_service_check
                    WHERE tenant_id=? AND service_id=? ORDER BY checked_at DESC LIMIT 60
                    """, (rs, row) -> new Check(rs.getTimestamp(1).getTime(), rs.getString(2),
                    rs.getObject(3, Integer.class), rs.getString(4)), tenant, reg.id()) : List.of();
            String status = "NOT_CONFIGURED";
            if (reg.enabled()) {
                status = recent.isEmpty() || System.currentTimeMillis() - recent.get(0).checkedAt() > reg.interval() * 3500L
                        ? "UNKNOWN" : recent.get(0).status();
            }
            result.add(new Target(reg.key(), reg.name(), reg.type(), status, recent));
        }
        return result;
    }

    private record Registration(long id, String name, String type, String key, boolean enabled, int interval) {}
}
