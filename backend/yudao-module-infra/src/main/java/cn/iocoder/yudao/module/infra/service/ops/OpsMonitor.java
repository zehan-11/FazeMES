package cn.iocoder.yudao.module.infra.service.ops;

import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.infra.controller.admin.monitor.vo.DatabaseMonitorRespVO;
import cn.iocoder.yudao.module.infra.controller.admin.monitor.vo.ServerMonitorRespVO;
import cn.iocoder.yudao.module.infra.service.monitor.PlatformMonitorService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.connection.RedisServerCommands;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Service;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.time.Duration;
import java.util.*;

@Service
@ConditionalOnProperty(name = "fazemes.ops.enabled", havingValue = "true")
public class OpsMonitor {

    private static final Logger LOG = LoggerFactory.getLogger(OpsMonitor.class);
    private static final Logger EVENTS = LoggerFactory.getLogger("ops.alert");
    private final Set<String> unavailable = new HashSet<>();
    private final PlatformMonitorService platform;
    private final StringRedisTemplate redis;
    private final OpsHistory history;
    private final long tenant;
    private final String instance;
    private final ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();

    private volatile Snapshot snapshot;
    private long diskAt;
    private long dbAt;
    private List<ServerMonitorRespVO.Disk> disks = List.of();
    private List<Pool> pools = List.of();
    private ServerMonitorRespVO previous;
    private long lastWarning;

    public OpsMonitor(PlatformMonitorService platform, StringRedisTemplate redis, OpsHistory history,
                      @Value("${fazemes.ops.tenant-id:1}") long tenant,
                      @Value("${fazemes.ops.instance-id}") String instance) {
        this.platform = platform;
        this.redis = redis;
        this.history = history;
        this.tenant = tenant;
        this.instance = instance;
    }

    public boolean inScope() {
        var user = SecurityFrameworkUtils.getLoginUser();
        return user != null && Objects.equals(user.getTenantId(), tenant)
                && Objects.equals(TenantContextHolder.getTenantId(), tenant);
    }

    public record Pool(long id, String type, boolean enabled, boolean sqlEnabled, Map<String, Number> values,
                       List<DatabaseMonitorRespVO.Sql> sql) {}
    public record Snapshot(long sampledAt, long diskAt, long databaseAt, ServerMonitorRespVO server,
                           Map<String, Number> metrics, List<Pool> pools, List<String> unavailable) {}
    public record Overview(String instanceId, long now, Snapshot sample, List<OpsHistory.Target> services) {}

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        scheduler.setThreadNamePrefix("ops-sampler-");
        scheduler.setDaemon(true);
        scheduler.initialize();
        LoggerFactory.getLogger("ops.application").info("运维采集器已启动");
        scheduler.scheduleWithFixedDelay(this::tick, Duration.ofSeconds(5));
    }

    @PreDestroy
    public void close() {
        scheduler.shutdown();
    }

    public Overview overview() {
        return new Overview(instance, System.currentTimeMillis(), snapshot, history.services());
    }

    private void tick() {
        try {
            sample();
        } catch (RuntimeException ex) {
            warn("server", ex);
        }
    }

    private void warn(String source, RuntimeException ex) {
        if (System.currentTimeMillis() - lastWarning > 60_000) {
            LOG.warn("Ops sampling failed for {}", source, ex);
            lastWarning = System.currentTimeMillis();
        }
    }

    private void sample() {
        long now = System.currentTimeMillis();
        List<String> failures = new ArrayList<>();
        if (now - diskAt >= 60_000) {
            try {
                disks = platform.disks();
                diskAt = now;
            } catch (RuntimeException ex) {
                disks = List.of();
                warn("disk", ex);
            }
        }
        if (disks.isEmpty()) failures.add("disk");
        var host = platform.server(disks);
        Map<String, Number> metrics = new TreeMap<>();
        if (host.systemCpuLoad() != null) metrics.put("cpu", host.systemCpuLoad() * 100);
        if (host.processCpuLoad() != null) metrics.put("processCpu", host.processCpuLoad() * 100);
        if (host.physicalMemoryTotal() != null && host.physicalMemoryFree() != null
                && host.physicalMemoryTotal() > 0 && host.physicalMemoryFree() >= 0) {
            metrics.put("memory", 100.0 * (host.physicalMemoryTotal() - host.physicalMemoryFree()) / host.physicalMemoryTotal());
        }
        metrics.put("heapUsed", host.heapUsed());
        metrics.put("nonHeapUsed", host.nonHeapUsed());
        if (host.heapMax() > 0) metrics.put("heap", 100.0 * host.heapUsed() / host.heapMax());
        metrics.put("threads", host.liveThreads());
        disks.stream().filter(d -> d.total() > 0 && d.usable() >= 0)
                .mapToDouble(d -> 100.0 * (d.total() - d.usable()) / d.total()).max()
                .ifPresent(n -> metrics.put("disk", n));
        try {
            var threads = ManagementFactory.getThreadMXBean();
            long blocked = Arrays.stream(threads.getThreadInfo(threads.getAllThreadIds(), 0))
                    .filter(Objects::nonNull).map(ThreadInfo::getThreadState).filter(Thread.State.BLOCKED::equals).count();
            long[] deadlocked = threads.isSynchronizerUsageSupported()
                    ? threads.findDeadlockedThreads() : threads.findMonitorDeadlockedThreads();
            metrics.put("blocked", blocked);
            metrics.put("deadlocked", deadlocked == null ? 0 : deadlocked.length);
        } catch (RuntimeException ex) {
            failures.add("threads");
            warn("threads", ex);
        }
        if (previous != null && previous.startedTime() == host.startedTime()
                && host.sampleTime() - previous.sampleTime() < 15_000) {
            if (host.gcCount() >= previous.gcCount()) metrics.put("gcDelta", host.gcCount() - previous.gcCount());
            if (host.gcMillis() >= previous.gcMillis()) metrics.put("gcTimeDelta", host.gcMillis() - previous.gcMillis());
        }
        previous = host;
        try {
            Properties info = redis.execute((RedisCallback<Properties>) RedisServerCommands::info);
            if (info == null) throw new IllegalStateException("Redis INFO unavailable");
            addRedis(metrics, info);
        } catch (RuntimeException ex) {
            failures.add("redis");
            warn("redis", ex);
        }

        Map<String, Map<String, Number>> poolRows = new TreeMap<>();
        if (now - dbAt >= 10_000) {
            try {
                var db = platform.database();
                pools = db.pools().stream().map(OpsMonitor::pool).toList();
                dbAt = db.sampleTime();
                for (Pool pool : pools) poolRows.put(String.valueOf(pool.id()), pool.values());
            } catch (RuntimeException ex) {
                pools = List.of();
                warn("database", ex);
            }
        }
        if (pools.isEmpty()) {
            failures.add("database");
        } else {
            long connections = sum("active");
            long capacity = sum("maxActive");
            metrics.put("connections", connections);
            metrics.put("waiting", sum("waiting"));
            if (capacity > 0) metrics.put("poolUsage", 100.0 * connections / capacity);
            if (pools.stream().allMatch(Pool::sqlEnabled)) {
                metrics.put("sqlCount", sum("sqlCount"));
                metrics.put("sqlErrors", sum("sqlErrors"));
            }
        }
        try {
            // A 5 s snapshot may reuse a 60 s disk reading or a 10 s pool reading.
            var stored = new TreeMap<>(metrics);
            if (metrics.containsKey("disk")) stored.put("diskSampleAt", diskAt);
            if (metrics.containsKey("poolUsage")) stored.put("poolSampleAt", dbAt);
            history.append(host.sampleTime(), stored, poolRows);
        } catch (RuntimeException ex) {
            failures.add("storage");
            warn("storage", ex);
        }
        for (String source : List.of("disk", "threads", "database", "redis", "storage")) {
            boolean failed = failures.contains(source);
            if (failed == unavailable.contains(source)) continue;
            try (var ignored = org.slf4j.MDC.putCloseable("ops.handler", "sampler#" + source)) {
                if (failed) {
                    unavailable.add(source);
                    EVENTS.warn("采集异常");
                } else {
                    unavailable.remove(source);
                    EVENTS.info("采集恢复");
                }
            }
        }
        snapshot = new Snapshot(host.sampleTime(), diskAt, dbAt, host, Map.copyOf(metrics), pools, List.copyOf(failures));
    }

    private long sum(String field) {
        return pools.stream().mapToLong(p -> p.values().get(field).longValue()).sum();
    }

    static void addRedis(Map<String, Number> metrics, Properties info) {
        metrics.put("redisMemory", Long.parseLong(info.getProperty("used_memory")));
        metrics.put("redisClients", Long.parseLong(info.getProperty("connected_clients")));
        long hits = Long.parseLong(info.getProperty("keyspace_hits"));
        long misses = Long.parseLong(info.getProperty("keyspace_misses"));
        if (hits + misses > 0) metrics.put("redisHitRate", 100.0 * hits / (hits + misses));
    }

    private static Pool pool(DatabaseMonitorRespVO.Pool source) {
        Map<String, Number> fields = new TreeMap<>();
        fields.put("active", source.active());
        fields.put("idle", source.idle());
        fields.put("maxActive", source.maxActive());
        fields.put("peakActive", source.peakActive());
        fields.put("waiting", source.waitingThreads());
        fields.put("waitCount", source.waitCount());
        fields.put("errors", source.errors());
        if (source.sqlStatisticsEnabled()) {
            fields.put("sqlCount", source.sqlExecuteCount());
            fields.put("sqlErrors", source.sqlErrorCount());
        }
        return new Pool(source.id(), source.databaseType(), source.enabled() && !source.closed(),
                source.sqlStatisticsEnabled(), Map.copyOf(fields), source.sql());
    }
}
