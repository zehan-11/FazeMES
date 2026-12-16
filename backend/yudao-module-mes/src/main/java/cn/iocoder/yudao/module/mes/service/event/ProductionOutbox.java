package cn.iocoder.yudao.module.mes.service.event;

import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.mes.dal.dataobject.pro.feedback.MesProFeedbackDO;
import cn.iocoder.yudao.module.mes.dal.dataobject.pro.workorder.MesProWorkOrderDO;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Written in the same transaction as inventory and production. No broker I/O here. */
@Component
@ConditionalOnProperty(name = "fazemes.events.enabled", havingValue = "true")
@Transactional(propagation = Propagation.MANDATORY)
public class ProductionOutbox {
    private final JdbcTemplate jdbc;

    public ProductionOutbox(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void completed(MesProFeedbackDO row) {
        long tenant = TenantContextHolder.getRequiredTenantId();
        jdbc.update("""
                INSERT INTO mes_pro_event(event_id,tenant_id,event_type,work_order_id,source_code,
                    quantity,qualified,rejected) VALUES (?,?,'FEEDBACK_FINISHED',?,?,?,?,?)
                """, tenant + ":feedback:" + row.getId(), tenant, row.getWorkOrderId(), row.getCode(),
                row.getFeedbackQuantity(), row.getQualifiedQuantity(), row.getUnqualifiedQuantity());
    }

    public void finished(MesProWorkOrderDO order) {
        long tenant = TenantContextHolder.getRequiredTenantId();
        jdbc.update("""
                INSERT INTO mes_pro_event(event_id,tenant_id,event_type,work_order_id,source_code)
                    VALUES (?,?,'WORKORDER_FINISHED',?,?)
                """, tenant + ":order:" + order.getId(), tenant, order.getId(), order.getCode());
    }
}
