package cn.iocoder.yudao.module.mes.service.report;

import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.websocket.core.listener.WebSocketMessageListener;
import cn.iocoder.yudao.framework.websocket.core.util.WebSocketFrameworkUtils;
import cn.iocoder.yudao.module.infra.api.websocket.WebSocketSenderApi;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;

import java.util.Objects;

/** Stateless synthetic production events. No business data, writes or cross-session broadcasts. */
@Component
@RequiredArgsConstructor
public class MesSimulationListener implements WebSocketMessageListener<MesSimulationListener.Step> {
    private final WebSocketSenderApi sender;
    public record Step(int run, int tick) {}
    public record Event(int run, int tick, int line, int output, int rejects, String alarm) {}

    @Override
    public String getType() {
        return "mes-simulation-step";
    }

    @Override
    public void onMessage(WebSocketSession session, Step step) {
        if (step == null || step.tick() < 0 || step.tick() >= 160
                || !Objects.equals(WebSocketFrameworkUtils.getLoginUserType(session), UserTypeEnum.ADMIN.getValue())) {
            return;
        }
        sender.sendObject(session.getId(), "mes-simulation-event", next(step));
    }

    static Event next(Step step) {
        int tick = step.tick();
        int line = tick % 8;
        int output = 5 + tick * 7 % 9;
        int rejects = tick % 16 == 5 ? 2 : 0;
        String alarm = switch (tick % 16) {
            case 2 -> "主轴温升 · 停机检修";
            case 5 -> "尺寸偏差 · 待复检";
            case 10 -> "线边缺料 · 等待补给";
            default -> "";
        };
        return new Event(step.run(), tick, line, output, rejects, alarm);
    }
}
