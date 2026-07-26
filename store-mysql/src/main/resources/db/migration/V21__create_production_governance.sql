-- 阶段十二 Infinity 工程适配：租户配额、成本、安全审计和模型发布证据。
CREATE TABLE governance_task_reservation (
    task_id CHAR(36) PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    expires_at TIMESTAMP(6) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    INDEX idx_governance_reservation_tenant_expiry(tenant_id, expires_at)
) ENGINE=InnoDB;

CREATE TABLE governance_daily_usage (
    tenant_id VARCHAR(64) NOT NULL,
    usage_date DATE NOT NULL,
    input_tokens BIGINT NOT NULL DEFAULT 0,
    output_tokens BIGINT NOT NULL DEFAULT 0,
    cost_micros BIGINT NOT NULL DEFAULT 0,
    updated_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY(tenant_id, usage_date)
) ENGINE=InnoDB;

CREATE TABLE governance_usage_event (
    public_id CHAR(36) PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    provider_id VARCHAR(64) NOT NULL,
    model_id VARCHAR(128) NOT NULL,
    input_tokens BIGINT NOT NULL,
    output_tokens BIGINT NOT NULL,
    cost_micros BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    INDEX idx_governance_usage_tenant_created(tenant_id, created_at)
) ENGINE=InnoDB;

CREATE TABLE governance_audit (
    public_id CHAR(36) PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    thread_id CHAR(36),
    task_id CHAR(36),
    tool_call_id VARCHAR(255),
    event_type VARCHAR(96) NOT NULL,
    attributes_json JSON NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    INDEX idx_governance_audit_tenant_created(tenant_id, created_at),
    INDEX idx_governance_audit_task(task_id)
) ENGINE=InnoDB;

CREATE TABLE governance_evaluation (
    id CHAR(36) PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    suite_hash VARCHAR(128) NOT NULL,
    candidate_fingerprint VARCHAR(128) NOT NULL,
    passed BOOLEAN NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    INDEX idx_governance_eval_candidate(tenant_id, candidate_fingerprint)
) ENGINE=InnoDB;

CREATE TABLE governance_model_release (
    id CHAR(36) PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    candidate_fingerprint VARCHAR(128) NOT NULL,
    evidence_id CHAR(36) NOT NULL,
    rollout_percentage INT NOT NULL,
    active BOOLEAN NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    INDEX idx_governance_release_active(tenant_id, active, created_at)
) ENGINE=InnoDB;
