package cn.iocoder.yudao.server.ops;

import cn.iocoder.yudao.module.infra.service.ops.log.OpsLogEntry;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.logging.log4j.core.Layout;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.config.Node;
import org.apache.logging.log4j.core.config.plugins.Plugin;
import org.apache.logging.log4j.core.config.plugins.PluginAttribute;
import org.apache.logging.log4j.core.config.plugins.PluginFactory;
import org.apache.logging.log4j.core.layout.AbstractStringLayout;

import java.nio.charset.StandardCharsets;

/** One UTF-8 JSON object per physical line. Apply the same policy to console, files and archives. */
@Plugin(name = "OpsJsonLayout", category = Node.CATEGORY, elementType = Layout.ELEMENT_TYPE, printObject = true)
public final class OpsJsonLayout extends AbstractStringLayout {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final String category;
    private final String instance;

    private OpsJsonLayout(String category, String instance) {
        super(StandardCharsets.UTF_8);
        this.category = category;
        this.instance = instance;
    }

    @PluginFactory
    public static OpsJsonLayout create(@PluginAttribute("category") String category,
                                       @PluginAttribute("instance") String instance) {
        return new OpsJsonLayout(category, instance);
    }

    @Override
    public String toSerializable(LogEvent event) {
        var data = event.getContextData();
        Throwable thrown = event.getThrown();
        try {
            String name = event.getLoggerName();
            String level = event.getLevel().name();
            String message = describe(event, name, level);
            OpsLogEntry entry = new OpsLogEntry(event.getTimeMillis(), category, level, instance, name, message,
                    data.getValue("traceId"), data.getValue("ops.method"), data.getValue("ops.route"),
                    data.getValue("ops.handler"), integer(data.getValue("ops.status")), integer(data.getValue("ops.code")),
                    number(data.getValue("ops.ms")), thrown == null ? null : thrown.getClass().getName(),
                    OpsLogEntry.rootType(thrown), OpsLogEntry.frames(thrown), number(data.getValue("ops.sqlCount")),
                    number(data.getValue("ops.sqlMicros")), number(data.getValue("ops.sqlErrors")));
            return JSON.writeValueAsString(entry) + "\n";
        } catch (JsonProcessingException | RuntimeException ignored) {
            // Fail closed. Do not let a malformed external log message escape via a fallback layout.
            return "";
        }
    }

    private static Integer integer(String value) {
        return value == null ? null : Integer.valueOf(value);
    }

    private static Long number(String value) {
        return value == null ? null : Long.valueOf(value);
    }

    private static String describe(LogEvent event, String logger, String level) {
        // The original arguments, dynamic messages and exception text may contain request bodies or credentials.
        String format = event.getMessage() == null ? "" : event.getMessage().getFormat();
        if (logger != null && logger.startsWith("ops.")) return format;
        if (format != null && logger != null && logger.endsWith(".YudaoServerApplication")) {
            if (format.startsWith("Starting ")) return "应用启动中";
            if (format.startsWith("Started ")) return "应用已启动";
        }
        if (event.getThrown() != null || "ERROR".equals(level) || "FATAL".equals(level)) return "运行异常";
        if ("WARN".equals(level)) return "运行警告";
        if (format != null && (format.startsWith("Initializing ") || format.startsWith("Starting "))) return "组件初始化";
        return "运行信息";
    }
}
