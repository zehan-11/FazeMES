package cn.iocoder.yudao.module.infra.controller.admin.ops;

import cn.iocoder.yudao.framework.apilog.core.annotation.ApiAccessLog;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.infra.service.ops.alert.OpsAlerts;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;
import static cn.iocoder.yudao.module.infra.service.ops.alert.AlertLifecycle.*;

@RestController
@RequestMapping("/infra/ops/alerts")
@ConditionalOnProperty(name = "fazemes.ops.enabled", havingValue = "true")
@RequiredArgsConstructor
public class OpsAlertController {
    private static final String READ = "@ss.hasPermission('infra:ops:monitor') and @ss.hasPermission('infra:ops:alert') and @opsMonitor.inScope()";
    private static final String CONFIGURE = READ + " and @ss.hasPermission('infra:ops:rule')";
    private final OpsAlerts alerts;

    @GetMapping
    @PreAuthorize(READ)
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public CommonResult<OpsAlerts.Page> page(@RequestParam(defaultValue = "false") boolean history,
                                            @RequestParam(defaultValue = "1") int page) {
        return success(alerts.page(history, page));
    }

    @GetMapping("/detail")
    @PreAuthorize(READ)
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public CommonResult<OpsAlerts.Detail> detail(@RequestParam long id) {
        return success(alerts.detail(id));
    }

    @PostMapping("/acknowledge")
    @PreAuthorize(READ)
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public CommonResult<Event> acknowledge(@RequestParam long id) {
        return success(alerts.acknowledge(id, getLoginUserId()));
    }

    @GetMapping("/rules")
    @PreAuthorize(CONFIGURE)
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public CommonResult<List<Rule>> rules() {
        return success(alerts.rules(false));
    }

    @PostMapping("/rules")
    @PreAuthorize(CONFIGURE)
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public CommonResult<Boolean> change(@RequestParam long id, @RequestBody Policy policy) {
        alerts.change(id, policy, getLoginUserId());
        return success(true);
    }
}
