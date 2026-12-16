package cn.iocoder.yudao.framework.common.util.monitor;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import org.slf4j.MDC;

/**
 * 链路追踪工具类
 *
 * 考虑到每个 starter 都需要用到该工具类，所以放到 common 模块下的 util 包下
 *
 * @author 芋道源码
 */
public class TracerUtils {

    /**
     * 私有化构造方法
     */
    private TracerUtils() {
    }

    /**
     * 优先使用 OpenTelemetry，独立运维环境允许回退到请求的 MDC 编号。
     * 如果不存在的话为空字符串！！！
     *
     * @return 链路追踪编号
     */
    public static String getTraceId() {
        SpanContext context = Span.current().getSpanContext();
        if (context.isValid()) return context.getTraceId();
        String local = MDC.get("ops.method") != null ? MDC.get("traceId") : null;
        return local == null ? "" : local;
    }

}
