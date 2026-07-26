-- Stage 5: durable approval requests and decisions.
CREATE TABLE agent_approval_request (
    id CHAR(36) NOT NULL,
    thread_id CHAR(36) NOT NULL,
    turn_id CHAR(36) NOT NULL,
    task_id CHAR(36) NOT NULL,
    task_attempt INT NOT NULL,
    step_id CHAR(36) NOT NULL,
    call_id VARCHAR(255) NOT NULL,
    tool_name VARCHAR(128) NOT NULL,
    arguments_hash CHAR(64) NOT NULL,
    workspace_revision VARCHAR(255) NOT NULL,
    permission_profile_fingerprint CHAR(64) NOT NULL,
    suggested_scope VARCHAR(24) NOT NULL,
    user_visible_summary TEXT NOT NULL,
    request_status VARCHAR(24) NOT NULL,
    decision_outcome VARCHAR(24) NULL,
    decision_scope VARCHAR(24) NULL,
    decided_by VARCHAR(200) NULL,
    decided_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_agent_approval_call (
        task_id, task_attempt, call_id, arguments_hash,
        workspace_revision, permission_profile_fingerprint
    ),
    INDEX idx_agent_approval_thread_status (thread_id, request_status, created_at),
    CONSTRAINT fk_agent_approval_thread
        FOREIGN KEY (thread_id) REFERENCES agent_thread(id),
    CONSTRAINT fk_agent_approval_turn
        FOREIGN KEY (turn_id) REFERENCES agent_turn(id),
    CONSTRAINT fk_agent_approval_task
        FOREIGN KEY (task_id) REFERENCES agent_task(id),
    CONSTRAINT fk_agent_approval_step
        FOREIGN KEY (step_id) REFERENCES agent_step(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE agent_approval_key (
    request_id CHAR(36) NOT NULL,
    key_order INT NOT NULL,
    key_namespace VARCHAR(100) NOT NULL,
    key_value TEXT NOT NULL,
    PRIMARY KEY (request_id, key_order),
    CONSTRAINT fk_agent_approval_key_request
        FOREIGN KEY (request_id) REFERENCES agent_approval_request(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE agent_approval_permission (
    request_id CHAR(36) NOT NULL,
    permission_order INT NOT NULL,
    permission_kind VARCHAR(48) NOT NULL,
    permission_action VARCHAR(100) NOT NULL,
    permission_resource TEXT NOT NULL,
    PRIMARY KEY (request_id, permission_order),
    CONSTRAINT fk_agent_approval_permission_request
        FOREIGN KEY (request_id) REFERENCES agent_approval_request(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
