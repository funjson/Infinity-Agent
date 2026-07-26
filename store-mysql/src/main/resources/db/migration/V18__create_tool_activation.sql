CREATE TABLE agent_tool_activation (
    thread_id BINARY(16) NOT NULL,
    tool_name VARCHAR(255) NOT NULL,
    source_step_id BINARY(16) NOT NULL,
    activated_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (thread_id, tool_name),
    KEY idx_tool_activation_source_step (thread_id, source_step_id),
    KEY idx_tool_activation_time (activated_at)
) ENGINE=InnoDB;
