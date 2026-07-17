CREATE TABLE agent_thread (
    id CHAR(36) NOT NULL,
    provider_id VARCHAR(100) NOT NULL,
    model_id VARCHAR(200) NOT NULL,
    status VARCHAR(32) NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    INDEX idx_agent_thread_status_updated (status, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE agent_turn (
    id CHAR(36) NOT NULL,
    thread_id CHAR(36) NOT NULL,
    sequence_no BIGINT NOT NULL,
    status VARCHAR(32) NOT NULL,
    user_input LONGTEXT NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_agent_turn_thread_sequence (thread_id, sequence_no),
    CONSTRAINT fk_agent_turn_thread
        FOREIGN KEY (thread_id) REFERENCES agent_thread(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE agent_item (
    sequence_no BIGINT NOT NULL AUTO_INCREMENT,
    public_id CHAR(36) NOT NULL,
    thread_id CHAR(36) NOT NULL,
    turn_id CHAR(36) NOT NULL,
    item_type VARCHAR(64) NOT NULL,
    payload JSON NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (sequence_no),
    UNIQUE KEY uk_agent_item_public_id (public_id),
    INDEX idx_agent_item_thread_sequence (thread_id, sequence_no),
    CONSTRAINT fk_agent_item_thread
        FOREIGN KEY (thread_id) REFERENCES agent_thread(id),
    CONSTRAINT fk_agent_item_turn
        FOREIGN KEY (turn_id) REFERENCES agent_turn(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
