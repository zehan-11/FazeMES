package cn.iocoder.yudao.module.mes.framework.web;

import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.infra.api.websocket.WebSocketSenderApi;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.util.Set;
import java.util.regex.Pattern;

/** Notify after successful MES writes, before MesDecimalResponseAdvice serializes the result.
 * Clients must fetch the scoped data through the permission-checked dashboard endpoint. */
@Slf4j
@RequiredArgsConstructor
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty(prefix = "yudao.websocket", name = "enable", matchIfMissing = true)
@RestControllerAdvice(basePackages = "cn.iocoder.yudao.module.mes.controller")
public class MesDashboardChangeAdvice implements ResponseBodyAdvice<Object> {
    private static final Set<HttpMethod> WRITES = Set.of(HttpMethod.POST, HttpMethod.PUT,
            HttpMethod.PATCH, HttpMethod.DELETE);
    private static final Pattern SOURCE = Pattern.compile(
            "/mes/(pro|qc|dv|wm|md-client|md-workshop|md-workstation(-machine)?)(/|$)");
    private final WebSocketSenderApi sender;

    @Override
    public boolean supports(MethodParameter method, Class<? extends HttpMessageConverter<?>> converter) {
        return CommonResult.class.isAssignableFrom(method.getParameterType());
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter method, MediaType mediaType,
            Class<? extends HttpMessageConverter<?>> converter, ServerHttpRequest request,
            ServerHttpResponse response) {
        if (body instanceof CommonResult<?> result && result.isSuccess()
                && TenantContextHolder.getTenantId() != null && WRITES.contains(request.getMethod())
                && SOURCE.matcher(request.getURI().getPath()).find()) {
            try {
                sender.send(UserTypeEnum.ADMIN.getValue(), "mes-dashboard-changed", "{}");
            } catch (RuntimeException e) {
                // A notification failure must not turn a committed write into an HTTP failure.
                log.warn("Could not notify MES dashboards", e);
            }
        }
        return body;
    }
}
