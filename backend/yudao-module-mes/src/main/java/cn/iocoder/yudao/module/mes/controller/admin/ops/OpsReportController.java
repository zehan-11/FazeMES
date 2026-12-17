package cn.iocoder.yudao.module.mes.controller.admin.ops;

import cn.iocoder.yudao.framework.apilog.core.annotation.ApiAccessLog;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.mes.service.ops.report.OpsReportCodec;
import cn.iocoder.yudao.module.mes.service.ops.report.OpsReports;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

@RestController
@RequestMapping("/infra/ops/reports")
@RequiredArgsConstructor
@ConditionalOnProperty(name = "fazemes.ops.enabled", havingValue = "true")
@PreAuthorize("@opsMonitor.inScope() and @ss.hasPermission('infra:ops:monitor') and @ss.hasPermission('infra:ops:report')")
public class OpsReportController {
    private final OpsReports reports;

    @GetMapping
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public CommonResult<OpsReports.Page> page(@RequestParam String type, @RequestParam(defaultValue = "1") int page) {
        return success(reports.page(type, page, getLoginUserId()));
    }

    @GetMapping("/sources")
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public CommonResult<List<OpsReports.Source>> sources() {
        return success(reports.sources(getLoginUserId()));
    }

    @PostMapping
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public CommonResult<JsonNode> create(@RequestBody OpsReports.Create input) {
        return success(OpsReportCodec.view(reports.create(input, getLoginUserId())));
    }

    @GetMapping("/detail")
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public CommonResult<JsonNode> detail(@RequestParam long id) {
        return success(OpsReportCodec.view(reports.detail(id, getLoginUserId())));
    }

    @GetMapping("/file")
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public ResponseEntity<byte[]> file(@RequestParam long id) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=ops-report-" + id + ".json")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(reports.download(id, getLoginUserId()));
    }

    @PostMapping(value = "/verify", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @ApiAccessLog(requestEnable = false, responseEnable = false)
    public CommonResult<JsonNode> verify(HttpServletRequest request) throws IOException {
        // Opaque upload: bypass automatic JSON binding, cap even chunked input before parsing.
        if (request.getContentLengthLong() > OpsReportCodec.LIMIT)
            return success(OpsReportCodec.view(new OpsReportCodec.Inspection(false, "文件不能超过 1 MiB", null)));
        return success(OpsReportCodec.view(reports.inspect(request.getInputStream().readNBytes(OpsReportCodec.LIMIT + 1))));
    }
}
