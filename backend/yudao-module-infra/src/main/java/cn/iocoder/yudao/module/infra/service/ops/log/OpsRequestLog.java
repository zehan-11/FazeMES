package cn.iocoder.yudao.module.infra.service.ops.log;

import cn.iocoder.yudao.framework.common.enums.WebFilterOrderEnum;
import cn.iocoder.yudao.framework.common.util.monitor.TracerUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.web.core.util.WebFrameworkUtils;
import cn.iocoder.yudao.module.infra.service.ops.performance.OpsPerformance;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/** Observe outcomes without wrapping, caching or reading request/response bodies. */
@Component
@Order(WebFilterOrderEnum.TENANT_CONTEXT_FILTER + 1)
@ConditionalOnProperty(name = "fazemes.ops.enabled", havingValue = "true")
public class OpsRequestLog extends OncePerRequestFilter implements WebMvcConfigurer {

    private static final String ERROR = OpsRequestLog.class.getName() + ".error";
    private static final Logger APPLICATION = LoggerFactory.getLogger("ops.application");
    private static final Logger ACCESS = LoggerFactory.getLogger("ops.access");
    private static final Logger ERRORS = LoggerFactory.getLogger("ops.error");
    private static final Logger SLOW = LoggerFactory.getLogger("ops.performance");
    private final long tenant;
    private final long slowMs;
    private final OpsPerformance performance;
    private volatile Set<String> registeredPaths = Set.of();

    public OpsRequestLog(@Value("${fazemes.ops.tenant-id:1}") long tenant,
                         @Value("${fazemes.ops.slow-ms:1000}") long slowMs, OpsPerformance performance) {
        this.tenant = tenant;
        this.performance = performance;
        this.slowMs = Math.max(1, slowMs);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void cacheStaticRoutes(ApplicationReadyEvent event) {
        // A security denial can precede MVC routing. Never fall back to arbitrary request URLs.
        registeredPaths = event.getApplicationContext().getBeansOfType(RequestMappingHandlerMapping.class)
                .values().stream().flatMap(mapping -> mapping.getHandlerMethods().keySet().stream())
                .flatMap(mapping -> mapping.getPatternValues().stream())
                .filter(path -> !path.contains("{") && !path.contains("*"))
                .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getServletPath();
        return !(path.startsWith("/admin-api/") || path.startsWith("/app-api/"))
                || !Objects.equals(TenantContextHolder.getTenantId(), tenant);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        Map<String, String> previous = MDC.getCopyOfContextMap();
        long start = System.nanoTime();
        String upstream = TracerUtils.getTraceId();
        String traceId = upstream.isBlank() ? UUID.randomUUID().toString().replace("-", "") : upstream;
        try {
            performance.begin();
            MDC.put("traceId", traceId);
            MDC.put("ops.method", req.getMethod());
            if (registeredPaths.contains(req.getServletPath())) MDC.put("ops.route", req.getServletPath());
            res.setHeader("X-Trace-Id", traceId);
            if (res.getHeader("trace-id") == null || res.getHeader("trace-id").isBlank()) {
                res.setHeader("trace-id", traceId);
            }
            try {
                chain.doFilter(req, res);
            } catch (IOException | ServletException | RuntimeException | Error failure) {
                req.setAttribute(ERROR, failure);
                throw failure;
            } finally {
                finish(req, res, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
            }
        } finally {
            performance.clear();
            if (previous == null) MDC.clear();
            else MDC.setContextMap(previous);
        }
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                if (MDC.get("ops.method") != null && handler instanceof HandlerMethod method) {
                    Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
                    if (pattern != null) MDC.put("ops.route", pattern.toString());
                    MDC.put("ops.handler", method.getBeanType().getSimpleName() + "#" + method.getMethod().getName());
                    APPLICATION.info("进入业务处理");
                }
                return true;
            }
        });
    }

    @Override
    public void extendHandlerExceptionResolvers(List<HandlerExceptionResolver> resolvers) {
        // The normal Spring advice turns many exceptions into HTTP 200 + a business code.
        resolvers.add(0, (request, response, handler, failure) -> {
            request.setAttribute(ERROR, failure);
            return null;
        });
    }

    private void finish(HttpServletRequest request, HttpServletResponse response, long duration) {
        Throwable failure = (Throwable) request.getAttribute(ERROR);
        var result = WebFrameworkUtils.getCommonResult(request);
        Integer code = result == null ? null : result.getCode();
        int status = response.getStatus();
        MDC.put("ops.status", Integer.toString(status));
        MDC.put("ops.ms", Long.toString(duration));
        if (code != null) MDC.put("ops.code", code.toString());
        try {
            var sql = performance.finish(request.getMethod(), MDC.get("ops.route"), status, code,
                    failure != null, duration, MDC.get("traceId"));
            if (sql != null) {
                MDC.put("ops.sqlCount", Long.toString(sql.count()));
                MDC.put("ops.sqlMicros", Long.toString(sql.micros()));
                MDC.put("ops.sqlErrors", Long.toString(sql.errors()));
            }
        } catch (RuntimeException metricsFailure) {
            APPLICATION.warn("Request observation failed", metricsFailure);
        }
        boolean serverError = status >= 500 || (code != null && code >= 500 && code < 600)
                || (failure != null && code == null);
        if (serverError) {
            ERRORS.error("请求异常", failure);
            ACCESS.error("请求未成功");
        } else if (failure != null || status >= 400 || (code != null && code != 0)) {
            if (failure != null) ERRORS.warn("请求异常", failure);
            ACCESS.warn("请求未成功");
        } else {
            ACCESS.info("请求完成");
        }
        if (duration >= slowMs) SLOW.warn("慢请求");
    }
}
