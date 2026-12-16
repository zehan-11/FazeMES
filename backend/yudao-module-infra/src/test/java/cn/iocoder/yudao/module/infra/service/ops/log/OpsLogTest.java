package cn.iocoder.yudao.module.infra.service.ops.log;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.web.core.util.WebFrameworkUtils;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OpsLogTest {
    private static final String TRACE = "a".repeat(32);

    private OpsLogEntry entry(long time, String instance) {
        return new OpsLogEntry(time, "error", "WARN", instance, "ops.error", "请求异常",
                TRACE, "GET", "/admin-api/infra/ops/history", "OpsController#series", 200, 400, 17L,
                "ServiceException", "ServiceException", List.of("OpsController.series:31"), null, null, null);
    }

    @Test
    void logSearchHonorsFiltersAndDoesNotReadOtherFiles(@TempDir Path root) throws Exception {
        var json = new ObjectMapper();
        var search = new OpsLogSearch(root.toString(), "node");
        var active = json.writeValueAsString(entry(101, "node"));
        Files.writeString(root.resolve("error.log"), active + "\n" + json.writeValueAsString(entry(100, "other"))
                + "\nmalformed\n");
        Files.writeString(root.resolve("server.log"), active);
        Path archive = Files.createDirectory(root.resolve("archive"));
        Files.writeString(archive.resolve("error-2026-01-01-1.log"), json.writeValueAsString(entry(99, "node")));
        Files.writeString(archive.resolve("error-unknown.log"), active);

        var q = new OpsLogSearch.Query("error", "WARN", "node", "/ops/history", "ServiceException", TRACE,
                "all", null, 99L, 101L, 1, 1);
        var page = search.search(q, false);
        assertEquals(2, page.total());
        assertEquals(1, page.skipped());
        assertEquals(101L, page.rows().get(0).entry().time());
        assertEquals(2, search.search(q, true).rows().size());
        var stored = search.search(new OpsLogSearch.Query(null, null, null, null, null, null,
                "archive", null, null, null, 1, 5), false);
        assertEquals(1, stored.total());
        assertEquals(99, stored.rows().get(0).entry().time());
    }

    @Test
    void tracePrefilterCannotMistakeAnotherFieldForTheRequestId(@TempDir Path root) throws Exception {
        String original = new ObjectMapper().writeValueAsString(entry(1, "node"));
        String collision = original.replace(TRACE, "b".repeat(32)).replace("ops.error", TRACE);
        Files.writeString(root.resolve("error.log"), original + "\n" + collision + "\n"
                + original.replace(TRACE, "c".repeat(32)) + "\n");
        var result = new OpsLogSearch(root.toString(), "node").search(new OpsLogSearch.Query(
                null, null, null, null, null, TRACE, "all", null, null, null, 1, 10), false);
        assertEquals(1, result.total());
        assertEquals(TRACE, result.rows().get(0).entry().traceId());
        assertFalse(result.partial());
    }

    @Test
    void rejectsInvalidFileAndPagination(@TempDir Path root) {
        var search = new OpsLogSearch(root.toString(), "node");
        assertThrows(ServiceException.class, () -> search.search(new OpsLogSearch.Query(
                null, null, null, null, null, null, "archive", "../server.log", null, null, 1, 20), false));
        assertThrows(ServiceException.class, () -> search.search(new OpsLogSearch.Query(
                null, null, null, null, null, null, "all", null, null, null, Integer.MAX_VALUE, 100), false));
    }

    @Test
    void keepsRootTypeButNeverExceptionMessageOrUnsafeArchiveValues() {
        var error = new IllegalStateException("outer", new IllegalArgumentException("sensitive-marker"));
        assertEquals("java.lang.IllegalArgumentException", OpsLogEntry.rootType(error));
        assertFalse(OpsLogEntry.frames(error).isEmpty());
        var record = new OpsLogEntry(1, "error", "ERROR", "node", "ops.error", error.toString(), TRACE,
                "GET", "/endpoint?key=sensitive-marker", null, 500, 500, 12L, error.getClass().getName(),
                OpsLogEntry.rootType(error), List.of("bad\nsensitive-marker"), null, null, null);
        assertFalse(record.toString().contains("sensitive-marker"));
        assertNull(record.route());
        assertTrue(record.stack().isEmpty());
    }

    @Test
    void usesFreshRequestIdsAndRestoresCallerContextOnFailure() throws Exception {
        var filter = new OpsRequestLog(1, 1000, org.mockito.Mockito.mock(
                cn.iocoder.yudao.module.infra.service.ops.performance.OpsPerformance.class));
        var response = new MockHttpServletResponse();
        var request = new MockHttpServletRequest();
        request.setServletPath("/admin-api/infra/ops/history");
        request.setMethod("GET");
        TenantContextHolder.setTenantId(1L);
        MDC.put("traceId", "previous");
        try {
            filter.doFilter(request, response, (req, res) -> {
                assertEquals(response.getHeader("X-Trace-Id"), MDC.get("traceId"));
                WebFrameworkUtils.setCommonResult(req, CommonResult.success(true));
            });
            assertEquals("previous", MDC.get("traceId"));
            var second = new MockHttpServletResponse();
            assertThrows(IllegalStateException.class, () -> filter.doFilter(request, second, (req, res) -> {
                throw new IllegalStateException("test");
            }));
            assertNotEquals(response.getHeader("X-Trace-Id"), second.getHeader("X-Trace-Id"));
            assertEquals("previous", MDC.get("traceId"));
            assertNull(MDC.get("ops.method"));
        } finally {
            MDC.clear();
            TenantContextHolder.clear();
        }
    }
}
