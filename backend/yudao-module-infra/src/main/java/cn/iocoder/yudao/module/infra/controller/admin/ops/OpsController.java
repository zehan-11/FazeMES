package cn.iocoder.yudao.module.infra.controller.admin.ops;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.infra.controller.admin.ops.vo.OpsBootstrapRespVO;
import cn.iocoder.yudao.module.infra.service.ops.OpsBootstrapService;
import cn.iocoder.yudao.module.infra.service.ops.OpsMonitor;
import cn.iocoder.yudao.module.infra.service.ops.OpsHistory;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

@Tag(name = "管理后台 - 智能运维中心")
@RestController
@RequestMapping("/infra/ops")
@RequiredArgsConstructor
@PreAuthorize("@ss.hasPermission('infra:ops:monitor') and @opsMonitor.inScope()")
@ConditionalOnProperty(name = "fazemes.ops.enabled", havingValue = "true")
public class OpsController {

    private final OpsBootstrapService bootstrapService;
    private final OpsMonitor monitor;
    private final OpsHistory history;

    @GetMapping("/bootstrap")
    @Operation(summary = "检查运维中心基础依赖与当前用户权限")
    public CommonResult<OpsBootstrapRespVO> bootstrap() {
        return success(bootstrapService.check());
    }

    @GetMapping("/monitor")
    @Operation(summary = "读取最近一次后台采样和独立服务探测结果")
    public CommonResult<OpsMonitor.Overview> overview() {
        return success(monitor.overview());
    }

    @GetMapping("/history")
    @Operation(summary = "读取指定指标趋势，缺失样本不补零")
    public CommonResult<OpsHistory.Series> series(@RequestParam String metric,
                                                   @RequestParam(defaultValue = "15m") String range) {
        return success(history.series(metric, range));
    }
}
