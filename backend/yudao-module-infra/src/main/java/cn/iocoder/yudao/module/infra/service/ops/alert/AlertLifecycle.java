package cn.iocoder.yudao.module.infra.service.ops.alert;

import java.util.*;

/** One machine per (tenant, instance, rule, subject). All times come from observations, except user actions. */
public final class AlertLifecycle {
    private AlertLifecycle() {}

    public enum State { OPEN, ACKNOWLEDGED, RECOVERING, RECOVERED }
    public record Policy(double threshold, int seconds, int failures, int recoveries, int minimum) {
        public boolean valid(String metric) {
            boolean api = metric.equals("p95") || metric.equals("errorRate");
            boolean fixed = metric.equals("service") || metric.equals("deadlocked");
            return Double.isFinite(threshold) && threshold >= 0
                    && (fixed ? threshold == 0 : threshold > 0 && threshold <= (metric.equals("p95") ? 60000 : 100))
                    && seconds >= 0 && seconds <= 3600 && (!api && !fixed || seconds == 0)
                    && failures >= 1 && failures <= 60 && recoveries >= 2 && recoveries <= 60
                    && (api ? minimum > 0 && minimum <= 100000 : minimum == 0);
        }
    }
    public record Rule(long id, String name, String metric, String severity, Policy policy, long changedAt) {
        long maxGap() {
            return switch (metric) {
                case "p95", "errorRate" -> 60_000;
                case "disk" -> 85_000;
                case "poolUsage" -> 22_000;
                default -> 9_500;
            };
        }
    }
    public record Reading(long at, double value, String reason, long requests, long errors, String requestTrace) {}
    public record Step(String action, long at, double value) {}
    public record Evidence(String name, String metric, String subject, Policy policy, String traceId,
                           Reading first, Reading trigger, Reading latest, int healthy, List<Step> steps) {
        Evidence advance(Reading next, int count, String action, long time) {
            var history = steps;
            if (action != null) {
                history = new ArrayList<>(steps);
                history.add(new Step(action, time, next.value()));
            }
            return new Evidence(name, metric, subject, policy, traceId, first, trigger, next, count, history);
        }
    }
    public record Event(long id, long ruleId, String key, State state, String severity, long startedAt,
                        long lastSeenAt, int occurrences, Long acknowledgedBy, Long acknowledgedAt,
                        Long recoveredAt, Evidence evidence) {
        Event acknowledge(long actor, long when) {
            if (acknowledgedAt != null || recoveredAt != null) return this;
            var ev = evidence.advance(evidence.latest(), evidence.healthy(), "告警确认", when);
            return new Event(id, ruleId, key, state == State.OPEN ? State.ACKNOWLEDGED : state, severity,
                    startedAt, lastSeenAt, occurrences, actor, when, null, ev);
        }
    }

    record Observation(Reading first, long last, int count, String traceId) {}
    record Result(Observation pending, Event event, String action) {}

    static Result evaluate(Rule rule, String key, String subject, Reading input, Observation pending, Event active) {
        var p = active == null ? rule.policy() : active.evidence().policy();
        if (active != null && input.at() <= active.evidence().latest().at()
                || pending != null && input.at() <= pending.last()) {
            return new Result(pending, null, null);
        }
        if (!Double.isFinite(input.value()) || input.requests() < p.minimum()) {
            // Too little traffic is neither evidence of failure nor of recovery.
            return new Result(null, null, null);
        }
        boolean bad = input.value() > p.threshold();
        if (active == null) {
            if (!bad) return new Result(null, null, null);
            boolean begin = pending == null || input.at() - pending.last() > rule.maxGap()
                    || pending.first().at() < rule.changedAt();
            var obs = begin ? new Observation(input, input.at(), 1, UUID.randomUUID().toString().replace("-", ""))
                    : new Observation(pending.first(), input.at(), pending.count() + 1, pending.traceId());
            if (obs.count() < p.failures() || input.at() - obs.first().at() < p.seconds() * 1000L) {
                return new Result(obs, null, begin ? "异常观察" : null);
            }
            var ev = new Evidence(rule.name(), rule.metric(), subject, p, obs.traceId(), obs.first(), input,
                    input, 0, List.of(new Step("异常观察", obs.first().at(), obs.first().value()),
                                      new Step("告警触发", input.at(), input.value())));
            return new Result(null, new Event(0, rule.id(), key, State.OPEN, rule.severity(),
                    obs.first().at(), input.at(), obs.count(), null, null, null, ev), "告警触发");
        }
        var old = active.evidence();
        boolean gap = input.at() - old.latest().at() > rule.maxGap();
        int good = bad ? 0 : gap ? 1 : old.healthy() + 1;
        boolean closed = good >= p.recoveries();
        State state = closed ? State.RECOVERED : !bad ? State.RECOVERING
                : active.acknowledgedAt() == null ? State.OPEN : State.ACKNOWLEDGED;
        String action = closed ? "告警恢复" : bad ? (old.healthy() > 0 ? "告警复发" : null)
                : good == 1 ? "恢复观察" : null;
        var ev = old.advance(input, good, action, input.at());
        var next = new Event(active.id(), active.ruleId(), key, state, active.severity(), active.startedAt(),
                bad ? input.at() : active.lastSeenAt(), active.occurrences() + (bad ? 1 : 0),
                active.acknowledgedBy(), active.acknowledgedAt(), closed ? input.at() : null, ev);
        return new Result(null, next, action);
    }
}
