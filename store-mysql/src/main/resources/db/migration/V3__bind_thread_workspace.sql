ALTER TABLE agent_thread
    ADD COLUMN workspace_id VARCHAR(100) NOT NULL DEFAULT 'default' AFTER model_id,
    ADD COLUMN working_directory VARCHAR(1024) NOT NULL DEFAULT '.' AFTER workspace_id,
    ADD INDEX idx_agent_thread_workspace (workspace_id, updated_at);
