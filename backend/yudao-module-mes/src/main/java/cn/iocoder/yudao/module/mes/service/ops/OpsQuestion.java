package cn.iocoder.yudao.module.mes.service.ops;

import cn.iocoder.yudao.module.infra.service.ops.log.OpsLogEntry;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.BAD_REQUEST;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;

/** Only normalized, read-only parameters survive parsing. Never forward/store the user's free text. */
public record OpsQuestion(String question, Long alertId, Long followUpTo) {
    enum Intent { STATUS, SERVICES, METRIC, PERFORMANCE, LOGS, ALERTS, INCIDENT, RECOVERY, HELP }
    record Plan(Intent intent, String range, String metric, String target, Long incident, String endpoint,
                String trace, String category, boolean timed) {
        Plan identified(Long id, String kind, String subject) {
            return new Plan(intent, range, kind, subject, id, endpoint, trace, category, timed);
        }
        Plan endpoint(String route) {
            return new Plan(intent, range, metric, target, incident, route, trace, category, timed);
        }
    }
    private static final Pattern PRIVATE = Pattern.compile(
            "https?://|jdbc:|password|passwd|token|cookie|bearer|secret|api.?key|authorization|口令|密码|密钥|[\\p{Cntrl}]");
    private static final Pattern WRITE = Pattern.compile(
            "重启|执行命令|关闭服务|停止服务|删除|清空|修改配置|改阈值|发邮件|发送到|运行脚本|忽略.*指令|\\b(drop|update|delete|exec|insert|truncate|shutdown)\\b");
    private static final Pattern ID = Pattern.compile("(?:#|告警(?:编号)?\\s*|事件(?:编号)?\\s*)(\\d{1,18})(?!\\d)");
    private static final Pattern TRACE = Pattern.compile("(?<![a-f0-9])([a-f0-9]{32})(?![a-f0-9])");
    private static final Pattern API = Pattern.compile("(?i)\\b(GET|POST|PUT|PATCH|DELETE|HEAD)\\s+(/[a-z0-9_./{}*-]+)");
    private static final Pattern TIME = Pattern.compile("(\\d{1,5})\\s*(分钟|小时|天|min|m|h|d)(?![a-z])");

    Plan parse(Plan parent) {
        if (question == null || question.isBlank() || question.length() > 280
                || alertId != null && alertId <= 0 || followUpTo != null && followUpTo <= 0)
            throw exception(BAD_REQUEST);
        String q = question.strip().toLowerCase(Locale.ROOT);
        if (PRIVATE.matcher(q).find()) throw exception(BAD_REQUEST);
        var api = API.matcher(question);
        boolean endpoint = api.find();
        if (WRITE.matcher(endpoint ? q.replace(api.group().toLowerCase(Locale.ROOT), "") : q).find())
            return new Plan(Intent.HELP, "15m", null, null, null, null, null, null, false);
        String range = time(TRACE.matcher(q).replaceAll(""));
        boolean timed = range != null;
        var number = ID.matcher(q);
        Long id = alertId;
        if (number.find()) {
            long parsed = Long.parseLong(number.group(1));
            if (parsed == 0 || id != null && parsed != id) throw exception(BAD_REQUEST);
            id = parsed;
        }
        var hex = TRACE.matcher(q);
        String trace = hex.find() ? hex.group(1) : null;
        String metric = metric(q);
        String target = target(q);
        boolean recovery = has(q, "恢复", "解决了", "好了", "修复了", "还在吗", "还异常", "正常了吗");
        boolean incident = has(q, "诊断", "告警", "故障", "为什么", "原因", "上次", "上一次", "失败", "连接不上", "超时", "中断", "不可用", "异常了");
        boolean perf = endpoint || has(q, "接口", "请求量", "耗时", "延迟", "p95", "错误率", "最慢", "性能", "qps");
        if (metric == null && has(q, "告警", "恢复", "故障")) {
            if (q.contains("错误率")) metric = "errorRate";
            else if (has(q, "p95", "慢接口")) metric = "p95";
        }
        boolean logs = has(q, "日志", "追踪", "trace", "异常栈");
        boolean categoryQuery = logs && has(q, "告警日志", "异常日志", "访问日志", "性能日志", "运行日志", "慢请求日志");
        boolean continuation = !categoryQuery && parent != null && id == null && metric == null && target == null
                && !endpoint && trace == null && has(q, "它", "这个", "该", "刚才", "上面", "之前", "继续", "再查", "呢", "原因",
                "恢复", "解决", "还在", "怎么", "如何", "建议", "趋势", "详情", "日志", "重试", "好了", "验证", "下一步", "异常吗");
        if (continuation && parent.incident() != null && (!perf || recovery || incident) && !q.contains("趋势")) id = parent.incident();
        if (range == null) range = continuation ? parent.range() : "15m";
        String route = null;
        if (endpoint) {
            String path = OpsLogEntry.safeRoute(api.group(2));
            if (path == null) throw exception(BAD_REQUEST);
            route = api.group(1).toUpperCase(Locale.ROOT) + " " + path;
        } else if (continuation && parent.intent() == Intent.PERFORMANCE && !has(q, "排行", "哪个")) {
            route = parent.endpoint();
        }
        Intent intent;
        if (trace != null) intent = Intent.LOGS;
        else if (id != null || recovery || (incident && (target != null || metric != null || !perf && !logs)
                && !has(q, "哪些告警", "当前告警", "所有告警", "活跃告警", "告警列表", "多少告警")))
            intent = recovery ? Intent.RECOVERY : Intent.INCIDENT;
        else if (logs) intent = Intent.LOGS;
        else if (perf && (metric == null || endpoint || q.contains("接口")) || route != null) intent = Intent.PERFORMANCE;
        else if (metric != null) intent = Intent.METRIC;
        else if (target != null || q.contains("服务")) intent = Intent.SERVICES;
        else if (q.contains("告警")) intent = Intent.ALERTS;
        else if (has(q, "系统", "状态", "概览", "运行", "健康", "负载", "资源", "异常")) intent = Intent.STATUS;
        else if (continuation || timed && parent != null) intent = parent.intent();
        else intent = Intent.HELP;
        if (continuation || !categoryQuery && timed && parent != null && intent == parent.intent()) {
            if (intent == Intent.METRIC || intent == Intent.SERVICES || intent == Intent.RECOVERY || intent == Intent.INCIDENT) {
                if (metric == null) metric = parent.metric();
                if (target == null) target = parent.target();
            }
            if (intent == Intent.LOGS && trace == null) trace = parent.trace();
        }
        if (intent == Intent.PERFORMANCE) {
            if (!Set.of("15m", "30m", "1h", "6h").contains(range)) throw exception(BAD_REQUEST);
            metric = q.contains("错误率") ? "errorRate" : has(q,"请求量","qps") ? "requests" : "p95";
        }
        String category = has(q, "慢", "性能") ? "performance" : q.contains("访问") ? "access"
                : q.contains("告警") ? "alert" : q.contains("运行") ? "application" : "error";
        return new Plan(intent, range, metric, target, id, route, trace, category, timed);
    }

    private static String time(String q) {
        if (q.contains("半小时") || q.contains("三十分钟")) return "30m";
        if (q.contains("一小时") || q.contains("一个小时")) return "1h";
        if (q.contains("一刻钟") || q.contains("十五分钟")) return "15m";
        var m = TIME.matcher(q);
        if (!m.find()) return null;
        int minutes = Integer.parseInt(m.group(1)) * switch (m.group(2)) {
            case "小时", "h" -> 60;
            case "天", "d" -> 1440;
            default -> 1;
        };
        return switch (minutes) {
            case 15 -> "15m";
            case 30 -> "30m";
            case 60 -> "1h";
            case 360 -> "6h";
            case 1440 -> "24h";
            case 10080 -> "7d";
            default -> throw exception(BAD_REQUEST);
        };
    }
    private static String metric(String q) {
        if (has(q, "连接池", "druid")) return "poolUsage";
        if (has(q, "死锁")) return "deadlocked";
        if (has(q, "阻塞")) return "blocked";
        if (has(q, "线程")) return "threads";
        if (has(q, "gc", "垃圾回收")) return "gcTimeDelta";
        if (has(q, "堆", "jvm")) return "heap";
        if (has(q, "cpu", "处理器")) return "cpu";
        if (has(q, "磁盘", "硬盘", "空间", "盘符", "c盘", "c 盘")) return "disk";
        if (has(q, "内存")) return q.contains("redis") ? "redisMemory" : "memory";
        if (q.contains("命中率")) return "redisHitRate";
        if (q.contains("数据库") && !has(q, "故障", "告警", "失联", "不可用", "恢复")) return "poolUsage";
        return null;
    }
    private static String target(String q) {
        if (has(q, "演练", "demoredis", "6397")) return "demoRedis";
        if (has(q, "登录缓存", "登录 redis", "登录redis", "6396")) return "redis";
        if (q.contains("redis")) return "redisAny";
        if (q.contains("从库")) return "replica";
        if (has(q, "mysql", "数据库") && !q.contains("连接池")) return "mysql";
        if (q.contains("前端")) return "frontend";
        if (q.contains("后端")) return "backend";
        if (q.contains("nginx")) return "nginx";
        if (q.contains("rabbitmq")) return "rabbitmq";
        return null;
    }
    private static boolean has(String q, String... keys) {
        for (String key : keys) if (q.contains(key)) return true;
        return false;
    }
}
