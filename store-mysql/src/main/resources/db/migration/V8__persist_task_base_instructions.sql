-- Codex 把模型基础指令保存在 ModelInfo，并在 SessionMeta 中持久化以保持恢复语义。
-- Infinity 的 MySQL Task 快照保存等价正文，供跨 Java 进程恢复；这是 Infinity 工程适配，
-- 不表示 Codex 使用关系数据库保存该字段。基础指令属于可信配置，不是 API Key 或其他凭证。
ALTER TABLE agent_task
    ADD COLUMN model_base_instructions LONGTEXT NULL AFTER model_protocol;

-- V8 之前的任务没有可信基础指令正文。即使它具有 V7 的协议与能力字段，也不能根据
-- 当前模型配置补写 Prompt；将其标为不可恢复可防止恢复后静默改变模型约束。
UPDATE agent_task
SET model_protocol = 'LEGACY_UNAVAILABLE',
    model_base_instructions = 'legacy-unavailable';

ALTER TABLE agent_task
    MODIFY model_base_instructions LONGTEXT NOT NULL;
