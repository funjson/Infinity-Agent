CREATE TABLE agent_context_snapshot (
    step_id CHAR(36) NOT NULL,
    thread_id CHAR(36) NOT NULL,
    turn_id CHAR(36) NOT NULL,
    task_id CHAR(36) NOT NULL,
    workspace_revision VARCHAR(512) NOT NULL,
    snapshot_hash CHAR(64) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (step_id),
    INDEX idx_agent_context_task_step (task_id, step_id),
    CONSTRAINT fk_agent_context_step
        FOREIGN KEY (step_id) REFERENCES agent_step(id),
    CONSTRAINT fk_agent_context_thread
        FOREIGN KEY (thread_id) REFERENCES agent_thread(id),
    CONSTRAINT fk_agent_context_turn
        FOREIGN KEY (turn_id) REFERENCES agent_turn(id),
    CONSTRAINT fk_agent_context_task
        FOREIGN KEY (task_id) REFERENCES agent_task(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE agent_context_section (
    step_id CHAR(36) NOT NULL,
    section_order INT NOT NULL,
    section_id VARCHAR(128) NOT NULL,
    comparison_state LONGTEXT NOT NULL,
    model_context LONGTEXT NOT NULL,
    section_hash CHAR(64) NOT NULL,
    PRIMARY KEY (step_id, section_order),
    UNIQUE KEY uk_agent_context_section_id (step_id, section_id),
    CONSTRAINT fk_agent_context_section_snapshot
        FOREIGN KEY (step_id) REFERENCES agent_context_snapshot(step_id)
        ON DELETE CASCADE,
    CONSTRAINT chk_agent_context_section_order
        CHECK (section_order >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
