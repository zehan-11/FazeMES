package cn.iocoder.yudao.module.infra.service.ops.performance;

import java.util.Map;
import java.util.TreeMap;

/** One cumulative distribution per route and completion minute. Merge counts, never average percentiles. */
public final class ApiWindow {
    enum Outcome { OK, SYSTEM, BUSINESS, DENIED }

    static Outcome outcome(int status, Integer code, boolean thrown) {
        if (status >= 500 || code != null && code >= 500 && code < 600) return Outcome.SYSTEM;
        if (status == 401 || status == 403 || code != null && (code == 401 || code == 403)) return Outcome.DENIED;
        if (status >= 400 || code != null && code != 0) return Outcome.BUSINESS;
        return thrown ? Outcome.SYSTEM : Outcome.OK;
    }

    record Key(long minute, String method, String route) {}
    record Distribution(Map<Long, Long> ms, long sqlCount, long sqlNanos, long sqlErrors, String worstTrace) {}
    public record Summary(long requests, double qps, double avgMs, long p50, long p95, long p99, long maxMs,
                   long systemErrors, long businessErrors, long denied, double errorRate, long slowRequests,
                   long sqlCount, double sqlPerRequest, double sqlMs, double sqlMsPerRequest, long sqlErrors,
                   String worstTrace) {}

    long requests, total, max, system, business, denied, slow, sqlCount, sqlNanos, sqlErrors;
    String worstTrace;
    final TreeMap<Long, Long> bins = new TreeMap<>();

    void record(long ms, boolean isSlow, Outcome outcome, OpsPerformance.Sql sql, String trace) {
        requests++;
        total += ms;
        if (isSlow) slow++;
        switch (outcome) {
            case SYSTEM -> system++;
            case BUSINESS -> business++;
            case DENIED -> denied++;
        }
        if (ms >= max) {
            max = ms;
            worstTrace = trace;
        }
        bins.merge(ms, 1L, Long::sum);
        sqlCount += sql.count;
        sqlNanos += sql.nanos;
        sqlErrors += sql.errors;
    }

    Distribution distribution() {
        return new Distribution(bins, sqlCount, sqlNanos, sqlErrors, worstTrace);
    }

    void merge(ApiWindow other) {
        requests += other.requests;
        total += other.total;
        system += other.system;
        business += other.business;
        denied += other.denied;
        slow += other.slow;
        sqlCount += other.sqlCount;
        sqlNanos += other.sqlNanos;
        sqlErrors += other.sqlErrors;
        if (other.max >= max) {
            max = other.max;
            worstTrace = other.worstTrace;
        }
        other.bins.forEach((latency, count) -> bins.merge(latency, count, Long::sum));
    }

    long percentile(int percent) {
        long rank = (requests * percent + 99) / 100;
        for (var bin : bins.entrySet()) {
            rank -= bin.getValue();
            if (rank <= 0) return bin.getKey();
        }
        return 0;
    }

    Summary summary(long durationMs) {
        double n = Math.max(1, requests);
        return new Summary(requests, requests * 1000.0 / Math.max(1, durationMs), total / n,
                percentile(50), percentile(95), percentile(99), max, system, business, denied,
                (system + business + denied) * 100.0 / n, slow, sqlCount, sqlCount / n, sqlNanos / 1e6,
                sqlNanos / 1e6 / n, sqlErrors, worstTrace);
    }
}
