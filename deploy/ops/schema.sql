-- Standalone operations schema. Apply only to the explicitly selected operations database.
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS infra_ops_metric_snapshot (
    id BIGINT NOT NULL AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL, instance_id VARCHAR(80) NOT NULL, sampled_at DATETIME(3) NOT NULL,
    interval_seconds INT UNSIGNED NOT NULL, metrics JSON NOT NULL,
    PRIMARY KEY (id), UNIQUE KEY uk_metric_time (tenant_id, instance_id, interval_seconds, sampled_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='主机及 JVM 定时指标与汇总';

CREATE TABLE IF NOT EXISTS infra_ops_database_snapshot (
    id BIGINT NOT NULL AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL, instance_id VARCHAR(80) NOT NULL, pool_id VARCHAR(80) NOT NULL,
    sampled_at DATETIME(3) NOT NULL, interval_seconds INT UNSIGNED NOT NULL, metrics JSON NOT NULL,
    PRIMARY KEY (id), UNIQUE KEY uk_pool_time (tenant_id, instance_id, pool_id, interval_seconds, sampled_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据库连接池采样';

CREATE TABLE IF NOT EXISTS infra_ops_service (
    id BIGINT NOT NULL AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL, instance_id VARCHAR(80) NOT NULL, name VARCHAR(100) NOT NULL,
    check_type VARCHAR(24) NOT NULL, target_ref VARCHAR(128) NOT NULL COMMENT '仅保存服务配置引用',
    timeout_ms INT UNSIGNED NOT NULL DEFAULT 2000, interval_seconds INT UNSIGNED NOT NULL DEFAULT 5,
    enabled BIT NOT NULL DEFAULT b'0', creator VARCHAR(64), updater VARCHAR(64),
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted BIT NOT NULL DEFAULT b'0',
    PRIMARY KEY (id), UNIQUE KEY uk_service (tenant_id, instance_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='被监控实例';

CREATE TABLE IF NOT EXISTS infra_ops_service_check (
    id BIGINT NOT NULL AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL, service_id BIGINT NOT NULL, checked_at DATETIME(3) NOT NULL,
    status VARCHAR(24) NOT NULL, latency_ms INT UNSIGNED, reason VARCHAR(500), trace_id VARCHAR(64),
    PRIMARY KEY (id), KEY ix_checks (tenant_id, service_id, checked_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='服务检查历史';

CREATE TABLE IF NOT EXISTS infra_ops_api_statistics (
    id BIGINT NOT NULL AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL, instance_id VARCHAR(80) NOT NULL, window_start DATETIME NOT NULL,
    method VARCHAR(12) NOT NULL, route VARCHAR(300) NOT NULL, requests BIGINT UNSIGNED NOT NULL,
    system_errors BIGINT UNSIGNED NOT NULL, business_errors BIGINT UNSIGNED NOT NULL,
    denied BIGINT UNSIGNED NOT NULL, slow_requests BIGINT UNSIGNED NOT NULL,
    total_ms BIGINT UNSIGNED NOT NULL, max_ms BIGINT UNSIGNED NOT NULL, histogram JSON NOT NULL,
    PRIMARY KEY (id), UNIQUE KEY uk_api_window (tenant_id, instance_id, window_start, method, route)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='接口分钟统计与延迟分布';

CREATE TABLE IF NOT EXISTS infra_ops_alert_rule (
    id BIGINT NOT NULL AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL, name VARCHAR(100) NOT NULL, metric VARCHAR(80) NOT NULL,
    severity VARCHAR(24) NOT NULL, conditions JSON NOT NULL, enabled BIT NOT NULL DEFAULT b'0',
    creator VARCHAR(64), updater VARCHAR(64), create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted BIT NOT NULL DEFAULT b'0',
    PRIMARY KEY (id), KEY ix_rule (tenant_id, metric, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='告警触发与恢复条件';

-- One transactional cursor per monitored instance. No raw request data or credentials.
CREATE TABLE IF NOT EXISTS infra_ops_alert_checkpoint (
    tenant_id BIGINT NOT NULL, instance_id VARCHAR(80) NOT NULL, progress JSON NOT NULL,
    evaluated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (tenant_id, instance_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='告警采样游标及连续性判断';

CREATE TABLE IF NOT EXISTS infra_ops_alert_event (
    id BIGINT NOT NULL AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL, rule_id BIGINT NOT NULL, instance_id VARCHAR(80) NOT NULL,
    event_key VARCHAR(128) NOT NULL, state VARCHAR(24) NOT NULL, severity VARCHAR(24) NOT NULL,
    started_at DATETIME(3) NOT NULL, last_seen_at DATETIME(3) NOT NULL, occurrences INT UNSIGNED NOT NULL DEFAULT 1,
    acknowledged_by BIGINT, acknowledged_at DATETIME(3), recovered_at DATETIME(3), evidence JSON NOT NULL,
    active_key VARCHAR(128) GENERATED ALWAYS AS (IF(recovered_at IS NULL, event_key, NULL)) STORED,
    PRIMARY KEY (id), UNIQUE KEY uk_open_event (tenant_id, rule_id, instance_id, active_key),
    KEY ix_event_time (tenant_id, state, started_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='故障事件与恢复记录';

CREATE TABLE IF NOT EXISTS infra_ops_diagnosis (
    id BIGINT NOT NULL AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL, alert_id BIGINT, request_id VARCHAR(64) NOT NULL,
    status VARCHAR(24) NOT NULL, evidence JSON NOT NULL, result JSON, creator VARCHAR(64),
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id), UNIQUE KEY uk_request (tenant_id, request_id),
    KEY ix_diagnosis (tenant_id, alert_id, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='脱敏诊断与依据';

CREATE TABLE IF NOT EXISTS infra_ops_report (
    id BIGINT NOT NULL AUTO_INCREMENT,
    tenant_id BIGINT NOT NULL, report_type VARCHAR(32) NOT NULL, schema_version INT UNSIGNED NOT NULL,
    title VARCHAR(120) NOT NULL, content JSON NOT NULL, sha256 CHAR(64) NOT NULL,
    creator VARCHAR(64), create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id), KEY ix_report (tenant_id, report_type, create_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='运维报告与完整性校验';
