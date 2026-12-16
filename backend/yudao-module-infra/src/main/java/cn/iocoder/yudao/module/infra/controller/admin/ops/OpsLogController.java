package cn.iocoder.yudao.module.infra.controller.admin.ops;

import cn.iocoder.yudao.framework.apilog.core.annotation.ApiAccessLog;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.infra.service.ops.log.OpsLogSearch;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

@Tag(name = "管理后台 - 运维日志")
@RestController
@RequestMapping("/infra/ops/logs")
@RequiredArgsConstructor
@PreAuthorize("@ss.hasPermission('infra:ops:monitor') and @ss.hasPermission('infra:ops:log') and @opsMonitor.inScope()")
@ConditionalOnProperty(name = "fazemes.ops.enabled", havingValue = "true")
public class OpsLogController {
    private final OpsLogSearch logs;

    @PostMapping("/search")
    @Operation(summary = "按条件查询脱敏日志")
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public CommonResult<OpsLogSearch.Page> search(@RequestBody OpsLogSearch.Query query) {
        return success(logs.search(query, false));
    }

    @PostMapping("/export")
    @Operation(summary = "按相同条件导出最近 1000 条脱敏日志")
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public CommonResult<OpsLogSearch.Page> export(@RequestBody OpsLogSearch.Query query) {
        return success(logs.search(query, true));
    }
}
