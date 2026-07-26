-- 阶段七：保留 Steer 是用户输入还是 Runtime 内部上下文的来源语义。
ALTER TABLE agent_input_queue
    ADD COLUMN input_kind VARCHAR(32) NOT NULL DEFAULT 'USER' AFTER task_attempt;
