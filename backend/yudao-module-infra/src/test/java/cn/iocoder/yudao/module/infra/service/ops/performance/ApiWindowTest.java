package cn.iocoder.yudao.module.infra.service.ops.performance;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

import java.util.LinkedHashMap;
import java.util.List;

import static cn.iocoder.yudao.module.infra.service.ops.performance.ApiWindow.Outcome.*;
import static cn.iocoder.yudao.module.infra.service.ops.performance.ApiWindow.outcome;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ApiWindowTest {
    @Test
    void classifiesBusinessAndHttpResultsWithoutDoubleCounting() {
        assertEquals(OK, outcome(200, 0, false));
        assertEquals(BUSINESS, outcome(200, 1047100003, true));
        assertEquals(BUSINESS, outcome(400, 400, true));
        assertEquals(DENIED, outcome(200, 403, true));
        assertEquals(DENIED, outcome(401, null, false));
        assertEquals(SYSTEM, outcome(503, 403, false));
        assertEquals(SYSTEM, outcome(200, 500, true));
        assertEquals(SYSTEM, outcome(200, null, true));
    }

    @Test
    void mergesDistributionBeforeComputingNearestRanks() {
        var left = new ApiWindow();
        var right = new ApiWindow();
        var sql = new OpsPerformance.Sql();
        sql.count = 2;
        sql.nanos = 1_200_000;
        for (int i = 1; i <= 100; i++)
            (i < 95 ? left : right).record(i, i >= 95, i > 96 ? BUSINESS : OK, sql, "t" + i);
        left.merge(right);
        var stats = left.summary(20_000);
        assertEquals(50, stats.p50());
        assertEquals(95, stats.p95());
        assertEquals(99, stats.p99());
        assertEquals("t100", stats.worstTrace());
        assertEquals(6, stats.slowRequests());
        assertEquals(5.0, stats.qps());
        assertEquals(4.0, stats.errorRate());
        assertEquals(50.5, stats.avgMs());
        assertEquals(200, stats.sqlCount());
        assertEquals(120, stats.sqlMs());
    }

    @Test
    void failedFlushRetainsOneCopyAndClearsThreadAttribution() {
        var store = mock(ApiStatisticsStore.class);
        when(store.read(anyLong(), anyLong())).thenAnswer(i -> new LinkedHashMap<>());
        when(store.resources(anyLong(), anyLong())).thenReturn(List.of());
        doThrow(new IllegalStateException("test database unavailable")).doNothing().when(store).save(anyMap());
        var registry = new SimpleMeterRegistry();
        var factory = new DefaultListableBeanFactory();
        factory.registerSingleton("testMeters", registry);
        var service = new OpsPerformance(store, factory.getBeanProvider(io.micrometer.core.instrument.MeterRegistry.class),
                "ops-test", 1000, false);
        service.begin();
        service.executeAfter("never stored", 12000, new IllegalStateException());
        service.finish("GET", "/orders/{id}", 200, 500, true, 1000, "a".repeat(32));
        service.clear();
        service.executeAfter("background", 5, null);
        service.begin();
        assertEquals(0, service.finish("GET", "/invalid?user=42", 200, 0, false, 2, "b".repeat(32)).count());
        service.clear();
        service.flush();
        var view = service.view("15m", "GET", "/orders/{id}");
        assertTrue(view.delayed());
        assertEquals(1, view.summary().requests());
        assertEquals(1, view.summary().sqlErrors());
        assertEquals(1, view.summary().slowRequests());
        assertEquals(2, view.ranking().size());
        assertFalse(view.toString().contains("user=42"));
        assertEquals(1, registry.get("fazemes.ops.http").tag("outcome", "SYSTEM").timer().count());
        service.flush();
        assertFalse(service.view("1h", null, null).delayed());
        verify(store, times(2)).save(anyMap());
    }
}
