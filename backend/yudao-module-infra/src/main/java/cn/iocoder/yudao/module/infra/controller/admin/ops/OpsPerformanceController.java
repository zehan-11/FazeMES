package cn.iocoder.yudao.module.infra.controller.admin.ops;

import cn.iocoder.yudao.framework.apilog.core.annotation.ApiAccessLog;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.infra.service.ops.performance.OpsPerformance;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/infra/ops")
@ConditionalOnProperty(name = "fazemes.ops.enabled", havingValue = "true")
@RequiredArgsConstructor
public class OpsPerformanceController {
    private final OpsPerformance performance;

    @GetMapping("/performance")
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    @PreAuthorize("@ss.hasPermission('infra:ops:monitor') and @ss.hasPermission('infra:ops:performance') and @opsMonitor.inScope()")
    public CommonResult<OpsPerformance.View> overview(@RequestParam(defaultValue = "15m") String range,
            @RequestParam(required = false) String method, @RequestParam(required = false) String route) {
        return CommonResult.success(performance.view(range, method, route));
    }
}
