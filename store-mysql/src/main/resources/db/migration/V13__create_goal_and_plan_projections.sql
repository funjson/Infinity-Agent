-- Stage 7: current Goal and update_plan projections.
-- Canonical history remains in agent_rollout_record; these tables are replaceable query projections.

CREATE TABLE agent_thread_goal (
    thread_id CHAR(36) NOT NULL,
    goal_id CHAR(36) NOT NULL,
    revision BIGINT NOT NULL,
    objective LONGTEXT NOT NULL,
    goal_status VARCHAR(32) NOT NULL,
    token_budget BIGINT NULL,
    tokens_used BIGINT NOT NULL,
    time_used_seconds BIGINT NOT NULL,
    last_rollout_sequence BIGINT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (thread_id),
    UNIQUE KEY uk_agent_thread_goal_id (goal_id),
    INDEX idx_agent_thread_goal_continuation (goal_status, updated_at, thread_id),
    CONSTRAINT fk_agent_thread_goal_thread
        FOREIGN KEY (thread_id) REFERENCES agent_thread(id),
    CONSTRAINT fk_agent_thread_goal_rollout
        FOREIGN KEY (thread_id, last_rollout_sequence)
        REFERENCES agent_rollout_record(thread_id, thread_sequence),
    CONSTRAINT chk_agent_thread_goal_revision CHECK (revision > 0),
    CONSTRAINT chk_agent_thread_goal_status CHECK (
        goal_status IN (
            'ACTIVE', 'PAUSED', 'BLOCKED', 'USAGE_LIMITED',
            'BUDGET_LIMITED', 'COMPLETE'
        )
    ),
    CONSTRAINT chk_agent_thread_goal_budget CHECK (
        token_budget IS NULL OR token_budget > 0
    ),
    CONSTRAINT chk_agent_thread_goal_usage CHECK (
        tokens_used >= 0 AND time_used_seconds >= 0
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE agent_task_plan (
    task_id CHAR(36) NOT NULL,
    thread_id CHAR(36) NOT NULL,
    turn_id CHAR(36) NOT NULL,
    revision BIGINT NOT NULL,
    explanation LONGTEXT NULL,
    last_rollout_sequence BIGINT NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (task_id),
    INDEX idx_agent_task_plan_thread_turn (thread_id, turn_id),
    CONSTRAINT fk_agent_task_plan_task
        FOREIGN KEY (task_id) REFERENCES agent_task(id),
    CONSTRAINT fk_agent_task_plan_thread
        FOREIGN KEY (thread_id) REFERENCES agent_thread(id),
    CONSTRAINT fk_agent_task_plan_turn
        FOREIGN KEY (turn_id) REFERENCES agent_turn(id),
    CONSTRAINT fk_agent_task_plan_rollout
        FOREIGN KEY (thread_id, last_rollout_sequence)
        REFERENCES agent_rollout_record(thread_id, thread_sequence),
    CONSTRAINT chk_agent_task_plan_revision CHECK (revision > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE agent_task_plan_item (
    task_id CHAR(36) NOT NULL,
    position_no INT NOT NULL,
    step_text LONGTEXT NOT NULL,
    item_status VARCHAR(32) NOT NULL,
    PRIMARY KEY (task_id, position_no),
    CONSTRAINT fk_agent_task_plan_item_plan
        FOREIGN KEY (task_id) REFERENCES agent_task_plan(task_id) ON DELETE CASCADE,
    CONSTRAINT chk_agent_task_plan_item_position CHECK (position_no >= 0),
    CONSTRAINT chk_agent_task_plan_item_status CHECK (
        item_status IN ('PENDING', 'IN_PROGRESS', 'COMPLETED')
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
