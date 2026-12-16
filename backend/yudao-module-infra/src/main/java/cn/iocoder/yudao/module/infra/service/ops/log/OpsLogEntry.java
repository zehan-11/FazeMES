package cn.iocoder.yudao.module.infra.service.ops.log;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.apache.commons.lang3.exception.ExceptionUtils;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Shared wire format. Neither request data nor throwable messages are part of a log entry. */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record OpsLogEntry(long time, String category, String level, String instance, String logger,
                          String message, String traceId, String method, String route, String handler,
                          Integer httpStatus, Integer code, Long durationMs, String exception,
                          String rootCause, List<String> stack, Long sqlCount, Long sqlMicros, Long sqlErrors) {

    public static final Set<String> CATEGORIES = Set.of("application", "access", "error", "performance", "alert");
    public static final Set<String> LEVELS = Set.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR", "FATAL");
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_.-]{1,80}");
    private static final Pattern SYMBOL = Pattern.compile("[\\w.$#<>:-]{1,240}");
    private static final Pattern TRACE = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern PATH = Pattern.compile("/[A-Za-z0-9_./{}*-]{0,239}");
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)password|passwd|pwd|authorization|bearer|token|cookie|secret|credential|api[-_ ]?key|"
            + "private[-_ ]?key|session[-_ ]?id|jdbc:|://|验证码|密码|密钥|口令|[\\r\\n\\p{Cntrl}]");
    private static final Set<String> VERBS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");
    private static final Set<String> EVENTS = Set.of("运维采集器已启动", "进入业务处理", "请求完成", "请求未成功",
            "请求异常", "慢请求", "采集异常", "采集恢复", "应用启动中", "应用已启动", "应用停止",
            "组件初始化", "运行事件", "运行异常", "运行警告", "运行信息", "异步日志已就绪",
            "异常观察", "告警触发", "告警确认", "恢复观察", "告警复发", "告警恢复", "告警计算延迟", "告警计算恢复");

    public OpsLogEntry {
        if (time <= 0 || !CATEGORIES.contains(category) || !LEVELS.contains(level)
                || instance == null || !ID.matcher(instance).matches()) {
            throw new IllegalArgumentException("Invalid event metadata");
        }
        logger = safe(logger, SYMBOL);
        traceId = safe(traceId, TRACE);
        method = safeMethod(method);
        route = safeRoute(route);
        handler = safe(handler, SYMBOL);
        exception = safe(exception, SYMBOL);
        rootCause = safe(rootCause, SYMBOL);
        stack = stack == null ? List.of() : stack.stream().filter(s -> safe(s, SYMBOL) != null).limit(24).toList();
        // Reapply the same allowlist to old or externally modified archive lines on read.
        if (message == null || !EVENTS.contains(message)) message = "运行事件";
    }

    public static String safeMethod(String value) {
        return value != null && VERBS.contains(value) ? value : null;
    }

    public static String safeRoute(String value) {
        return safe(value, PATH);
    }

    private static String safe(String value, Pattern allowed) {
        return value != null && allowed.matcher(value).matches() && !SENSITIVE.matcher(value).find() ? value : null;
    }

    public static String rootType(Throwable error) {
        if (error == null) return null;
        Throwable cause = ExceptionUtils.getRootCause(error);
        return (cause == null ? error : cause).getClass().getName();
    }

    public static List<String> frames(Throwable error) {
        if (error == null) return List.of();
        Throwable root = ExceptionUtils.getRootCause(error);
        var frames = new java.util.LinkedHashSet<String>();
        for (Throwable current : root != null && root != error ? List.of(root, error) : List.of(error)) {
            int index = 0;
            for (StackTraceElement frame : current.getStackTrace()) {
                if (index++ >= 3 && !frame.getClassName().startsWith("cn.iocoder.yudao.")) continue;
                frames.add(frame.getClassName() + "." + frame.getMethodName()
                        + (frame.getLineNumber() > 0 ? ":" + frame.getLineNumber() : ""));
                if (frames.size() == 24) break;
            }
        }
        return List.copyOf(frames);
    }
}
