package cn.iocoder.yudao.module.infra.service.ops.performance;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.util.*;

import static cn.iocoder.yudao.module.infra.service.ops.performance.ApiWindow.*;

@Repository
@ConditionalOnProperty(name = "fazemes.ops.enabled", havingValue = "true")
public class ApiStatisticsStore {
    private final JdbcTemplate jdbc;
    private final long tenant;
    private final String instance;

    public ApiStatisticsStore(JdbcTemplate jdbc, @Value("${fazemes.ops.tenant-id:1}") long tenant,
                              @Value("${fazemes.ops.instance-id}") String instance) {
        this.jdbc = jdbc;
        this.tenant = tenant;
        this.instance = instance;
    }

    Map<Key, ApiWindow> read(long from, long to) {
        var result = new LinkedHashMap<Key, ApiWindow>();
        jdbc.query("""
                SELECT window_start,method,route,requests,system_errors,business_errors,denied,
                       slow_requests,total_ms,max_ms,histogram
                FROM infra_ops_api_statistics
                WHERE tenant_id=? AND instance_id=? AND window_start>=? AND window_start<=?
                ORDER BY window_start
                """, (RowCallbackHandler) rs -> {
            var key = new Key(rs.getTimestamp(1).getTime(), rs.getString(2), rs.getString(3));
            var row = new ApiWindow();
            row.requests = rs.getLong(4);
            row.system = rs.getLong(5);
            row.business = rs.getLong(6);
            row.denied = rs.getLong(7);
            row.slow = rs.getLong(8);
            row.total = rs.getLong(9);
            row.max = rs.getLong(10);
            var dist = JsonUtils.parseObject(rs.getString(11), Distribution.class);
            row.bins.putAll(dist.ms());
            row.sqlCount = dist.sqlCount();
            row.sqlNanos = dist.sqlNanos();
            row.sqlErrors = dist.sqlErrors();
            row.worstTrace = dist.worstTrace();
            result.put(key, row);
        }, tenant, instance, new Timestamp(from), new Timestamp(to));
        return result;
    }

    /** Only this instance's background writer touches these keys, including after a same-minute restart. */
    @Transactional(rollbackFor = Exception.class)
    public void save(Map<Key, ApiWindow> delta) {
        var minutes = delta.keySet().stream().mapToLong(Key::minute).summaryStatistics();
        var existing = read(minutes.getMin(), minutes.getMax());
        jdbc.batchUpdate("""
                INSERT INTO infra_ops_api_statistics
                   (tenant_id,instance_id,window_start,method,route,requests,system_errors,business_errors,
                    denied,slow_requests,total_ms,max_ms,histogram)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON DUPLICATE KEY UPDATE requests=VALUES(requests),system_errors=VALUES(system_errors),
                    business_errors=VALUES(business_errors),denied=VALUES(denied),slow_requests=VALUES(slow_requests),
                    total_ms=VALUES(total_ms),max_ms=VALUES(max_ms),histogram=VALUES(histogram)
                """, delta.entrySet().stream().map(entry -> {
            var key = entry.getKey();
            var row = existing.getOrDefault(key, new ApiWindow());
            row.merge(entry.getValue());
            return new Object[]{tenant, instance, new Timestamp(key.minute()), key.method(), key.route(),
                    row.requests, row.system, row.business, row.denied, row.slow, row.total, row.max,
                    JsonUtils.toJsonString(row.distribution())};
        }).toList());
    }

    public record Resources(long at, int samples, Double cpu, Double processCpu, Double memory,
                            Double heap, Double gcMillis, Double connections, Double poolUsage) {}

    List<Resources> resources(long from, long to) {
        // Raw 5-second samples only. GC is a delta, pool saturation is a peak, CPU/memory are means.
        return jdbc.query("""
                SELECT UNIX_TIMESTAMP(sampled_at) DIV 60 AS minute_id,COUNT(*),
                    AVG(metrics->>'$.cpu'),AVG(metrics->>'$.processCpu'),AVG(metrics->>'$.memory'),
                    AVG(metrics->>'$.heap'),SUM(metrics->>'$.gcTimeDelta'),
                    MAX((metrics->>'$.connections')+0),MAX((metrics->>'$.poolUsage')+0)
                FROM infra_ops_metric_snapshot
                WHERE tenant_id=? AND instance_id=? AND interval_seconds=5 AND sampled_at>=? AND sampled_at<=?
                GROUP BY minute_id ORDER BY minute_id
                """, (rs, i) -> new Resources(rs.getLong(1) * 60_000, rs.getInt(2),
                rs.getObject(3, Double.class), rs.getObject(4, Double.class), rs.getObject(5, Double.class),
                rs.getObject(6, Double.class), rs.getObject(7, Double.class), rs.getObject(8, Double.class),
                rs.getObject(9, Double.class)), tenant, instance, new Timestamp(from), new Timestamp(to));
    }
}
