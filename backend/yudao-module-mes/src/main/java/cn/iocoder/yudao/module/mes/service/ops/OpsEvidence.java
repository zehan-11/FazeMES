package cn.iocoder.yudao.module.mes.service.ops;

import cn.iocoder.yudao.module.infra.service.ops.OpsHistory;
import cn.iocoder.yudao.module.infra.service.ops.OpsMonitor;
import cn.iocoder.yudao.module.infra.service.ops.alert.AlertLifecycle.Event;
import cn.iocoder.yudao.module.infra.service.ops.alert.OpsAlerts;
import cn.iocoder.yudao.module.infra.service.ops.log.OpsLogSearch;
import cn.iocoder.yudao.module.infra.service.ops.performance.OpsPerformance;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.module.mes.service.ops.OpsQuestion.*;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "fazemes.ops.enabled", havingValue = "true")
public class OpsEvidence {
    private final OpsMonitor monitor;
    private final OpsHistory history;
    private final OpsPerformance performance;
    private final OpsLogSearch logs;
    private final OpsAlerts alerts;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
            .withZone(ZoneId.of("Asia/Shanghai"));
    private static final Map<String, String> METRICS = Map.ofEntries(
            Map.entry("cpu","CPU 使用率"), Map.entry("memory","物理内存使用率"), Map.entry("heap","JVM 堆使用率"),
            Map.entry("disk","磁盘最高使用率"), Map.entry("threads","活跃线程"), Map.entry("deadlocked","死锁线程"),
            Map.entry("blocked","阻塞线程"), Map.entry("gcTimeDelta","采样间隔 GC 耗时"), Map.entry("gcRatio","GC 耗时占比"),
            Map.entry("poolUsage","连接池占用率"), Map.entry("redisMemory","登录 Redis 内存"),
            Map.entry("redisHitRate","登录 Redis 命中率"), Map.entry("p95","接口 P95"), Map.entry("errorRate","接口错误率"));
    private static final Map<String, String> NAMES = Map.of("redis","登录 Redis","demoRedis","Redis 演练实例",
            "backend","MES 后端","frontend","Web 前端","mysql","MySQL","replica","MySQL 从库",
            "redisAny","Redis","rabbitmq","RabbitMQ","nginx","Nginx");
    private static final Map<String, String> STATES = Map.of("UP","正常","DOWN","不可用","UNKNOWN","采样过期",
            "NOT_CONFIGURED","未接入");
    private static final Map<String, Long> SPAN = Map.of("15m",900L,"30m",1800L,"1h",3600L,"6h",21600L,
            "24h",86400L,"7d",604800L);

    public record Fact(String ref, String tool, String label, String text, long at, String destination,
                       String key, String range) {}
    public record Snapshot(String instance, long at, Plan plan, String title, String summary, String severity,
                           String verification, String topic, List<String> tools, List<Fact> facts) {}

    Snapshot gather(Plan plan) {
        return new Session(plan, monitor.overview()).collect();
    }

    private class Session {
        private final OpsMonitor.Overview live;
        private final long now;
        private final Map<String,Number> readings;
        private final List<Fact> facts = new ArrayList<>();
        private final Set<String> tools = new LinkedHashSet<>();
        private Plan plan;
        private String title, summary, verification, severity = "INFO", topic = "none";

        Session(Plan plan, OpsMonitor.Overview live) {
            this.plan = plan;
            this.live = live;
            this.now = live.now();
            this.readings = live.sample() == null ? Map.of() : live.sample().metrics();
        }

        Snapshot collect() {
            switch (plan.intent()) {
                case STATUS, ALERTS -> overview();
                case SERVICES -> services();
                case METRIC -> metric();
                case PERFORMANCE -> performance();
                case LOGS -> logQuery();
                case INCIDENT, RECOVERY -> incident();
                case HELP -> {
                    title = "只读运维助手";
                    summary = "可以查询系统状态、指标趋势、接口性能、日志、告警和恢复记录。请指定服务、指标或告警编号。";
                }
            }
            return new Snapshot(live.instanceId(), now, plan, title, summary, severity, verification, topic,
                    List.copyOf(tools), List.copyOf(facts));
        }

        private void add(String tool, String label, String text, long at, String destination, String key) {
            tools.add(tool);
            facts.add(new Fact("E" + (facts.size()+1), tool, label, text, at, destination, key, plan.range()));
        }

        private boolean fresh() {
            return live.sample() != null && now - live.sample().sampledAt() < 15_000;
        }

        private void overview() {
            var page = alerts.page(false, 1);
            title = plan.intent() == Intent.ALERTS ? "当前告警" : "系统运行状态";
            long enabled = live.services().stream().filter(t -> !"NOT_CONFIGURED".equals(t.status())).count();
            long up = live.services().stream().filter(t -> "UP".equals(t.status())).count();
            summary = up + "/" + enabled + " 个已接入服务正常，" + page.active() + " 条未恢复告警，其中严重 "
                    + page.critical() + " 条。";
            if (!fresh()) summary += "主机采样缺失或过期。";
            if (page.evaluatedAt() == null || now - page.evaluatedAt() > 15_000) summary += "告警检测进度落后。";
            severity = page.critical() > 0 ? "CRITICAL" : !fresh() || page.active() > 0 || up < enabled ? "WARN" : "INFO";
            add("getActiveAlerts", "告警统计", summary, now, "alerts", null);
            for (var item : page.items().stream().limit(3).toList()) alertFact(item);
            if (plan.intent() == Intent.STATUS) {
                serviceFact(null);
                if (fresh()) {
                    for (var key : List.of("cpu","memory","heap","disk")) current(key);
                    database();
                }
            }
            if (!page.items().isEmpty()) {
                var first = page.items().get(0);
                topic = first.evidence().metric();
                plan = plan.identified(first.id(), topic, subject(first));
                verification = "优先核实 #" + first.id() + "，确认操作不能替代正常采样。";
            } else if (fresh()) {
                topic = up == enabled ? "baseline" : "service";
                verification = "同时检查探针新鲜度与近期趋势，瞬时读数不能排除间歇性问题。";
            }
        }

        private void database() {
            if (!fresh() || !readings.containsKey("poolUsage")) return;
            add("getDatabaseStatus", "Druid 连接池", "占用 " + value("poolUsage", readings.get("poolUsage"))
                    + "，活跃连接 " + readings.get("connections") + "，等待线程 " + readings.get("waiting"),
                    live.sample().databaseAt(), "database", null);
        }

        private String current(String key) {
            if (!fresh() || !readings.containsKey(key)) return null;
            String text = value(key, readings.get(key));
            if ("disk".equals(key)) {
                var volume = live.sample().server().disks().stream().filter(d -> d.total() > 0 && d.usable() >= 0)
                        .min(Comparator.comparingDouble(d -> (double) d.usable()/d.total())).orElse(null);
                if (volume != null) {
                    String root = volume.root().matches("[a-zA-Z]:.*") ? volume.root().substring(0, 2) + " " : "";
                    text = root + text + "，剩余 " + number(volume.usable()/1073741824.0) + " GiB";
                }
            }
            long at = "disk".equals(key) ? live.sample().diskAt()
                    : "poolUsage".equals(key) ? live.sample().databaseAt() : live.sample().sampledAt();
            add("getSystemStatus", METRICS.get(key), text, at, "metric", key);
            return text;
        }

        private void metric() {
            String key = Objects.requireNonNullElse(plan.metric(), "cpu");
            title = METRICS.getOrDefault(key, "指标") + " · " + plan.range();
            var text = current(key);
            summary = text == null ? "没有可用的最新采样。" : METRICS.get(key) + "当前为 " + text + "。";
            if (trend(key)) topic = key;
            if ("poolUsage".equals(key)) database();
            if (key.startsWith("redis")) serviceFact("redis");
            var event = alerts.latest("gcTimeDelta".equals(key) ? "gcRatio" : key, null, 0).orElse(null);
            tools.add("getAlertDetail");
            if (event != null && event.recoveredAt() == null) {
                alertFact(event);
                severity = event.severity();
                plan = plan.identified(event.id(), key, null);
                summary += "关联告警 #" + event.id() + " 尚未恢复。";
            }
            verification = "用同一时间范围复查趋势。缺失读数不按零值处理。";
        }

        private boolean trend(String key) {
            var series = history.series(key, plan.range());
            var stats = series.points().stream().map(OpsHistory.Point::value).filter(Objects::nonNull)
                    .mapToDouble(Double::doubleValue).summaryStatistics();
            String text = stats.getCount() == 0 ? "此范围无有效样本" : stats.getCount() + " 个有效点，平均 "
                    + value(key, stats.getAverage()) + "，峰值 " + value(key, stats.getMax()) + "，最低 " + value(key, stats.getMin());
            add("getMetricHistory", METRICS.get(key) + " · " + plan.range(), text, series.to(), "metric", key);
            return stats.getCount() > 0;
        }

        private void services() {
            title = "服务检查";
            summary = serviceFact(plan.target());
            if (live.services().stream().anyMatch(t -> (plan.target() == null || matches(plan.target(), t.key()))
                    && Set.of("UP","DOWN").contains(t.status()))) {
                topic = summary.contains("不可用") ? "service" : "baseline";
                if ("service".equals(topic)) severity = "WARN";
            }
            verification = "仅使用有效探测结果。未接入或过期均不能视为正常。";
        }

        private String serviceFact(String subject) {
            var targets = live.services().stream().filter(t -> subject == null ? !"NOT_CONFIGURED".equals(t.status())
                    : matches(subject, t.key())).toList();
            String text = targets.stream().map(t -> NAMES.getOrDefault(t.key(), "服务") + " "
                    + STATES.getOrDefault(t.status(), "未知") + (t.checks().isEmpty() || "UNKNOWN".equals(t.status()) ? ""
                    : "（" + reason(t.checks().get(0).reason()) + "）")).collect(Collectors.joining("，"));
            if (text.isEmpty()) text = "未找到对应服务的新鲜探测记录";
            long last = targets.stream().filter(t -> !t.checks().isEmpty()).mapToLong(t -> t.checks().get(0).checkedAt())
                    .max().orElse(now);
            add("getServiceStatus", "最新服务检查", text, last, "services", subject);
            return text;
        }

        private void performance() {
            String route = plan.endpoint();
            var view = performance.view(plan.range(), null, null);
            boolean errors = "errorRate".equals(plan.metric());
            boolean volume = "requests".equals(plan.metric());
            String rankingName = errors ? "错误率" : volume ? "请求量" : "P95";
            title = route == null ? "接口" + rankingName + "排行 · " + plan.range() : "接口分析 · " + plan.range();
            tools.add("getSlowApis");
            Comparator<OpsPerformance.Endpoint> byMetric = Comparator.comparingDouble(
                    e -> errors ? e.stats().errorRate() : volume ? e.stats().requests() : e.stats().p95());
            var ranking = view.ranking().stream().filter(e -> route == null || route.equals(e.method()+" "+e.route()))
                    .sorted(byMetric.reversed()).limit(3).toList();
            if (ranking.isEmpty()) {
                summary = "该时间段未找到匹配的接口请求，暂时无法判断。";
                plan = plan.endpoint(null);
                return;
            }
            for (var entry : ranking) {
                var stats = entry.stats();
                String name = entry.method()+" "+entry.route();
                add("getApiPerformance", name, "P95 " + stats.p95() + " ms，均值 " + number(stats.avgMs())
                        + " ms，" + stats.requests() + " 次，错误率 " + value("errorRate", stats.errorRate())
                        + "（系统 " + stats.systemErrors() + "、业务 " + stats.businessErrors() + "、拒绝 " + stats.denied() + "）"
                        + "，平均 SQL " + number(stats.sqlMsPerRequest()) + " ms", view.to(), "performance", name);
            }
            var top = ranking.get(0);
            var stats = top.stats();
            plan = plan.endpoint(top.method()+" "+top.route());
            String amount = errors ? value("errorRate", stats.errorRate()) : volume ? stats.requests()+" 次" : stats.p95()+" ms";
            summary = plan.endpoint() + " 的 " + rankingName + (route == null ? " 在本时段排名第一，为 " : " 为 ")
                    + amount + "，最长耗时 " + stats.maxMs() + " ms。";
            if (stats.requests() < 20) summary += "样本不足 20 次，结果可能受个别请求影响。";
            if (view.delayed() || view.dropped() > 0) summary += "统计存在延迟或丢失。";
            topic = stats.errorRate() > 0 ? "errorRate" : "POST /admin-api/infra/ops/agent/ask".equals(plan.endpoint())
                    ? "inference" : "p95";
            verification = "在相同接口与负载下复测 P95、错误率和 SQL 耗时，区分单次波动和持续变慢。";
            if (stats.worstTrace() != null)
                traceFact(stats.worstTrace(), null, "最长请求链路");
        }

        private void logQuery() {
            title = plan.trace() == null ? "日志检索 · " + plan.range() : "请求追踪";
            var result = logEvidence(plan.trace(), plan.trace() == null ? plan.category() : null, title);
            summary = facts.get(0).text();
            boolean lifecycle = !result.rows().isEmpty()
                    && result.rows().stream().allMatch(hit -> "alert".equals(hit.entry().category()));
            if (result.total() > 0) topic = lifecycle ? "alertLog" : "log";
            verification = lifecycle ? "按追踪 ID 对齐触发、观察和恢复时间。确认告警并不代表故障已恢复。"
                    : "核对链路中的异常类、业务码和时间。当前日志与归档的保留期限有限。";
        }

        private void traceFact(String trace, String category, String label) {
            if (trace != null && trace.matches("[0-9a-f]{32}")) logEvidence(trace, category, label);
        }

        private OpsLogSearch.Page logEvidence(String trace, String category, String label) {
            Long from = trace == null ? now - SPAN.get(plan.range()) * 1000 : null;
            var page = logs.search(new OpsLogSearch.Query(category, null, null, null, null,
                    trace, "all", null, from, now, 1, 10), false);
            String lines = page.rows().stream().map(hit -> {
                var e = hit.entry();
                return e.message() + (e.rootCause() == null ? "" : " " + e.rootCause().substring(e.rootCause().lastIndexOf('.')+1))
                        + (e.code() == null ? "" : " 业务码 " + e.code());
            }).distinct().limit(5).collect(Collectors.joining("、"));
            String text = "匹配 " + page.total() + " 条" + (lines.isEmpty() ? "" : "，近期记录含" + lines);
            if (page.partial() || page.skipped() > 0) text += "（仅部分日志可读）";
            add(trace == null ? "searchLogs" : "getTraceDetail", label, text,
                    page.rows().isEmpty() ? now : page.rows().get(0).entry().time(), "logs", trace == null ? category : trace);
            return page;
        }

        private void alertFact(Event event) {
            var ev = event.evidence();
            String text = "首次 " + stamp(event.startedAt()) + "，触发 " + stamp(ev.trigger().at()) + "，累计 "
                    + event.occurrences() + " 次异常。";
            text += "service".equals(ev.metric()) ? "连续 " + ev.policy().failures() + " 次失败，触发时"
                    + reason(ev.trigger().reason()) : "触发值 " + value(ev.metric(), ev.trigger().value())
                    + "，阈值 " + value(ev.metric(), ev.policy().threshold());
            if (ev.trigger().requests() > 0) text += "，该分钟 " + ev.trigger().requests() + " 次请求中 " + ev.trigger().errors() + " 次错误";
            add("getAlertDetail", "#" + event.id() + " " + ev.name() + " · " + name(event), text,
                    ev.trigger().at(), "alerts", String.valueOf(event.id()));
        }

        private void incident() {
            String key = "gcTimeDelta".equals(plan.metric()) ? "gcRatio" : plan.metric();
            String metric = key == null && plan.target() != null ? "service" : key;
            long since = plan.timed() ? now - SPAN.get(plan.range()) * 1000 : 0;
            tools.add("getAlertDetail");
            Event event = plan.incident() != null ? alerts.detail(plan.incident()).event()
                    : alerts.latest(metric, "service".equals(metric) ? plan.target() : null, since).orElse(null);
            if (event == null) {
                title = "未找到匹配的告警";
                summary = "现有记录不足以确认发生过该故障或已经恢复。";
                if (plan.target() != null) serviceFact(plan.target());
                if (plan.metric() != null && METRICS.containsKey(plan.metric())) current(plan.metric());
                return;
            }
            var ev = event.evidence();
            topic = ev.metric();
            plan = plan.identified(event.id(), topic, subject(event));
            title = (plan.intent() == Intent.RECOVERY ? "恢复核验" : "故障诊断") + " · #" + event.id();
            severity = event.severity();
            alertFact(event);
            String state = switch (event.state()) {
                case OPEN -> "尚未恢复";
                case ACKNOWLEDGED -> "已确认，尚未恢复";
                case RECOVERING -> "恢复观察中，尚未达到恢复条件";
                case RECOVERED -> "已于 " + stamp(event.recoveredAt()) + " 恢复";
            };
            summary = name(event) + " · " + ev.name() + "，" + state + "。";
            verification = "最近核验 " + stamp(ev.latest().at()) + "，连续正常 " + ev.healthy() + "/"
                    + ev.policy().recoveries() + (ev.policy().minimum() > 0 ? " 个有效分钟" : " 次") + "。";
            if (event.recoveredAt() == null) verification += "仍需等待自动恢复判定。";
            var newer = alerts.latest(topic, ev.subject(), 0).orElse(null);
            if (newer != null && newer.id() != event.id() && newer.startedAt() > event.startedAt()) {
                verification += "同一对象后来还发生过 #" + newer.id() + "，请另查该事件。";
                alertFact(newer);
            }
            add("checkRecovery", "恢复判定", state + "。" + verification, ev.latest().at(), "alerts", String.valueOf(event.id()));
            traceFact(ev.traceId(), "alert", "告警生命周期日志");
            if ("service".equals(topic)) {
                String status = serviceFact(ev.subject());
                verification += "当前探针显示 " + status + "。";
                if (ev.subject().equals("demoRedis")) serviceFact("redis");
                if (Set.of("mysql","demoRedis","redis").contains(ev.subject())) database();
            } else if (ev.trigger().requests() > 0) {
                traceFact(ev.trigger().requestTrace(), null, "触发分钟最慢请求");
            } else {
                String field = topic.equals("gcRatio") ? "gcTimeDelta" : topic;
                if (METRICS.containsKey(field)) {
                    current(field);
                    trend(field);
                }
                if ("poolUsage".equals(topic)) database();
            }
        }
    }

    private static boolean matches(String requested, String key) {
        return key.equals(requested) || ("redisAny".equals(requested) && Set.of("redis","demoRedis").contains(key));
    }
    private static String subject(Event e) {
        return "service".equals(e.evidence().metric()) ? e.evidence().subject() : null;
    }
    private static String name(Event e) {
        return NAMES.getOrDefault(e.evidence().subject(), e.evidence().subject());
    }
    private static String stamp(long at) { return TIME.format(Instant.ofEpochMilli(at)); }
    private static String number(double n) { return String.format(Locale.ROOT, "%.2f", n); }
    private static String value(String key, Number n) {
        return switch (key) {
            case "threads", "deadlocked", "blocked" -> number(n.doubleValue()) + " 个";
            case "gcTimeDelta", "p95" -> number(n.doubleValue()) + " ms";
            case "redisMemory" -> number(n.doubleValue()/1048576) + " MiB";
            default -> number(n.doubleValue()) + "%";
        };
    }
    private static String reason(String reason) {
        if (reason == null) return "无详情";
        return switch (reason) {
            case "TIMEOUT" -> "检查超时";
            case "CONNECTION_FAILED" -> "连接失败";
            case "INVALID_RESPONSE" -> "响应不符合预期";
            case "HTTP_ERROR" -> "HTTP 异常";
            case "OK" -> "检查通过";
            default -> "检查失败";
        };
    }
}
