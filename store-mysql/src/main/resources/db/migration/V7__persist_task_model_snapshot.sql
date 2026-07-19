-- Codex 在 TurnContext 中冻结 ModelInfo 与 Model Provider。Infinity 为跨 Java 进程恢复，
-- 在 Task 聚合中持久化不含 API Key、客户端或原始凭证的模型执行契约；这是 Infinity 工程适配。
ALTER TABLE agent_task
    ADD COLUMN model_protocol VARCHAR(64) NULL AFTER model_id,
    ADD COLUMN model_function_tools BOOLEAN NULL AFTER model_protocol,
    ADD COLUMN model_parallel_tool_calls BOOLEAN NULL AFTER model_function_tools,
    ADD COLUMN model_strict_tool_schema BOOLEAN NULL AFTER model_parallel_tool_calls,
    ADD COLUMN model_reasoning_state_replay BOOLEAN NULL AFTER model_strict_tool_schema,
    ADD COLUMN model_protocol_profile_fingerprint VARCHAR(128) NULL
        AFTER model_reasoning_state_replay,
    ADD COLUMN model_provider_route_fingerprint VARCHAR(128) NULL
        AFTER model_protocol_profile_fingerprint;

-- V7 之前只有聚合 configuration_fingerprint，无法无损反推出协议、四个能力位与两个路由指纹。
-- 旧任务必须被明确标成不可恢复，不能用迁移时的当前配置猜测并继续调用供应商。
UPDATE agent_task
SET model_protocol = 'LEGACY_UNAVAILABLE',
    model_function_tools = FALSE,
    model_parallel_tool_calls = FALSE,
    model_strict_tool_schema = FALSE,
    model_reasoning_state_replay = FALSE,
    model_protocol_profile_fingerprint = 'legacy-unavailable',
    model_provider_route_fingerprint = 'legacy-unavailable';

ALTER TABLE agent_task
    MODIFY model_protocol VARCHAR(64) NOT NULL,
    MODIFY model_function_tools BOOLEAN NOT NULL,
    MODIFY model_parallel_tool_calls BOOLEAN NOT NULL,
    MODIFY model_strict_tool_schema BOOLEAN NOT NULL,
    MODIFY model_reasoning_state_replay BOOLEAN NOT NULL,
    MODIFY model_protocol_profile_fingerprint VARCHAR(128) NOT NULL,
    MODIFY model_provider_route_fingerprint VARCHAR(128) NOT NULL;
