package cn.iocoder.yudao.module.infra.service.ops.alert;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.module.infra.service.ops.alert.AlertLifecycle.*;
import static org.junit.jupiter.api.Assertions.*;

class AlertLifecycleTest {
    private static final Rule SERVICE = new Rule(1, "服务不可用", "service", "CRITICAL",
            new Policy(0, 0, 3, 3, 0), 0);
    private static final Rule API = new Rule(2, "慢接口", "p95", "WARN", new Policy(2000, 0, 2, 2, 20), 0);

    private static Result next(Rule rule, long at, double value, int requests, Result old) {
        var sample = new Reading(at, value, null, requests, 0, null);
        return evaluate(rule, "key", "demoRedis", sample, old == null ? null : old.pending(),
                old == null ? null : old.event());
    }

    private static Result down() {
        var a = next(SERVICE, 1000, 1, 0, null);
        var b = next(SERVICE, 6000, 1, 0, a);
        return next(SERVICE, 11000, 1, 0, b);
    }

    @Test
    void repeatedReadsDoNotCountAndGapsBreakContinuity() {
        var a = next(SERVICE, 1000, 1, 0, null);
        assertEquals("异常观察", a.action());
        assertEquals(a.pending(), next(SERVICE, 1000, 1, 0, a).pending());
        assertEquals(1, next(SERVICE, 12000, 1, 0, a).pending().count());
        assertNull(next(SERVICE, 6000, 0, 0, a).pending());
    }

    @Test
    void acknowledgementSurvivesRelapseAndCannotResolveAnIncident() {
        var active = down();
        assertEquals(3, active.event().occurrences());
        assertEquals(1000, active.event().startedAt());
        assertEquals("告警触发", active.action());
        var same = next(SERVICE, 16000, 1, 0, active);
        assertNull(same.action());
        assertEquals(4, same.event().occurrences());
        var one = next(SERVICE, 21000, 0, 0, same);
        var ack = one.event().acknowledge(9, 21500);
        assertSame(ack, ack.acknowledge(10, 22000));
        assertEquals(State.RECOVERING, ack.state());
        var relapse = next(SERVICE, 26000, 1, 0, new Result(null, ack, null));
        assertEquals(State.ACKNOWLEDGED, relapse.event().state());
        assertEquals(9L, relapse.event().acknowledgedBy());
        var r1 = next(SERVICE, 31000, 0, 0, relapse);
        var r2 = next(SERVICE, 41000, 0, 0, r1);
        var r3 = next(SERVICE, 46000, 0, 0, r2);
        assertNull(r3.event().recoveredAt());
        var done = next(SERVICE, 51000, 0, 0, r3).event();
        assertEquals(State.RECOVERED, done.state());
        assertEquals(51000L, done.recoveredAt());
        assertEquals(26000L, done.lastSeenAt());
        assertEquals(5, done.occurrences());
        assertEquals(List.of("异常观察", "告警触发", "恢复观察", "告警确认", "告警复发", "恢复观察", "恢复观察", "告警恢复"),
                done.evidence().steps().stream().map(Step::action).toList());
        assertEquals(active.event().evidence().traceId(), done.evidence().traceId());
        assertNotEquals(done.evidence().traceId(), down().event().evidence().traceId());
    }

    @Test
    void elapsedTimeIsMeasuredAndThresholdIsStrict() {
        var cpu = new Rule(3, "CPU", "cpu", "WARN", new Policy(85, 60, 1, 3, 0), 0);
        assertNull(next(cpu, 0, 85, 0, null).event());
        Result data = null;
        for (long at = 0; at < 60000; at += 5000) {
            data = next(cpu, at, 86, 0, data);
            assertNull(data.event());
        }
        assertEquals(13, next(cpu, 60000, 86, 0, data).event().occurrences());
    }

    @Test
    void insufficientTrafficCannotOpenOrRecover() {
        assertNull(next(API, 60000, 3500, 19, null).pending());
        var first = next(API, 60000, 3500, 20, null);
        assertNull(next(API, 180000, 4000, 21, first).event());
        var alert = next(API, 120000, 4000, 21, first);
        assertEquals(State.OPEN, alert.event().state());
        assertNull(next(API, 180000, 50, 19, alert).event());
        assertEquals(State.RECOVERING, next(API, 240000, 50, 21, alert).event().state());
    }

    @Test
    void progressAndEvidenceRoundTripWithNoChange() {
        var progress = new AlertEngine.Progress(Map.of("service:1", 6000L),
                Map.of("a", next(SERVICE, 1000, 1, 0, null).pending()));
        assertEquals(progress, JsonUtils.parseObject(JsonUtils.toJsonString(progress), AlertEngine.Progress.class));
        var evidence = down().event().evidence();
        assertEquals(evidence, JsonUtils.parseObject(JsonUtils.toJsonString(evidence), Evidence.class));
        var empty = new AlertEngine.Progress(new HashMap<>(), new HashMap<>());
        assertEquals(empty, JsonUtils.parseObject(JsonUtils.toJsonString(empty), AlertEngine.Progress.class));
    }

    @Test
    void policyBoundaries() {
        assertTrue(API.policy().valid("p95"));
        assertTrue(SERVICE.policy().valid("service"));
        assertFalse(new Policy(10, 0, 3, 1, 0).valid("cpu"));
        assertFalse(new Policy(1, 0, 3, 2, 0).valid("service"));
        assertFalse(new Policy(5, 0, 1, 2, 0).valid("errorRate"));
        assertFalse(new Policy(Double.NaN, 0, 1, 2, 20).valid("errorRate"));
    }
}
