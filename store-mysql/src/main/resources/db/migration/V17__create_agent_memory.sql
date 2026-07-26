CREATE TABLE agent_memory_candidate (
    candidate_id BINARY(16) NOT NULL,
    thread_id BINARY(16) NOT NULL,
    task_id BINARY(16) NOT NULL,
    candidate_status VARCHAR(32) NOT NULL,
    attempt INT NOT NULL DEFAULT 0,
    lease_owner VARCHAR(255) NULL,
    lease_expires_at TIMESTAMP(6) NULL,
    raw_memory LONGTEXT NULL,
    rollout_summary TEXT NULL,
    rollout_slug VARCHAR(255) NULL,
    source_citation VARCHAR(1024) NULL,
    created_at TIMESTAMP(6) NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (candidate_id),
    UNIQUE KEY uk_memory_candidate_task (task_id),
    KEY idx_memory_candidate_claim (candidate_status, lease_expires_at, created_at)
) ENGINE=InnoDB;

CREATE TABLE agent_memory_consolidation_lease (
    singleton_id TINYINT NOT NULL,
    lease_owner VARCHAR(255) NULL,
    lease_expires_at TIMESTAMP(6) NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (singleton_id),
    CONSTRAINT ck_memory_consolidation_singleton CHECK (singleton_id = 1)
) ENGINE=InnoDB;

INSERT INTO agent_memory_consolidation_lease (
    singleton_id, lease_owner, lease_expires_at, updated_at
) VALUES (1, NULL, NULL, CURRENT_TIMESTAMP(6));

CREATE TABLE agent_memory_summary (
    singleton_id TINYINT NOT NULL,
    summary LONGTEXT NOT NULL,
    revision BIGINT NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (singleton_id),
    CONSTRAINT ck_memory_summary_singleton CHECK (singleton_id = 1)
) ENGINE=InnoDB;

CREATE TABLE agent_memory_document (
    memory_id BINARY(16) NOT NULL,
    title VARCHAR(512) NOT NULL,
    summary TEXT NOT NULL,
    detail LONGTEXT NOT NULL,
    memory_status VARCHAR(32) NOT NULL,
    revision BIGINT NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (memory_id),
    KEY idx_memory_document_status (memory_status, updated_at)
) ENGINE=InnoDB;

CREATE TABLE agent_memory_citation (
    memory_id BINARY(16) NOT NULL,
    ordinal_no INT NOT NULL,
    source_citation VARCHAR(1024) NOT NULL,
    PRIMARY KEY (memory_id, ordinal_no),
    CONSTRAINT fk_memory_citation_document
        FOREIGN KEY (memory_id) REFERENCES agent_memory_document(memory_id)
        ON DELETE CASCADE
) ENGINE=InnoDB;
