package cn.iocoder.yudao.module.mes.service.event;

import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.mes.dal.dataobject.pro.feedback.MesProFeedbackDO;
import cn.iocoder.yudao.module.mes.dal.dataobject.pro.workorder.MesProWorkOrderDO;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProductionOutboxTest {
    @Test void businessRollbackLeavesNoEvent() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        var jdbc = new JdbcTemplate(ds);
        jdbc.execute("""
            CREATE TABLE mes_pro_event(event_id VARCHAR(100) PRIMARY KEY,tenant_id BIGINT,event_type VARCHAR(32),
            work_order_id BIGINT,source_code VARCHAR(128),quantity DECIMAL,qualified DECIMAL,rejected DECIMAL)
            """);
        var outbox = new ProductionOutbox(jdbc);
        TenantContextHolder.setTenantId(1L);
        try {
            var feedback = new MesProFeedbackDO().setId(8L).setWorkOrderId(9L);
            tx.executeWithoutResult(status -> {
                outbox.completed(feedback);
                status.setRollbackOnly();
            });
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM mes_pro_event", Integer.class));
            tx.executeWithoutResult(status -> {
                outbox.completed(feedback);
                outbox.finished(new MesProWorkOrderDO().setId(9L));
            });
            assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM mes_pro_event WHERE tenant_id=1", Integer.class));
        } finally {
            TenantContextHolder.clear();
        }
    }
}
