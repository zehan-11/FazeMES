package cn.iocoder.fazemes.statistics;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.List;
import java.util.concurrent.TimeUnit;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "fazemes.events.enabled", havingValue = "true")
class ProductionMessaging {
    static final String ACTIVITY = "mes.production.activity";
    static final String QUALITY = "mes.quality.warning";
    static final String ORDER = "mes.workorder.finished";
    static final String FAILED = "mes.dead.letter";
    private static final Logger log = LoggerFactory.getLogger(ProductionMessaging.class);

    private final JdbcTemplate jdbc;
    private final RabbitTemplate rabbit;
    private final Notifications notices;

    ProductionMessaging(JdbcTemplate jdbc, RabbitTemplate rabbit, Notifications notices) {
        this.jdbc = jdbc;
        this.rabbit = rabbit;
        this.notices = notices;
    }

    @Bean
    Declarables queues() {
        return new Declarables(queue(ACTIVITY), queue(QUALITY), queue(ORDER), new Queue(FAILED, true));
    }

    private Queue queue(String name) {
        return QueueBuilder.durable(name).deadLetterExchange("").deadLetterRoutingKey(FAILED).build();
    }

    // Claim briefly without holding a database transaction across broker I/O.
    @Scheduled(fixedDelayString = "${statistics.poll-ms:1500}")
    void publish() {
        var pending = jdbc.queryForList("""
                SELECT event_id,event_type FROM mes_pro_event
                WHERE sent_at IS NULL AND next_attempt<=CURRENT_TIMESTAMP(3)
                ORDER BY next_attempt LIMIT 50
                """);
        for (var row : pending) {
            String id = (String) row.get("event_id");
            if (jdbc.update("""
                    UPDATE mes_pro_event SET attempts=attempts+1,
                        next_attempt=DATE_ADD(CURRENT_TIMESTAMP(3), INTERVAL 30 SECOND)
                    WHERE event_id=? AND sent_at IS NULL AND next_attempt<=CURRENT_TIMESTAMP(3)
                    """, id) != 1) continue;
            try {
                var destinations = "FEEDBACK_FINISHED".equals(row.get("event_type"))
                        ? List.of(ACTIVITY, QUALITY) : List.of(ORDER);
                for (String queue : destinations) {
                    var confirm = new CorrelationData();
                    rabbit.convertAndSend("", queue, id, confirm);
                    if (!confirm.getFuture().get(4, TimeUnit.SECONDS).isAck() || confirm.getReturned() != null) {
                        throw new IllegalStateException("Unconfirmed delivery");
                    }
                }
                jdbc.update("UPDATE mes_pro_event SET sent_at=CURRENT_TIMESTAMP(3) WHERE event_id=?", id);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception ex) {
                log.warn("Retry scheduled for event {} ({})", id, ex.getClass().getSimpleName());
                return;
            }
        }
    }

    @RabbitListener(queues = ACTIVITY, id = "activity")
    void activity(String id) { notices.accept(id, ACTIVITY); }

    @RabbitListener(queues = QUALITY, id = "quality", autoStartup = "${statistics.quality-enabled:true}")
    void quality(String id) { notices.accept(id, QUALITY); }

    @RabbitListener(queues = ORDER, id = "order")
    void order(String id) { notices.accept(id, ORDER); }
}
