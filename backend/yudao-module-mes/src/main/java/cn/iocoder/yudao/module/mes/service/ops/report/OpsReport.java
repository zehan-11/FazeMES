package cn.iocoder.yudao.module.mes.service.ops.report;

import cn.iocoder.yudao.module.infra.service.ops.alert.AlertLifecycle;
import cn.iocoder.yudao.module.infra.service.ops.performance.ApiStatisticsStore;
import cn.iocoder.yudao.module.infra.service.ops.performance.ApiWindow;
import cn.iocoder.yudao.module.mes.service.ops.OpsEvidence;
import cn.iocoder.yudao.module.mes.service.ops.OpsReasoner;

import java.util.List;
import java.util.Map;

/** Portable data only. Never serialize live beans, raw requests, caller identities or SQL text. */
public record OpsReport(int schemaVersion, Kind type, String instance, long generatedAt, String title,
                        Monitor monitor, Performance performance, Diagnosis diagnosis) {
    public static final int VERSION = 1;
    public enum Kind {
        MONITOR("监控快照"), PERFORMANCE("性能分析"), DIAGNOSIS("故障诊断");
        final String label;
        Kind(String label) { this.label = label; }
    }

    public record Document(OpsReport report, String sha256) {}
    public record Disk(String volume, long total, long usable) {}
    public record Pool(String type, boolean enabled, long active, long idle, long maxActive, long waiting, long errors) {}
    public record ServiceState(String key, String name, String status, Long checkedAt, Integer latencyMs, String reason) {}
    public record Monitor(long sampledAt, long diskAt, long databaseAt, String osName, int processors,
                          String javaVersion, long uptimeMillis, long heapMax, long gcCount, long gcMillis,
                          Map<String, Double> metrics, List<String> unavailable, List<Disk> disks,
                          List<Pool> pools, List<ServiceState> services) {}

    public record Route(String method, String route, ApiWindow.Summary stats) {}
    public record Minute(long at, long requests, long slowRequests, long errors, long p95) {}
    public record Measurement(double avg, long p95, long p99, double throughput, double sql, double sqlMs,
                              double cpu, double errorRate, long n) {}
    public record Comparison(int users, String date, int warmup, int seconds, int rounds,
                             Measurement before, Measurement after) {}
    public record Performance(String range, long from, long to, long slowMs, boolean delayed, long dropped,
                              boolean legacyDashboard, ApiWindow.Summary summary, List<Route> ranking,
                              List<Minute> minutes, List<ApiStatisticsStore.Resources> resources,
                              List<Comparison> benchmark) {}

    public record Alert(long id, String name, String metric, String subject, String severity,
                        AlertLifecycle.State state, long startedAt, long lastSeenAt, int occurrences,
                        Long recoveredAt, int healthy, int required, String traceId, List<AlertLifecycle.Step> steps) {}
    public record Log(long at, String level, String message) {}
    public record Diagnosis(long diagnosisId, long diagnosedAt, String summary, String verification,
                            List<OpsEvidence.Fact> facts, OpsReasoner.Analysis analysis,
                            Alert alert, List<Log> logs, boolean partialLogs) {}
}
