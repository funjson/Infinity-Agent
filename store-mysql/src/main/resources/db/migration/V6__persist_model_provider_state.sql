-- 保存模型供应商要求在后续采样中原样回放的不透明状态。
-- 这是 Infinity 对多协议持久化的工程适配；正文继续使用 LONGTEXT，避免数据库解释供应商 JSON。
ALTER TABLE agent_transcript
    ADD COLUMN provider_id VARCHAR(128) NULL AFTER success,
    ADD COLUMN provider_protocol VARCHAR(64) NULL AFTER provider_id,
    ADD COLUMN provider_state_type VARCHAR(128) NULL AFTER provider_protocol,
    ADD COLUMN provider_state_replayable BOOLEAN NULL AFTER provider_state_type;

CREATE INDEX idx_agent_transcript_provider_state
    ON agent_transcript(thread_id, entry_type, sequence_no);
