CREATE TABLE agent_task (
    id CHAR(36) NOT NULL,
    thread_id CHAR(36) NOT NULL,
    turn_id CHAR(36) NOT NULL,
    task_kind VARCHAR(32) NOT NULL,
    status VARCHAR(40) NOT NULL,
    provider_id VARCHAR(100) NOT NULL,
    model_id VARCHAR(200) NOT NULL,
    max_steps INT NOT NULL,
    max_output_tokens INT NOT NULL,
    parallel_tool_calls BOOLEAN NOT NULL,
    configuration_fingerprint CHAR(64) NOT NULL,
    initial_workspace_revision VARCHAR(512) NOT NULL,
    attempt INT NOT NULL,
    last_completed_step INT NOT NULL DEFAULT 0,
    lease_owner VARCHAR(200) NULL,
    lease_expires_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_agent_task_turn (turn_id),
    INDEX idx_agent_task_thread_created (thread_id, created_at),
    INDEX idx_agent_task_recovery (status, lease_expires_at, created_at),
    INDEX idx_agent_task_thread_lease (thread_id, lease_expires_at),
    CONSTRAINT fk_agent_task_thread
        FOREIGN KEY (thread_id) REFERENCES agent_thread(id),
    CONSTRAINT fk_agent_task_turn
        FOREIGN KEY (turn_id) REFERENCES agent_turn(id),
    CONSTRAINT chk_agent_task_limits
        CHECK (max_steps > 0 AND max_output_tokens > 0 AND attempt > 0 AND last_completed_step >= 0),
    CONSTRAINT chk_agent_task_lease
        CHECK ((lease_owner IS NULL AND lease_expires_at IS NULL)
            OR (lease_owner IS NOT NULL AND lease_expires_at IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE agent_step (
    id CHAR(36) NOT NULL,
    task_id CHAR(36) NOT NULL,
    sequence_no INT NOT NULL,
    task_attempt INT NOT NULL,
    status VARCHAR(32) NOT NULL,
    snapshot_fingerprint CHAR(64) NOT NULL,
    tool_catalog_hash CHAR(64) NOT NULL,
    world_state_hash CHAR(64) NOT NULL,
    workspace_revision VARCHAR(512) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_agent_step_task_sequence_attempt (task_id, sequence_no, task_attempt),
    INDEX idx_agent_step_task_status (task_id, status, sequence_no),
    CONSTRAINT fk_agent_step_task
        FOREIGN KEY (task_id) REFERENCES agent_task(id),
    CONSTRAINT chk_agent_step_sequence
        CHECK (sequence_no > 0 AND task_attempt > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE agent_transcript (
    sequence_no BIGINT NOT NULL AUTO_INCREMENT,
    public_id CHAR(36) NOT NULL,
    thread_id CHAR(36) NOT NULL,
    turn_id CHAR(36) NOT NULL,
    task_id CHAR(36) NOT NULL,
    step_id CHAR(36) NULL,
    entry_type VARCHAR(40) NOT NULL,
    call_id VARCHAR(255) NULL,
    tool_name VARCHAR(255) NULL,
    success BOOLEAN NULL,
    content LONGTEXT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (sequence_no),
    UNIQUE KEY uk_agent_transcript_public_id (public_id),
    INDEX idx_agent_transcript_thread_sequence (thread_id, sequence_no),
    INDEX idx_agent_transcript_task_sequence (task_id, sequence_no),
    INDEX idx_agent_transcript_step_sequence (step_id, sequence_no),
    CONSTRAINT fk_agent_transcript_thread
        FOREIGN KEY (thread_id) REFERENCES agent_thread(id),
    CONSTRAINT fk_agent_transcript_turn
        FOREIGN KEY (turn_id) REFERENCES agent_turn(id),
    CONSTRAINT fk_agent_transcript_task
        FOREIGN KEY (task_id) REFERENCES agent_task(id),
    CONSTRAINT fk_agent_transcript_step
        FOREIGN KEY (step_id) REFERENCES agent_step(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE agent_tool_execution (
    id CHAR(36) NOT NULL,
    thread_id CHAR(36) NOT NULL,
    turn_id CHAR(36) NOT NULL,
    task_id CHAR(36) NOT NULL,
    step_id CHAR(36) NOT NULL,
    call_index INT NOT NULL,
    call_id VARCHAR(255) NOT NULL,
    tool_name VARCHAR(255) NOT NULL,
    -- Preserve the provider payload verbatim. Invalid JSON must become a model-visible
    -- tool-argument error, not a storage-layer failure.
    arguments_json LONGTEXT NOT NULL,
    arguments_hash CHAR(64) NOT NULL,
    snapshot_fingerprint CHAR(64) NOT NULL,
    workspace_revision VARCHAR(512) NOT NULL,
    retry_mode VARCHAR(40) NOT NULL,
    status VARCHAR(32) NOT NULL,
    attempt INT NOT NULL,
    success BOOLEAN NULL,
    output LONGTEXT NULL,
    error_code VARCHAR(100) NULL,
    error_message TEXT NULL,
    failure_kind VARCHAR(40) NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_agent_tool_task_call (task_id, call_id),
    INDEX idx_agent_tool_task_order (task_id, call_index),
    INDEX idx_agent_tool_recovery (task_id, status),
    CONSTRAINT fk_agent_tool_thread
        FOREIGN KEY (thread_id) REFERENCES agent_thread(id),
    CONSTRAINT fk_agent_tool_turn
        FOREIGN KEY (turn_id) REFERENCES agent_turn(id),
    CONSTRAINT fk_agent_tool_task
        FOREIGN KEY (task_id) REFERENCES agent_task(id),
    CONSTRAINT fk_agent_tool_step
        FOREIGN KEY (step_id) REFERENCES agent_step(id),
    CONSTRAINT chk_agent_tool_attempt
        CHECK (call_index >= 0 AND attempt > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE agent_input_queue (
    sequence_no BIGINT NOT NULL AUTO_INCREMENT,
    public_id CHAR(36) NOT NULL,
    thread_id CHAR(36) NOT NULL,
    target_turn_id CHAR(36) NULL,
    content LONGTEXT NOT NULL,
    trigger_turn BOOLEAN NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (sequence_no),
    UNIQUE KEY uk_agent_input_public_id (public_id),
    INDEX idx_agent_input_thread_target_sequence (thread_id, target_turn_id, sequence_no),
    CONSTRAINT fk_agent_input_thread
        FOREIGN KEY (thread_id) REFERENCES agent_thread(id),
    CONSTRAINT fk_agent_input_target_turn
        FOREIGN KEY (target_turn_id) REFERENCES agent_turn(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE agent_item
    ADD COLUMN task_id CHAR(36) NULL AFTER turn_id,
    ADD COLUMN step_id CHAR(36) NULL AFTER task_id,
    ADD INDEX idx_agent_item_task_sequence (task_id, sequence_no),
    ADD INDEX idx_agent_item_step_sequence (step_id, sequence_no),
    ADD CONSTRAINT fk_agent_item_task
        FOREIGN KEY (task_id) REFERENCES agent_task(id),
    ADD CONSTRAINT fk_agent_item_step
        FOREIGN KEY (step_id) REFERENCES agent_step(id);
