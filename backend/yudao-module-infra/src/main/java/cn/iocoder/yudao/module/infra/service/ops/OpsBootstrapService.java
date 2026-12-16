package cn.iocoder.yudao.module.infra.service.ops;

import cn.iocoder.yudao.framework.security.core.service.SecurityFrameworkService;
import cn.iocoder.yudao.module.infra.controller.admin.ops.vo.OpsBootstrapRespVO;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "fazemes.ops.enabled", havingValue = "true")
public class OpsBootstrapService {

    private static final List<String> TABLES = List.of(
            "infra_ops_metric_snapshot", "infra_ops_database_snapshot", "infra_ops_service",
            "infra_ops_service_check", "infra_ops_api_statistics", "infra_ops_alert_rule",
            "infra_ops_alert_checkpoint", "infra_ops_alert_event", "infra_ops_diagnosis", "infra_ops_report");
    private static final List<String> PERMISSIONS = List.of(
            "infra:ops:monitor", "infra:ops:log", "infra:ops:performance", "infra:ops:alert",
            "infra:ops:rule", "infra:ops:agent", "infra:ops:report");

    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;
    private final SecurityFrameworkService security;

    @Value("${fazemes.ops.instance-id}")
    private String instanceId;

    public OpsBootstrapRespVO check() {
        List<String> permissions = PERMISSIONS.stream().filter(security::hasPermission).toList();
        boolean databaseAvailable = false;
        int readyTables = 0;
        try {
            List<String> found = jdbcTemplate.queryForList("""
                    SELECT table_name FROM information_schema.tables
                    WHERE table_schema = DATABASE() AND table_type = 'BASE TABLE'
                      AND LEFT(table_name, 10) = 'infra_ops_'
                    """, String.class);
            readyTables = (int) TABLES.stream().filter(found::contains).count();
            databaseAvailable = true;
        } catch (DataAccessException ignored) {
            // 单项检查失败仍返回其他结果，禁止将驱动异常、地址或凭据返回给前端。
        }
        boolean redisAvailable;
        try {
            String reply = redisTemplate.execute((RedisCallback<String>) connection -> connection.ping());
            redisAvailable = "PONG".equals(reply);
        } catch (DataAccessException ignored) {
            redisAvailable = false;
        }
        return new OpsBootstrapRespVO(instanceId, System.currentTimeMillis(), databaseAvailable,
                redisAvailable, readyTables, TABLES.size(), permissions);
    }
}
