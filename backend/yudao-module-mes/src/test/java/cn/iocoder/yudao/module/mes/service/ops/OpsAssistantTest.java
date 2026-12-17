package cn.iocoder.yudao.module.mes.service.ops;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.mes.service.assistant.MesAssistantModelGateway;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.base.Ticker;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static cn.iocoder.yudao.module.mes.service.ops.OpsQuestion.Intent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OpsAssistantTest {
    private static OpsQuestion.Plan parse(String q) { return new OpsQuestion(q, null, null).parse(null); }

    @Test
    void routesQuestionsToBoundedTools() {
        assertEquals(STATUS, parse("目前系统运行情况怎么样？").intent());
        var perf = parse("最近半小时哪个接口最慢？");
        assertEquals(PERFORMANCE, perf.intent());
        assertEquals("30m", perf.range());
        assertEquals("errorRate", parse("最近哪个接口错误率最高").metric());
        assertEquals("requests", parse("最近哪个接口请求量最大").metric());
        assertEquals("gcTimeDelta", parse("近一小时 GC 耗时").metric());
        assertEquals(INCIDENT, parse("上一次接口错误率告警").intent());
        assertEquals("GET /admin-api/infra/ops/history", parse("GET /admin-api/infra/ops/history 性能如何").endpoint());
        assertEquals("disk", parse("昨天到现在 24 小时磁盘趋势").metric());
        assertEquals("poolUsage", parse("上一次数据库连接池告警解决了吗？").metric());
        assertEquals(RECOVERY, parse("上一次数据库连接池告警解决了吗？").intent());
        assertEquals(LOGS, parse("近15分钟异常日志").intent());
        assertEquals(LOGS, parse("追踪 9876d1234deadbeef012345678901234").intent());
        assertEquals("redisAny", parse("刚才 Redis 为什么连接失败？").target());
        assertEquals("demoRedis", parse("演练 Redis 正常吗").target());
        assertEquals("redis", parse("登录 Redis 正常吗").target());
    }

    @Test
    void followsPersistedContextButAllowsExplicitSubjectSwitch() {
        var incident = parse("诊断告警 #27").identified(27L, "service", "demoRedis");
        var follow = new OpsQuestion("它恢复了吗", null, 9L).parse(incident);
        assertEquals(27L, follow.incident());
        assertEquals(RECOVERY, follow.intent());
        assertNull(new OpsQuestion("内存趋势呢", null, 9L).parse(incident).incident());
        assertEquals("memory", new OpsQuestion("内存趋势呢", null, 9L).parse(incident).metric());
        assertEquals("cpu", new OpsQuestion("最近半小时呢", null, 3L).parse(parse("CPU 使用情况")).metric());
        assertEquals(3L, new OpsQuestion("告警 #3 恢复了吗", null, 8L).parse(incident).incident());
    }

    @Test
    void explicitLogCategoryAndReplicaDoNotInheritUnrelatedTargets() {
        var prior = parse("诊断告警 #27").identified(27L, "service", "demoRedis");
        var logs = new OpsQuestion("最近一小时告警日志", null, 9L).parse(prior);
        assertEquals(LOGS, logs.intent());
        assertNull(logs.incident());
        assertEquals("alert", logs.category());
        var trace = parse("追踪 9876d1234deadbeef012345678901234");
        assertNull(new OpsQuestion("最近一小时访问日志", null, 10L).parse(trace).trace());
        assertEquals("replica", parse("MySQL 从库状态如何").target());
    }

    @Test
    void rejectsSecretsConflictingIdsUnsupportedWindowsAndWrites() {
        assertThrows(ServiceException.class, () -> parse("token=sample"));
        assertThrows(ServiceException.class, () -> parse("最近72小时最慢接口"));
        assertThrows(ServiceException.class, () -> parse("x".repeat(281)));
        assertThrows(ServiceException.class, () -> new OpsQuestion("告警 #6", 8L, null).parse(null));
        assertEquals(HELP, parse("帮我重启 Redis").intent());
        assertEquals(HELP, parse("删除所有日志").intent());
    }

    private static final OpsEvidence.Fact FACT = new OpsEvidence.Fact("E1","getAlertDetail","检查失败","连接超时",1L,"alerts","8","15m");
    private static final List<OpsReasoner.Check> CHECKS = List.of(new OpsReasoner.Check("E1","A","B"),
            new OpsReasoner.Check("E1","C","D"));
    private static MesAssistantModelGateway.LocalDecision reply(String json) {
        return new MesAssistantModelGateway.LocalDecision("local", json, 102, 13);
    }

    @Test
    void refusesUnverifiedReferencesAndDropsUnsafeText() throws Exception {
        var allowed = Map.of("A-E1>B-E1", CHECKS);
        var json = new ObjectMapper();
        var response = reply("""
                {"order":"A-E1>B-E1","question":"是否删除所有记录？"}
                """);
        var result = OpsReasoner.validate(json, response, List.of(FACT), allowed);
        assertEquals("AI", result.status());
        assertNull(result.question());
        assertEquals(CHECKS, result.checks());
        assertThrows(IllegalArgumentException.class, () -> OpsReasoner.validate(json, response, List.of(), allowed));
        assertThrows(IllegalArgumentException.class, () -> OpsReasoner.validate(json, reply("""
                {"order":"A-E99>B-E1","question":"是否存在丢包？"}
                """), List.of(FACT), allowed));
    }

    @Test
    void missingEvidenceAndBrokenModelNeverCountAsAi() {
        var gateway = mock(MesAssistantModelGateway.class);
        var reasoner = new OpsReasoner(gateway, new ObjectMapper());
        var empty = new OpsEvidence.Snapshot("local", 0, parse("你好"), "title","unknown","INFO",
                null,"none",List.of(),List.of());
        assertEquals("NO_EVIDENCE", reasoner.analyze(empty).status());
        verifyNoInteractions(gateway);
        var real = new OpsEvidence.Snapshot("local", 0, parse("告警 #8"), "title","fault","WARN",
                null,"service",List.of("getAlertDetail"),List.of(FACT));
        when(gateway.diagnoseOps(anyList(), anyMap())).thenThrow(new IllegalStateException()).thenReturn(reply("not json"));
        assertEquals("MODEL_UNAVAILABLE", reasoner.analyze(real).status());
        assertEquals("INVALID_OUTPUT", reasoner.analyze(real).status());
    }

    @Test
    void quotaResetsAtFirstRequestPlusOneMinuteEvenAfterDenials() {
        var seconds = new AtomicInteger();
        var ticker = new Ticker() {
            public long read() { return Duration.ofSeconds(seconds.get()).toNanos(); }
        };
        Cache<Long, AtomicInteger> quota = CacheBuilder.newBuilder().ticker(ticker)
                .expireAfterWrite(Duration.ofMinutes(1)).build();
        for (int i=0; i<20; i++) {
            seconds.set(i);
            assertTrue(OpsAssistant.permit(quota, 7));
        }
        seconds.set(59);
        assertFalse(OpsAssistant.permit(quota, 7));
        seconds.set(60);
        assertTrue(OpsAssistant.permit(quota, 7));
    }

    @Test
    void perUserLimitProtectsInferenceBeforeAnyModelCall() {
        var model = mock(OpsReasoner.class);
        var agent = new OpsAssistant(mock(OpsEvidence.class), model, mock(JdbcTemplate.class), "local",1);
        for (int i=0; i<20; i++) assertEquals(400, assertThrows(ServiceException.class,
                () -> agent.ask(new OpsQuestion("", null, null), 7)).getCode());
        assertEquals(429, assertThrows(ServiceException.class, () -> agent.ask(new OpsQuestion("系统状态", null, null), 7)).getCode());
        assertEquals(400, assertThrows(ServiceException.class, () -> agent.ask(new OpsQuestion("", null, null), 8)).getCode());
        verifyNoInteractions(model);
    }
}
