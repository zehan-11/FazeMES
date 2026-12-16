package cn.iocoder.fazemes.statistics;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

import static cn.iocoder.fazemes.statistics.ProductionMessaging.*;

@Service
class Notifications {
    private final JdbcTemplate jdbc;
    private final BigDecimal threshold;

    Notifications(JdbcTemplate jdbc, @Value("${statistics.threshold:95}") BigDecimal threshold) {
        this.jdbc = jdbc;
        this.threshold = threshold;
        if (threshold.signum() < 0 || threshold.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new IllegalArgumentException("Expected percentage between 0 and 100");
        }
    }

    void accept(String id, String kind) {
        // Read only committed source data, never take tenant/quantities from a message.
        var row = jdbc.queryForMap("""
                SELECT tenant_id,work_order_id,event_type,source_code,quantity,
                       COALESCE(qualified,0) AS qualified,COALESCE(rejected,0) AS rejected
                FROM mes_pro_event WHERE event_id=?
                """, id);
        boolean order = "WORKORDER_FINISHED".equals(row.get("event_type"));
        if (order != ORDER.equals(kind)) throw new IllegalArgumentException("Unexpected event type");
        String code = (String) row.get("source_code");
        String message;
        if (order) {
            message = "工单 " + code + " 已完工";
        } else {
            var total = (BigDecimal) row.get("quantity");
            var passed = (BigDecimal) row.get("qualified");
            if (total.signum() <= 0) throw new IllegalArgumentException("Invalid quantity");
            if (QUALITY.equals(kind)) {
                if (passed.movePointRight(2).compareTo(total.multiply(threshold)) >= 0) return;
                var rate = passed.movePointRight(2).divide(total, 2, RoundingMode.HALF_UP);
                message = "报工 " + code + " 合格率 " + rate + "%，低于 " + threshold + "%，不合格数量 " + row.get("rejected");
            } else {
                message = "报工 " + code + " 已完成，报工数量 " + total + "，合格数量 " + passed;
            }
        }
        try {
            jdbc.update("""
                    INSERT INTO mes_pro_notification(event_id,kind,tenant_id,work_order_id,message)
                    VALUES (?,?,?,?,?)
                    """, id, kind, row.get("tenant_id"), row.get("work_order_id"), message);
            LoggerFactory.getLogger(getClass()).info("Consumed {} event={}", kind, id);
        } catch (DuplicateKeyException alreadyProcessed) {
            // Primary key (event_id, kind) makes redelivery harmless, even across instances.
        }
    }

    List<String> warnings(long tenant, long order) {
        return jdbc.queryForList("""
                SELECT message FROM mes_pro_notification WHERE tenant_id=? AND work_order_id=? AND kind=?
                ORDER BY created_at DESC,event_id DESC LIMIT 50
                """, String.class, tenant, order, QUALITY);
    }
}
