package cn.iocoder.yudao.module.mes.framework.web;

import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.infra.api.websocket.WebSocketSenderApi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.*;

class MesDashboardChangeAdviceTest {
    private final WebSocketSenderApi sender = mock(WebSocketSenderApi.class);
    private final MesDashboardChangeAdvice advice = new MesDashboardChangeAdvice(sender);

    @AfterEach
    void cleanup() {
        TenantContextHolder.clear();
    }

    private void respond(String method, String path, CommonResult<?> result) {
        var request = mock(org.springframework.http.server.ServerHttpRequest.class);
        when(request.getMethod()).thenReturn(org.springframework.http.HttpMethod.valueOf(method));
        when(request.getURI()).thenReturn(java.net.URI.create("/admin-api/mes/" + path));
        assertSame(result, advice.beforeBodyWrite(result, null, null, null, request, null));
    }

    @Test
    void onlySuccessfulTenantWritesSendAnEmptySignal() {
        var ok = CommonResult.success(true);
        respond("POST", "pro/feedback/create", ok);
        TenantContextHolder.setTenantId(1L);
        respond("GET", "pro/task/page", ok);
        respond("POST", "report/preview", ok);
        respond("PUT", "dv/machinery/update", CommonResult.error(400, "invalid"));
        verifyNoInteractions(sender);
        respond("PUT", "pro/feedback/finish", ok);
        verify(sender).send(UserTypeEnum.ADMIN.getValue(), "mes-dashboard-changed", "{}");
    }

    @Test
    void failedPushPreservesWriteResult() {
        TenantContextHolder.setTenantId(1L);
        doThrow(new IllegalStateException()).when(sender).send(anyInt(), anyString(), anyString());
        respond("DELETE", "qc/ipqc/delete", CommonResult.success(true));
        verify(sender).send(anyInt(), anyString(), anyString());
    }
}
