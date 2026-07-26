-- 阶段十二 Infinity 工程适配：把租户边界固定到 Thread 聚合，避免应用层旁路映射。
ALTER TABLE agent_thread
    ADD COLUMN tenant_id VARCHAR(64) NOT NULL DEFAULT 'default' AFTER id;

CREATE INDEX idx_agent_thread_tenant_updated
    ON agent_thread(tenant_id, updated_at);
