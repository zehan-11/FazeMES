package cn.iocoder.yudao.module.mes.service.ops.report;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.security.core.service.SecurityFrameworkService;
import cn.iocoder.yudao.module.infra.service.ops.OpsMonitor;
import cn.iocoder.yudao.module.infra.service.ops.alert.OpsAlerts;
import cn.iocoder.yudao.module.infra.service.ops.log.OpsLogSearch;
import cn.iocoder.yudao.module.infra.service.ops.performance.OpsPerformance;
import cn.iocoder.yudao.module.mes.service.ops.OpsAssistant;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.module.mes.service.ops.report.OpsReport.*;
import static cn.iocoder.yudao.module.mes.service.ops.report.OpsReportCodec.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OpsReportCodecTest {
    private static OpsReport snapshot() {
        return new OpsReport(1, Kind.MONITOR, "lab", 100, "监控快照",
                new Monitor(96, 88, 90, "Windows", 8, "21", 60000, 2048, 9, 44,
                        Map.of("cpu", 35.12345, "threads", 16.0, "heapUsed", 1024.0, "nonHeapUsed", 333.0),
                        List.of(), List.of(new Disk("C:", 2000, 890)), List.of(),
                        List.of(new ServiceState("redis", "Redis", "UP", 92L, 1, "OK"))), null, null);
    }
    private static String file() { return new String(bytes(seal(snapshot())), StandardCharsets.UTF_8); }
    private static void reject(String input) {
        var result = inspect(input.getBytes(StandardCharsets.UTF_8));
        assertFalse(result.valid());
        assertNull(result.document());
    }

    @Test
    void jacksonRoundTripIsIndependentOfWhitespaceAndObjectOrder() throws Exception {
        var doc = seal(snapshot());
        assertEquals(doc, inspect(bytes(doc)).document());
        var body = new String(bytes(doc.report()), StandardCharsets.UTF_8);
        var reordered = "{ \"sha256\":\"" + doc.sha256() + "\", \"report\":" + body + " }";
        var spaced = new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsBytes(new ObjectMapper().readTree(reordered));
        assertEquals(doc, inspect(spaced).document());
        assertEquals(doc, restore(body, doc.sha256()));
        assertEquals(64, doc.sha256().length());
    }

    @Test
    void archivePreservesLongDecimalAndUsesIdenticalApiAndFileFields() throws Exception {
        var original = snapshot();
        var m = original.monitor();
        var values = new java.util.HashMap<>(m.metrics());
        values.put("cpu", 0.36363636363636365);
        var exact = new Monitor(m.sampledAt(), m.diskAt(), m.databaseAt(), m.osName(), m.processors(),
                m.javaVersion(), m.uptimeMillis(), m.heapMax(), m.gcCount(), m.gcMillis(), values,
                m.unavailable(), m.disks(), m.pools(), m.services());
        var doc = seal(new OpsReport(1, Kind.MONITOR, "lab", 100, "监控快照", exact, null, null));
        var storage = new ObjectMapper().readTree(OpsReports.archive(doc.report()));
        assertTrue(storage.path("payload").isTextual());
        assertEquals(doc, restore(storage.path("payload").textValue(), doc.sha256()));
        assertArrayEquals(bytes(doc), new ObjectMapper().writeValueAsBytes(view(doc)));
    }

    @Test
    void changedValueMissingDigestOrDamagedStorageCannotBeDisplayed() {
        reject(file().replace("35.12345", "37.12345"));
        reject(file().replace("sha256", "signature"));
        reject(file().replace("lab", "another"));
        var report = new String(bytes(snapshot()), StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> restore(report, "0".repeat(64)));
        assertThrows(IllegalStateException.class, () -> restore("[]", "0".repeat(64)));
    }

    @Test
    void rejectsUnsupportedSchemaAndInvalidTypes() {
        reject(file().replace("\"schemaVersion\":1", "\"schemaVersion\":2"));
        reject(file().replace("\"processors\":8", "\"processors\":\"8\""));
        reject(file().replace("\"processors\":8", "\"processors\":null"));
        reject(file().replace("\"processors\":8", "\"processors\":8.1"));
        reject(file().replace("MONITOR", "DIAGNOSIS"));
        reject(file().replace("\"monitor\":", "\"fake\":"));
    }

    @Test
    void rejectsDuplicateKeysExtraDocumentsAndTypeHints() {
        reject(file().replace("\"processors\":8", "\"processors\":1,\"processors\":8"));
        reject(file() + "{}");
        reject("{\"@class\":\"type\"," + file().substring(1));
        reject("{[");
        reject("null");
    }

    @Test
    void boundsInputAndSuppressesParserDetails() {
        assertFalse(inspect(new byte[LIMIT + 1]).valid());
        assertFalse(inspect(new byte[0]).valid());
        reject("[".repeat(30) + "0" + "]".repeat(30));
        var invalid = inspect(("sensitive-marker" + "a".repeat(5000)).getBytes(StandardCharsets.UTF_8));
        assertFalse(invalid.valid());
        assertFalse(invalid.message().contains("sensitive-marker"));
    }

    @Test
    void rejectsInvalidSnapshotBeforeSigning() {
        var r = snapshot();
        assertThrows(IllegalArgumentException.class, () -> seal(new OpsReport(1, Kind.MONITOR, "lab", 50,
                r.title(), r.monitor(), null, null)));
        assertThrows(IllegalArgumentException.class, () -> seal(new OpsReport(1, Kind.PERFORMANCE, "lab", 100,
                "性能分析", r.monitor(), null, null)));
    }

    @Test
    void externalPreviewIsReadOnlyAndMoreSensitiveTypesNeedSourcePermissions() throws IOException {
        var db = mock(JdbcTemplate.class);
        var host = mock(OpsMonitor.class);
        var perf = mock(OpsPerformance.class);
        var assistant = mock(OpsAssistant.class);
        var alerts = mock(OpsAlerts.class);
        var logs = mock(OpsLogSearch.class);
        var security = mock(SecurityFrameworkService.class);
        var reports = new OpsReports(db, host, perf, assistant, alerts, logs, security, "other", 7);
        assertTrue(reports.inspect(bytes(seal(snapshot()))).valid());
        assertEquals(403, assertThrows(ServiceException.class, () -> reports.page("PERFORMANCE", 1, 7)).getCode());
        when(security.hasPermission("infra:ops:performance")).thenReturn(true);
        assertEquals(403, assertThrows(ServiceException.class, () -> reports.sources(7)).getCode());
        assertEquals(400, assertThrows(ServiceException.class, () ->
                reports.create(new OpsReports.Create("MONITOR", "1h", null), 7)).getCode());
        verifyNoInteractions(db, host, perf, assistant, alerts, logs);
    }
}
