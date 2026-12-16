package cn.iocoder.yudao.module.mes.service.ops;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.BAD_REQUEST;
import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.TOO_MANY_REQUESTS;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.mes.service.ops.OpsEvidence.Snapshot;
import static cn.iocoder.yudao.module.mes.service.ops.OpsReasoner.Analysis;

@Service
@ConditionalOnProperty(name = "fazemes.ops.enabled", havingValue = "true")
public class OpsAssistant {
    private final OpsEvidence evidence;
    private final OpsReasoner model;
    private final JdbcTemplate jdbc;
    private final String instance;
    private final long tenant;
    private final Semaphore inference = new Semaphore(1);
    private final Cache<Long, AtomicInteger> requests = CacheBuilder.newBuilder()
            .maximumSize(2048).expireAfterWrite(Duration.ofMinutes(1)).build();

    public OpsAssistant(OpsEvidence evidence, OpsReasoner model, JdbcTemplate jdbc,
                        @Value("${fazemes.ops.instance-id}") String instance,
                        @Value("${fazemes.ops.tenant-id:1}") long tenant) {
        this.evidence = evidence;
        this.model = model;
        this.jdbc = jdbc;
        this.instance = instance;
        this.tenant = tenant;
    }

    public record Answer(long id, Snapshot evidence, Analysis result) {}
    public record Entry(long id, String title, String status, long at) {}

    static boolean permit(Cache<Long, AtomicInteger> quota, long user) {
        // Guava's asMap().computeIfAbsent rewrites existing entries, extending expireAfterWrite on every hit.
        var fresh = new AtomicInteger();
        var existing = quota.asMap().putIfAbsent(user, fresh);
        return (existing == null ? fresh : existing).incrementAndGet() <= 20;
    }

    public Answer ask(OpsQuestion input, long user) {
        if (!permit(requests, user)) throw exception(TOO_MANY_REQUESTS);
        var previous = input.followUpTo() == null ? null : detail(input.followUpTo(), user).evidence().plan();
        var query = input.parse(previous);
        if (!inference.tryAcquire()) throw exception(TOO_MANY_REQUESTS);
        try {
            var snapshot = evidence.gather(query);
            var answer = model.analyze(snapshot);
            String request = UUID.randomUUID().toString();
            jdbc.update("""
                    INSERT INTO infra_ops_diagnosis (tenant_id,alert_id,request_id,status,evidence,result,creator)
                    VALUES (?,?,?,?,?,?,?)
                    """, tenant, snapshot.plan().incident(), request, answer.status(), JsonUtils.toJsonString(snapshot),
                    JsonUtils.toJsonString(answer), Long.toString(user));
            Long id = jdbc.queryForObject("SELECT id FROM infra_ops_diagnosis WHERE tenant_id=? AND request_id=?",
                    Long.class, tenant, request);
            return new Answer(id, snapshot, answer);
        } finally {
            inference.release();
        }
    }

    private static final String SCOPE = """
            FROM infra_ops_diagnosis WHERE tenant_id=? AND creator=? AND evidence->>'$.instance'=?
            """;

    public List<Entry> recent(long user) {
        return jdbc.query("SELECT id,evidence->>'$.title',status,create_time " + SCOPE + " ORDER BY id DESC LIMIT 20",
                (r, i) -> new Entry(r.getLong(1), r.getString(2), r.getString(3), r.getTimestamp(4).getTime()),
                tenant, Long.toString(user), instance);
    }

    public Answer detail(long id, long user) {
        var rows = jdbc.query("SELECT id,evidence,result " + SCOPE + " AND id=?", (r, i) -> new Answer(
                r.getLong(1), JsonUtils.parseObject(r.getString(2), Snapshot.class),
                JsonUtils.parseObject(r.getString(3), Analysis.class)), tenant, Long.toString(user), instance, id);
        if (rows.isEmpty()) throw exception(BAD_REQUEST);
        return rows.get(0);
    }
}
