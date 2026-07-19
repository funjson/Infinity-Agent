-- S4.1：将 Codex Active Turn 的单一活动任务、Steer 收件箱和任务 attempt
-- 映射为 MySQL 可恢复的一致性边界。

ALTER TABLE agent_thread
    ADD COLUMN active_task_id CHAR(36) NULL AFTER working_directory,
    ADD UNIQUE KEY uk_agent_thread_active_task (active_task_id);

-- 先把历史活动任务写入临时唯一表。若同一 Thread 已经存在两个非终态 Task，主键
-- 冲突会让 Flyway 直接停止迁移，避免静默挑选其中一个而丢失 Active Turn 事实。
CREATE TEMPORARY TABLE migration_v5_active_task_guard (
    thread_id CHAR(36) NOT NULL PRIMARY KEY,
    task_id CHAR(36) NOT NULL
);

INSERT INTO migration_v5_active_task_guard (thread_id, task_id)
SELECT task_record.thread_id, task_record.id
FROM agent_task task_record
WHERE task_record.status NOT IN (
    'COMPLETED', 'ABORTED', 'RECONCILIATION_REQUIRED', 'FAILED', 'CANCELLED'
);

UPDATE agent_thread thread_record
LEFT JOIN migration_v5_active_task_guard active_task
    ON active_task.thread_id = thread_record.id
SET thread_record.active_task_id = active_task.task_id;

DROP TEMPORARY TABLE migration_v5_active_task_guard;

ALTER TABLE agent_thread
    ADD CONSTRAINT fk_agent_thread_active_task
        FOREIGN KEY (active_task_id) REFERENCES agent_task(id);

ALTER TABLE agent_transcript
    ADD COLUMN task_attempt INT NULL AFTER task_id,
    ADD INDEX idx_agent_transcript_task_attempt (task_id, task_attempt, sequence_no);

UPDATE agent_transcript transcript_record
JOIN agent_task task_record ON task_record.id = transcript_record.task_id
LEFT JOIN agent_step step_record ON step_record.id = transcript_record.step_id
SET transcript_record.task_attempt = COALESCE(step_record.task_attempt, task_record.attempt);

ALTER TABLE agent_transcript
    MODIFY task_attempt INT NOT NULL;

ALTER TABLE agent_tool_execution
    ADD COLUMN task_attempt INT NULL AFTER task_id,
    ADD INDEX idx_agent_tool_task_attempt (task_id, task_attempt, call_index);

UPDATE agent_tool_execution tool_record
JOIN agent_step step_record ON step_record.id = tool_record.step_id
SET tool_record.task_attempt = step_record.task_attempt;

ALTER TABLE agent_tool_execution
    MODIFY task_attempt INT NOT NULL;

ALTER TABLE agent_item
    ADD COLUMN task_attempt INT NULL AFTER task_id,
    ADD INDEX idx_agent_item_task_attempt (task_id, task_attempt, sequence_no);

UPDATE agent_item item_record
JOIN agent_task task_record ON task_record.id = item_record.task_id
LEFT JOIN agent_step step_record ON step_record.id = item_record.step_id
SET item_record.task_attempt = COALESCE(step_record.task_attempt, task_record.attempt)
WHERE item_record.task_id IS NOT NULL;

ALTER TABLE agent_input_queue
    ADD COLUMN target_task_id CHAR(36) NULL AFTER target_turn_id,
    ADD COLUMN task_attempt INT NULL AFTER target_task_id,
    ADD COLUMN processing_status VARCHAR(16) NOT NULL DEFAULT 'PENDING' AFTER trigger_turn,
    ADD COLUMN claimed_at TIMESTAMP(6) NULL AFTER processing_status,
    ADD COLUMN applied_at TIMESTAMP(6) NULL AFTER claimed_at,
    ADD INDEX idx_agent_input_task_status_sequence (
        target_task_id, task_attempt, processing_status, sequence_no
    ),
    ADD CONSTRAINT chk_agent_input_status
        CHECK (processing_status IN ('PENDING', 'CLAIMED', 'APPLIED'));

UPDATE agent_input_queue input_record
JOIN agent_task task_record ON task_record.turn_id = input_record.target_turn_id
SET input_record.target_task_id = task_record.id,
    input_record.task_attempt = task_record.attempt;

-- MySQL 在同一个 ALTER TABLE 中会先校验新增约束名称，因此不能在一条语句中
-- 删除并重建同名外键。先单独删除 V2 的可空 Turn 外键，再收紧列并恢复约束。
ALTER TABLE agent_input_queue
    DROP FOREIGN KEY fk_agent_input_target_turn;

ALTER TABLE agent_input_queue
    MODIFY target_turn_id CHAR(36) NOT NULL,
    MODIFY target_task_id CHAR(36) NOT NULL,
    MODIFY task_attempt INT NOT NULL,
    ADD CONSTRAINT fk_agent_input_target_turn
        FOREIGN KEY (target_turn_id) REFERENCES agent_turn(id),
    ADD CONSTRAINT fk_agent_input_target_task
        FOREIGN KEY (target_task_id) REFERENCES agent_task(id),
    ADD CONSTRAINT chk_agent_input_attempt CHECK (task_attempt > 0);
