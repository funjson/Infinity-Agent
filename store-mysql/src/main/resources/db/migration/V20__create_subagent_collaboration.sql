-- 阶段十一：Codex 根 Agent 树、子代理身份、执行许可和持久化 Mailbox。
CREATE TABLE agent_collaboration_root (
    root_thread_id CHAR(36) PRIMARY KEY,
    total_agents INT NOT NULL DEFAULT 0,
    active_executions INT NOT NULL DEFAULT 0,
    updated_at TIMESTAMP(6) NOT NULL
) ENGINE=InnoDB;

CREATE TABLE agent_subagent (
    thread_id CHAR(36) PRIMARY KEY,
    root_thread_id CHAR(36) NOT NULL,
    parent_thread_id CHAR(36) NOT NULL,
    canonical_path VARCHAR(512) NOT NULL,
    task_name VARCHAR(64) NOT NULL,
    depth INT NOT NULL,
    workspace_id VARCHAR(128) NOT NULL,
    working_directory VARCHAR(1024) NOT NULL,
    status VARCHAR(32) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_agent_subagent_path UNIQUE(root_thread_id, canonical_path),
    INDEX idx_agent_subagent_parent(parent_thread_id),
    INDEX idx_agent_subagent_root_status(root_thread_id, status)
) ENGINE=InnoDB;

CREATE TABLE agent_subagent_execution (
    thread_id CHAR(36) PRIMARY KEY,
    root_thread_id CHAR(36) NOT NULL,
    acquired_at TIMESTAMP(6) NOT NULL,
    INDEX idx_subagent_execution_root(root_thread_id)
) ENGINE=InnoDB;

CREATE TABLE agent_mailbox (
    sequence_no BIGINT AUTO_INCREMENT PRIMARY KEY,
    public_id CHAR(36) NOT NULL,
    root_thread_id CHAR(36) NOT NULL,
    sender_thread_id CHAR(36) NOT NULL,
    target_thread_id CHAR(36) NOT NULL,
    message_kind VARCHAR(32) NOT NULL,
    content LONGTEXT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT uk_agent_mailbox_public UNIQUE(public_id),
    INDEX idx_agent_mailbox_target_sequence(target_thread_id, sequence_no)
) ENGINE=InnoDB;
