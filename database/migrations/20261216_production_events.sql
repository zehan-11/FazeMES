-- Enable fazemes.events.enabled only after applying this additive migration.
CREATE TABLE IF NOT EXISTS mes_pro_event (
    event_id VARCHAR(100) PRIMARY KEY,
    tenant_id BIGINT NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    work_order_id BIGINT NOT NULL,
    source_code VARCHAR(128),
    quantity DECIMAL(30,6),
    qualified DECIMAL(30,6),
    rejected DECIMAL(30,6),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    attempts INT NOT NULL DEFAULT 0,
    next_attempt DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    sent_at DATETIME(3),
    KEY idx_event_delivery (sent_at, next_attempt),
    KEY idx_event_order (tenant_id, work_order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_pro_notification (
    event_id VARCHAR(100) NOT NULL,
    kind VARCHAR(32) NOT NULL,
    tenant_id BIGINT NOT NULL,
    work_order_id BIGINT NOT NULL,
    message VARCHAR(512) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (event_id, kind),
    KEY idx_notice_order (tenant_id, work_order_id, created_at),
    KEY idx_notice_recent (tenant_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
