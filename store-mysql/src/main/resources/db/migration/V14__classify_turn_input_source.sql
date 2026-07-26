-- 阶段七：区分用户显式 Turn 与 Codex 风格的内部上下文 Turn。
ALTER TABLE agent_turn
    ADD COLUMN input_kind VARCHAR(32) NOT NULL DEFAULT 'USER' AFTER status;
