package cn.iocoder.yudao.module.infra.service.ops.alert;

import cn.iocoder.yudao.module.infra.service.ops.performance.OpsPerformance;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Duration;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "fazemes.ops.enabled", havingValue = "true")
public class AlertWorker {
    private static final Logger LOG = LoggerFactory.getLogger("ops.alert");
    private final Cache<OpsAlerts.Notice, Boolean> sent = CacheBuilder.newBuilder()
            .maximumSize(2048).expireAfterWrite(Duration.ofMinutes(5)).build();
    private final ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
    private final AlertEngine engine;
    private final OpsPerformance performance;
    private boolean delayed;

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        scheduler.setThreadNamePrefix("ops-alert-");
        scheduler.setDaemon(true);
        scheduler.initialize();
        scheduler.scheduleWithFixedDelay(this::tick, Duration.ofSeconds(3));
    }

    @PreDestroy
    public void close() {
        scheduler.shutdown();
    }

    private void tick() {
        try {
            engine.tick(performance.committedBefore(System.currentTimeMillis()));
            if (delayed) LOG.info("告警计算恢复");
            delayed = false;
        } catch (RuntimeException failure) {
            if (!delayed) LOG.error("告警计算延迟", failure);
            delayed = true;
        }
    }

    // Publish only committed transitions. The unique key and checkpoint remain authoritative after a restart.
    @TransactionalEventListener
    public void notify(OpsAlerts.Notice notice) {
        if (sent.asMap().putIfAbsent(notice, true) != null) return;
        var previous = MDC.getCopyOfContextMap();
        try {
            MDC.clear();
            MDC.put("traceId", notice.trace());
            MDC.put("ops.handler", "OpsAlert#" + notice.metric() + ":" + notice.id());
            switch (notice.action()) {
                case "告警触发", "告警复发", "异常观察" -> LOG.warn(notice.action());
                default -> LOG.info(notice.action());
            }
        } finally {
            MDC.clear();
            if (previous != null) MDC.setContextMap(previous);
        }
    }
}
