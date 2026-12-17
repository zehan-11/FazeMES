package cn.iocoder.yudao.module.mes.service.ops.report;

import cn.iocoder.yudao.module.infra.service.ops.alert.AlertLifecycle;
import cn.iocoder.yudao.module.infra.service.ops.log.OpsLogEntry;
import cn.iocoder.yudao.module.infra.service.ops.performance.ApiWindow;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

import static cn.iocoder.yudao.module.mes.service.ops.report.OpsReport.*;

/** Separate, closed Jackson schema. The application mapper may accept extra fields or serialize longs as strings. */
public final class OpsReportCodec {
    public static final int LIMIT = 1024 * 1024;
    private static final ObjectMapper JSON = JsonMapper.builder(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(16)
                    .maxStringLength(4096).maxNumberLength(32).build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .serializationInclusion(JsonInclude.Include.NON_NULL).build();
    private static final Set<String> METRICS = Set.of("cpu","processCpu","memory","disk","heap","heapUsed",
            "nonHeapUsed","threads","blocked","deadlocked","gcDelta","gcTimeDelta","connections","poolUsage",
            "waiting","sqlCount","sqlErrors","redisMemory","redisClients","redisHitRate");
    static final Map<String, Integer> RANGES = Map.of("15m",15, "30m",30, "1h",60, "6h",360);

    private OpsReportCodec() {}

    public record Inspection(boolean valid, String message, Document document) {}

    // Use identical inclusion rules in the REST envelope and the downloaded file.
    public static JsonNode view(Object value) { return JSON.valueToTree(value); }

    static byte[] bytes(Object value) {
        try {
            return JSON.writeValueAsBytes(value);
        } catch (IOException e) {
            throw new IllegalStateException("Report serialization failed");
        }
    }

    private static String digest(OpsReport report) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes(report)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static Document seal(OpsReport report) {
        require(valid(report));
        Document document = new Document(report, digest(report));
        require(bytes(document).length <= LIMIT);
        return document;
    }

    // Rebuild the typed document before comparing its stored digest.
    static Document restore(String content, String sha256) {
        try {
            var report = JSON.readValue(content, OpsReport.class);
            if (valid(report) && digest(report).equals(sha256)) return new Document(report, sha256);
        } catch (IOException | RuntimeException ignored) {
            // Do not expose parser context, which could include untrusted data.
        }
        throw new IllegalStateException("Stored report failed validation");
    }

    public static Inspection inspect(byte[] file) {
        if (file == null || file.length == 0 || file.length > LIMIT)
            return invalid("请选择非空、大小不超过 1 MiB 的 JSON 文件");
        try {
            var tree = JSON.readTree(file);
            var version = tree.path("report").path("schemaVersion");
            if (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() != VERSION)
                return invalid("报告版本缺失或不支持，当前支持版本 1");
            Document doc = JSON.treeToValue(tree, Document.class);
            // Reject missing fields, ambiguous types, injected properties and silent coercions.
            if (!tree.equals(JSON.readTree(bytes(doc))) || !valid(doc.report())) return invalid("报告结构或关键字段不符合要求");
            if (!digest(doc.report()).equals(doc.sha256())) return invalid("SHA-256 摘要不一致，报告内容可能已更改");
            return new Inspection(true, "结构、版本、关键字段和 SHA-256 摘要一致", doc);
        } catch (IOException | RuntimeException ignored) {
            return invalid("无法解析报告，请检查 JSON 格式、字段及数据范围");
        }
    }

    private static Inspection invalid(String message) { return new Inspection(false, message, null); }
    private static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("Invalid report");
    }
    private static boolean text(String s) { return s != null && !s.isBlank(); }
    private static boolean percent(double n) { return n >= 0 && n <= 100; }
    private static boolean valid(OpsReport r) {
        if (r == null || r.schemaVersion() != VERSION || r.type() == null || r.generatedAt() <= 0
                || r.generatedAt() > 253402300799999L || !text(r.instance())
                || !r.instance().matches("[a-zA-Z0-9_.-]{1,80}") || !r.type().label.equals(r.title())
                || (r.monitor() != null) != (r.type() == Kind.MONITOR)
                || (r.performance() != null) != (r.type() == Kind.PERFORMANCE)
                || (r.diagnosis() != null) != (r.type() == Kind.DIAGNOSIS)) return false;
        return switch (r.type()) {
            case MONITOR -> monitor(r.monitor(), r.generatedAt());
            case PERFORMANCE -> performance(r.performance(), r.generatedAt());
            case DIAGNOSIS -> diagnosis(r.diagnosis(), r.generatedAt());
        };
    }

    private static boolean monitor(Monitor m, long at) {
        return m.sampledAt() > 0 && m.sampledAt() <= at && m.diskAt() >= 0 && m.databaseAt() >= 0
                && text(m.osName()) && text(m.javaVersion()) && m.processors() > 0 && m.uptimeMillis() >= 0
                && m.metrics().keySet().containsAll(Set.of("threads","heapUsed","nonHeapUsed"))
                && METRICS.containsAll(m.metrics().keySet())
                && m.metrics().entrySet().stream().allMatch(e -> Double.isFinite(e.getValue()) && e.getValue() >= 0
                    && (!Set.of("cpu","memory","disk","processCpu","heap","redisHitRate").contains(e.getKey())
                        || percent(e.getValue())))
                && m.unavailable() != null && m.unavailable().stream().allMatch(OpsReportCodec::text)
                && m.disks().stream().allMatch(d -> text(d.volume()) && d.total() >= d.usable() && d.usable() >= 0)
                && m.pools().stream().allMatch(p -> text(p.type()) && p.active() >= 0 && p.waiting() >= 0)
                && m.services().stream().allMatch(s -> text(s.key()) && text(s.name())
                    && Set.of("UP","DOWN","UNKNOWN","NOT_CONFIGURED").contains(s.status()));
    }

    private static boolean stats(ApiWindow.Summary s) {
        long errors = s.systemErrors() + s.businessErrors() + s.denied();
        return s.requests() >= 0 && s.systemErrors() >= 0 && s.businessErrors() >= 0 && s.denied() >= 0
                && s.slowRequests() >= 0 && s.slowRequests() <= s.requests() && errors >= 0 && errors <= s.requests()
                && s.p50() >= 0 && s.p50() <= s.p95() && s.p95() <= s.p99() && s.p99() <= s.maxMs()
                && percent(s.errorRate()) && Math.abs(s.errorRate() - errors * 100.0 / Math.max(1, s.requests())) < 1e-7
                && Double.isFinite(s.avgMs()) && s.avgMs() >= 0 && s.sqlCount() >= 0 && s.sqlErrors() >= 0;
    }

    private static boolean performance(Performance p, long at) {
        if (!RANGES.containsKey(p.range()) || p.from() <= 0 || p.to() < p.from() || p.to() > at
                || p.from() != (p.to()/60000 - RANGES.get(p.range()) + 1) * 60000
                || p.slowMs() < 1 || !stats(p.summary()) || p.ranking().size() > 20 || p.minutes().size() > 360
                || p.resources().size() > 360 || p.benchmark().isEmpty() || p.benchmark().size() > 20) return false;
        long last = 0, count = 0, slow = 0, errors = 0;
        for (var row : p.minutes()) {
            if (row.at() <= last || row.at() < p.from() || row.at() > p.to() || row.requests() <= 0
                    || row.slowRequests() < 0 || row.errors() < 0 || row.p95() < 0
                    || row.errors() > row.requests() || row.slowRequests() > row.requests()) return false;
            last = row.at();
            count = Math.addExact(count, row.requests());
            slow = Math.addExact(slow, row.slowRequests());
            errors = Math.addExact(errors, row.errors());
        }
        var total = p.summary();
        return count == total.requests() && slow == total.slowRequests()
                && errors == total.systemErrors() + total.businessErrors() + total.denied()
                && p.ranking().stream().allMatch(r -> text(r.method()) && OpsLogEntry.safeRoute(r.route()) != null
                    && stats(r.stats()) && r.stats().requests() <= total.requests())
                && p.resources().stream().allMatch(r -> r.at() >= p.from() && r.at() <= p.to() && r.samples() > 0)
                && p.benchmark().stream().allMatch(b -> b.users() > 0 && text(b.date()) && b.seconds() > 0
                    && b.rounds() > 0 && b.before().n() > 0 && b.after().n() > 0);
    }

    private static boolean diagnosis(Diagnosis d, long at) {
        var a = d.alert();
        var ai = d.analysis();
        if (d.diagnosisId() <= 0 || d.diagnosedAt() <= 0 || d.diagnosedAt() > at || !text(d.summary())
                || !text(d.verification()) || a.id() <= 0 || !text(a.name()) || !text(a.metric()) || !text(a.subject())
                || a.state() == null || a.startedAt() <= 0 || a.lastSeenAt() < a.startedAt() || a.occurrences() < 1
                || a.traceId() == null || !a.traceId().matches("[0-9a-f]{32}") || a.steps().isEmpty()
                || a.required() < 1 || a.healthy() < 0 || a.healthy() > a.required()
                || (a.recoveredAt() != null) != (a.state() == AlertLifecycle.State.RECOVERED)
                || a.recoveredAt() != null && (a.recoveredAt() < a.lastSeenAt() || a.healthy() != a.required())
                || !Set.of("AI","MODEL_UNAVAILABLE","INVALID_OUTPUT","NO_EVIDENCE").contains(ai.status())
                || "AI".equals(ai.status()) != (text(ai.model()) && ai.outputTokens() > 0)
                || d.logs().size() > 50 || d.facts().isEmpty() || d.facts().size() > 32) return false;
        Set<String> refs = new HashSet<>();
        for (var f : d.facts()) {
            if (!text(f.label()) || !text(f.text()) || !f.ref().matches("E[1-9][0-9]?") || !refs.add(f.ref())) return false;
        }
        return d.facts().stream().anyMatch(f -> "getAlertDetail".equals(f.tool()) && String.valueOf(a.id()).equals(f.key()))
                && ai.checks().stream().allMatch(c -> refs.contains(c.ref()) && text(c.possibility()) && text(c.action()))
                && d.logs().stream().allMatch(log -> log.at() > 0 && text(log.message()) && text(log.level()));
    }
}
