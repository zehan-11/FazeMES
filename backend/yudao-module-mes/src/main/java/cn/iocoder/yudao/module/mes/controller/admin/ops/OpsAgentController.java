package cn.iocoder.yudao.module.mes.controller.admin.ops;

import cn.iocoder.yudao.framework.apilog.core.annotation.ApiAccessLog;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.mes.service.ops.OpsAssistant;
import cn.iocoder.yudao.module.mes.service.ops.OpsQuestion;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@RequestMapping("/infra/ops/agent")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "fazemes.ops.enabled", havingValue = "true")
@PreAuthorize("@opsMonitor.inScope() and @ss.hasPermission('infra:ops:agent') and @ss.hasPermission('infra:ops:monitor')"
        + " and @ss.hasPermission('infra:ops:alert') and @ss.hasPermission('infra:ops:log') and @ss.hasPermission('infra:ops:performance')")
public class OpsAgentController {
    private final OpsAssistant assistant;

    @PostMapping("/ask")
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public CommonResult<OpsAssistant.Answer> ask(@RequestBody OpsQuestion input) {
        return success(assistant.ask(input, getLoginUserId()));
    }

    @GetMapping("/recent")
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public CommonResult<List<OpsAssistant.Entry>> recent() {
        return success(assistant.recent(getLoginUserId()));
    }

    @GetMapping("/detail")
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public CommonResult<OpsAssistant.Answer> detail(@RequestParam long id) {
        return success(assistant.detail(id, getLoginUserId()));
    }
}
