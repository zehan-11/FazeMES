package cn.iocoder.yudao.module.mes.service.report;

import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.websocket.core.util.WebSocketFrameworkUtils;
import cn.iocoder.yudao.module.infra.api.websocket.WebSocketSenderApi;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.WebSocketSession;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MesSimulationListenerTest {

    @Test
    void onlyRepliesToRequestingAdminSessionForValidSteps() {
        var sender = mock(WebSocketSenderApi.class);
        var listener = new MesSimulationListener(sender);
        var socket = mock(WebSocketSession.class);
        Map<String, Object> attributes = new HashMap<>();
        when(socket.getAttributes()).thenReturn(attributes);
        when(socket.getId()).thenReturn("screen-A");
        var step = new MesSimulationListener.Step(3, 5);
        listener.onMessage(socket, step);
        WebSocketFrameworkUtils.setLoginUser(new LoginUser().setId(1L)
                .setUserType(UserTypeEnum.ADMIN.getValue()), attributes);
        listener.onMessage(socket, new MesSimulationListener.Step(3, 160));
        listener.onMessage(socket, new MesSimulationListener.Step(3, -1));
        verifyNoInteractions(sender);
        listener.onMessage(socket, step);
        verify(sender).sendObject("screen-A", "mes-simulation-event", MesSimulationListener.next(step));
        verifyNoMoreInteractions(sender);
    }

    @Test
    void shiftHasReproducibleOutputsAndAlarms() {
        int alarms = 0;
        for (int i = 0; i < 160; i++) {
            var step = new MesSimulationListener.Step(1, i);
            var event = MesSimulationListener.next(step);
            assertEquals(event, MesSimulationListener.next(step));
            assertEquals(i % 8, event.line());
            assertTrue(event.output() > event.rejects());
            if (!event.alarm().isEmpty()) alarms++;
        }
        assertEquals(30, alarms);
    }
}
