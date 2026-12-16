package cn.iocoder.yudao.module.infra.service.ops.performance;

import cn.iocoder.yudao.module.infra.service.ops.log.OpsLogEntry;
import com.alibaba.druid.filter.stat.StatFilterContext;
import com.alibaba.druid.filter.stat.StatFilterContextListenerAdapter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.BAD_REQUEST;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.infra.service.ops.performance.ApiWindow.*;

@Service
@ConditionalOnProperty(name = "fazemes.ops.enabled", havingValue = "true")
public class OpsPerformance extends StatFilterContextListenerAdapter {
    private static final long MINUTE = 60_000L;
    private static final int MAX_PENDING = 8192;
    private final ThreadLocal<Sql> current = new ThreadLocal<>();
    private final ThreadPoolTaskScheduler writer = new ThreadPoolTaskScheduler();
    private final ApiStatisticsStore store;
    private final MeterRegistry meters;
    private final String instance;
    private final long threshold;
    private final boolean legacy;
    private final Map<Key, ApiWindow> pending = new HashMap<>();
    private boolean delayed;
    private long dropped;

    public OpsPerformance(ApiStatisticsStore store, ObjectProvider<MeterRegistry> meters,
                          @Value("${fazemes.ops.instance-id}") String instance,
                          @Value("${fazemes.ops.slow-ms:1000}") long threshold,
                          @Value("${fazemes.ops.benchmark-legacy:false}") boolean legacy) {
        this.store = store;
        // The local MES server has no Actuator endpoint. Use an in-process registry in that profile.
        this.meters = meters.getIfAvailable(SimpleMeterRegistry::new);
        this.instance = instance;
        this.threshold = Math.max(1, threshold);
        this.legacy = legacy;
    }

    @PostConstruct
    public void start() {
        StatFilterContext.getInstance().addContextListener(this);
        writer.setThreadNamePrefix("ops-api-writer-");
        writer.setDaemon(true);
        writer.initialize();
        writer.scheduleWithFixedDelay(this::flush, Duration.ofSeconds(5));
    }

    @PreDestroy
    public void close() {
        StatFilterContext.getInstance().removeContextListener(this);
        writer.shutdown();
        flush();
    }

    public static final class Sql {
        long count, nanos, errors;
        public long count() { return count; }
        public long micros() { return nanos / 1000; }
        public long errors() { return errors; }
    }

    public void begin() { current.set(new Sql()); }
    public void clear() { current.remove(); }

    @Override
    public void executeAfter(String ignored, long nanos, Throwable error) {
        var sql = current.get();
        if (sql == null) return;
        sql.count++;
        sql.nanos += Math.max(0, nanos);
        if (error != null) sql.errors++;
    }

    public Sql finish(String method, String route, int status, Integer code, boolean thrown,
                      long ms, String trace) {
        Sql sql = current.get();
        if (sql == null) sql = new Sql();
        if ("/admin-api/infra/ops/performance".equals(route)) return sql;
        String verb = OpsLogEntry.safeMethod(method);
        String pattern = OpsLogEntry.safeRoute(route);
        Key key = new Key(System.currentTimeMillis() / MINUTE * MINUTE,
                verb == null ? "OTHER" : verb, pattern == null ? "/unmapped" : pattern);
        var category = outcome(status, code, thrown);
        synchronized (pending) {
            if (pending.size() >= MAX_PENDING && !pending.containsKey(key)) dropped++;
            else pending.computeIfAbsent(key, k -> new ApiWindow()).record(ms, ms >= threshold, category, sql, trace);
        }
        // No URLs, user identifiers or exception text in metric tags.
        meters.timer("fazemes.ops.http", "method", key.method(), "outcome", category.name())
                .record(ms, TimeUnit.MILLISECONDS);
        return sql;
    }

    // Serialize reads with persistence, never hold the request-side lock during database I/O.
    synchronized void flush() {
        Map<Key, ApiWindow> batch;
        synchronized (pending) {
            if (pending.isEmpty()) return;
            batch = new HashMap<>(pending);
            pending.clear();
        }
        try {
            store.save(batch);
            delayed = false;
        } catch (RuntimeException failure) {
            synchronized (pending) {
                batch.forEach((key, value) -> {
                    if (pending.size() >= MAX_PENDING && !pending.containsKey(key)) dropped += value.requests;
                    else pending.computeIfAbsent(key, k -> new ApiWindow()).merge(value);
                });
            }
            if (!delayed) LoggerFactory.getLogger(getClass()).warn("Statistics persistence deferred", failure);
            delayed = true;
        }
    }

    // Alert evaluation uses the same persisted minute and percentile calculation as the performance view.
    public synchronized long committedBefore(long now) {
        long boundary = (now - 10_000) / MINUTE * MINUTE;
        synchronized (pending) {
            return Math.min(boundary, pending.keySet().stream().mapToLong(Key::minute).min().orElse(boundary));
        }
    }

    public record Minute(long at, String method, String route, long requests, long errors,
                         long p95, double errorRate, String trace) {}

    public List<Minute> minutes(long from, long before) {
        return store.read(from, before - 1).entrySet().stream().map(e -> {
            var k = e.getKey();
            var s = e.getValue().summary(MINUTE);
            return new Minute(k.minute(), k.method(), k.route(), s.requests(),
                    s.systemErrors() + s.businessErrors() + s.denied(), s.p95(), s.errorRate(), s.worstTrace());
        }).toList();
    }

    public record Endpoint(String method, String route, Summary stats) {}
    public record Point(long at, Summary stats) {}
    public record View(String instance, long from, long to, long slowMs, boolean legacyDashboard,
                       boolean delayed, long dropped, long sinceStart, Summary summary, List<Endpoint> ranking,
                       List<Point> trend, List<ApiStatisticsStore.Resources> resources) {}

    public View view(String range, String method, String route) {
        int minutes = switch (range) {
            case "15m" -> 15;
            case "30m" -> 30;
            case "1h" -> 60;
            case "6h" -> 360;
            default -> throw exception(BAD_REQUEST);
        };
        if ((route == null) != (method == null) || route != null && (route.length() > 240 || method.length() > 12))
            throw exception(BAD_REQUEST);
        long to = System.currentTimeMillis();
        long from = (to / MINUTE - minutes + 1) * MINUTE;
        Map<Key, ApiWindow> all;
        long lost;
        boolean retry;
        synchronized (this) {
            all = store.read(from, to);
            synchronized (pending) {
                pending.forEach((key, value) -> {
                    if (key.minute() >= from && key.minute() <= to)
                        all.computeIfAbsent(key, k -> new ApiWindow()).merge(value);
                });
                lost = dropped;
            }
            retry = delayed;
        }
        var ranking = new HashMap<Key, ApiWindow>();
        var trend = new TreeMap<Long, ApiWindow>();
        var total = new ApiWindow();
        all.forEach((key, row) -> {
            ranking.computeIfAbsent(new Key(0, key.method(), key.route()), k -> new ApiWindow()).merge(row);
            if (route == null || route.equals(key.route()) && method.equals(key.method())) {
                trend.computeIfAbsent(key.minute(), k -> new ApiWindow()).merge(row);
                total.merge(row);
            }
        });
        var endpoints = ranking.entrySet().stream().map(e -> new Endpoint(e.getKey().method(),
                e.getKey().route(), e.getValue().summary(to - from)))
                .sorted(Comparator.comparingLong((Endpoint e) -> e.stats().p95()).reversed()
                        .thenComparing(Endpoint::route).thenComparing(Endpoint::method)).toList();
        List<Point> points = new ArrayList<>();
        for (long at = from; at <= to; at += MINUTE) {
            var row = trend.get(at);
            points.add(new Point(at, row == null ? null : row.summary(Math.min(MINUTE, to - at))));
        }
        long sinceStart = meters.find("fazemes.ops.http").timers().stream()
                .mapToLong(io.micrometer.core.instrument.Timer::count).sum();
        return new View(instance, from, to, threshold, legacy, retry, lost, sinceStart, total.summary(to - from),
                endpoints, points, store.resources(from, to));
    }
}
