-- 工作区修订只属于真实模型采样 Step 的世界状态事实。
-- 删除 Task 创建阶段预捕获但后续从未参与执行或恢复裁决的重复字段。
ALTER TABLE agent_task
    DROP COLUMN initial_workspace_revision;
