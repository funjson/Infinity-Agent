-- 阶段八：Context Compaction Replacement History。
-- canonical Rollout 和原始 Transcript 永不删除；compaction_visible 只控制模型输入投影。
ALTER TABLE agent_transcript
    ADD COLUMN compaction_visible BOOLEAN NOT NULL DEFAULT TRUE
        AFTER history_visible;

CREATE INDEX idx_agent_transcript_compaction_projection
    ON agent_transcript(thread_id, history_visible, compaction_visible, sequence_no);

CREATE TABLE agent_context_compaction (
    compaction_id CHAR(36) NOT NULL,
    thread_id CHAR(36) NOT NULL,
    turn_id CHAR(36) NOT NULL,
    task_id CHAR(36) NOT NULL,
    task_attempt INT NOT NULL,
    compacted_through_sequence BIGINT NOT NULL,
    visible_head BIGINT NOT NULL,
    summary LONGTEXT NOT NULL,
    compaction_mode VARCHAR(20) NOT NULL,
    installed_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (compaction_id),
    UNIQUE KEY uk_agent_compaction_thread_cutoff(thread_id, compacted_through_sequence),
    INDEX idx_agent_compaction_thread_installed(thread_id, installed_at, compaction_id),
    CONSTRAINT fk_agent_compaction_thread
        FOREIGN KEY (thread_id) REFERENCES agent_thread(id),
    CONSTRAINT fk_agent_compaction_turn
        FOREIGN KEY (turn_id) REFERENCES agent_turn(id),
    CONSTRAINT fk_agent_compaction_task
        FOREIGN KEY (task_id) REFERENCES agent_task(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
