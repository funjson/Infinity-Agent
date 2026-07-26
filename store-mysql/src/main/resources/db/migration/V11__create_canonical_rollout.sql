-- Stage 6: canonical Rollout and replay projections.
-- Existing Threads predate a unified event order and therefore remain LEGACY_PROJECTION.
ALTER TABLE agent_thread
    ADD COLUMN rollout_mode VARCHAR(32) NOT NULL DEFAULT 'LEGACY_PROJECTION',
    ADD COLUMN rollout_head_sequence BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN history_revision BIGINT NOT NULL DEFAULT 0;

CREATE TABLE agent_rollout_record (
    thread_id CHAR(36) NOT NULL,
    thread_sequence BIGINT NOT NULL,
    event_id CHAR(36) NOT NULL,
    turn_id CHAR(36) NULL,
    task_id CHAR(36) NULL,
    step_id CHAR(36) NULL,
    tool_execution_id CHAR(36) NULL,
    origin_task_attempt INT NOT NULL,
    record_type VARCHAR(40) NOT NULL,
    schema_version INT NOT NULL,
    payload_type VARCHAR(100) NOT NULL,
    payload_version INT NOT NULL,
    payload_content LONGTEXT NULL,
    payload_sha256 CHAR(64) NULL,
    rollback_num_turns INT NULL,
    rollback_previous_revision BIGINT NULL,
    rollback_new_revision BIGINT NULL,
    rollback_reason_code VARCHAR(100) NULL,
    created_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (thread_id, thread_sequence),
    UNIQUE KEY uk_agent_rollout_event (event_id),
    INDEX idx_agent_rollout_turn (thread_id, turn_id, thread_sequence),
    CONSTRAINT fk_agent_rollout_thread
        FOREIGN KEY (thread_id) REFERENCES agent_thread(id),
    CONSTRAINT chk_agent_rollout_sequence CHECK (thread_sequence > 0),
    CONSTRAINT chk_agent_rollout_attempt CHECK (origin_task_attempt >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

ALTER TABLE agent_transcript
    ADD COLUMN rollout_sequence BIGINT NULL,
    ADD COLUMN history_revision BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN history_visible BOOLEAN NOT NULL DEFAULT TRUE,
    ADD INDEX idx_agent_transcript_visible (
        thread_id, history_visible, sequence_no
    );

ALTER TABLE agent_item
    ADD COLUMN rollout_sequence BIGINT NULL;

CREATE TABLE agent_replay_checkpoint (
    checkpoint_id CHAR(36) NOT NULL,
    thread_id CHAR(36) NOT NULL,
    through_sequence BIGINT NOT NULL,
    projection_version INT NOT NULL,
    projection_hash CHAR(64) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (checkpoint_id),
    UNIQUE KEY uk_agent_checkpoint_thread_sequence (
        thread_id, through_sequence, projection_version
    ),
    CONSTRAINT fk_agent_checkpoint_thread
        FOREIGN KEY (thread_id) REFERENCES agent_thread(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- The Outbox contains only client-safe Agent Item references; canonical payloads are never exposed.
CREATE TABLE agent_event_outbox (
    event_id CHAR(36) NOT NULL,
    thread_id CHAR(36) NOT NULL,
    item_sequence BIGINT NOT NULL,
    delivery_status VARCHAR(24) NOT NULL,
    delivery_attempt INT NOT NULL DEFAULT 0,
    available_at TIMESTAMP(6) NOT NULL,
    claimed_by VARCHAR(128) NULL,
    claimed_at TIMESTAMP(6) NULL,
    published_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (event_id),
    INDEX idx_agent_outbox_pending (delivery_status, available_at, item_sequence),
    CONSTRAINT fk_agent_outbox_thread
        FOREIGN KEY (thread_id) REFERENCES agent_thread(id),
    CONSTRAINT fk_agent_outbox_item
        FOREIGN KEY (item_sequence) REFERENCES agent_item(sequence_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
