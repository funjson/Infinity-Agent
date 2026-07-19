package dev.infinityagent.runtime.api;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.model.TaskModelSnapshot;
import dev.infinityagent.domain.task.AgentStep;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.domain.task.StepStatus;
import dev.infinityagent.domain.task.TaskStatus;
import dev.infinityagent.domain.transcript.AgentItemType;
import dev.infinityagent.domain.turn.AgentTurn;
import dev.infinityagent.domain.workspace.WorkspaceRef;
import dev.infinityagent.model.info.ModelCapabilities;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.model.protocol.ModelProtocol;
import dev.infinityagent.runtime.step.TurnContextSnapshot;
import dev.infinityagent.runtime.step.WorldStateDiff;
import dev.infinityagent.runtime.step.WorldStateSectionSnapshot;
import dev.infinityagent.runtime.step.WorldStateSnapshot;
import dev.infinityagent.runtime.store.InMemoryAgentStateStore;
import dev.infinityagent.runtime.store.ActiveTaskCreation;
import dev.infinityagent.runtime.store.ItemWrite;
import dev.infinityagent.runtime.store.ModelStepPreparation;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 在无测试框架环境中验证阶段四世界状态差异与步骤快照恢复语义。
 */
public final class ContextHarnessAcceptanceMain {
    private static int passed;

    /**
     * 工具类不允许创建实例。
     */
    private ContextHarnessAcceptanceMain() {
    }

    /**
     * 执行首步全量注入、后续差异、删除分区、持久化恢复和工作区绑定验收。
     *
     * @param arguments 未使用的命令行参数
     */
    public static void main(String[] arguments) {
        run("首个步骤注入完整世界状态", ContextHarnessAcceptanceMain::initialDiffIsFull);
        run("未变化世界状态不重复注入", ContextHarnessAcceptanceMain::unchangedDiffIsEmpty);
        run("变化和删除分区按稳定标识表达", ContextHarnessAcceptanceMain::changedAndRemovedSections);
        run("步骤精确快照能够持久化恢复", ContextHarnessAcceptanceMain::snapshotPersistence);
        run("轮次上下文保留工作区绑定", ContextHarnessAcceptanceMain::turnContextKeepsWorkspace);
        System.out.println("S4 CONTEXT HARNESS 验收通过：" + passed + " 个用例");
    }

    /**
     * 执行一个验收用例并输出稳定结果。
     */
    private static void run(String name, Runnable test) {
        test.run();
        passed++;
        System.out.println("PASS  " + name);
    }

    /**
     * 验证没有旧快照时所有分区都进入首个模型请求。
     */
    private static void initialDiffIsFull() {
        WorldStateSnapshot current = snapshot("r1", "规则一", "main");
        WorldStateDiff diff = current.diffFrom(null);
        assertTrue(diff.initial(), "首步差异必须标记为初始快照");
        assertEquals(List.of("project-instructions", "git-status"), diff.changedSectionIds(),
                "首步分区顺序错误");
        assertTrue(diff.modelContext().contains("规则一"), "首步上下文缺少项目指令");
        assertTrue(diff.modelContext().contains("main"), "首步上下文缺少 Git 状态");
    }

    /**
     * 验证两个完全一致的世界状态不会生成重复上下文消息。
     */
    private static void unchangedDiffIsEmpty() {
        WorldStateSnapshot previous = snapshot("r1", "规则一", "main");
        WorldStateSnapshot current = snapshot("r1", "规则一", "main");
        WorldStateDiff diff = current.diffFrom(previous);
        assertTrue(diff.isEmpty(), "未变化世界状态不应重复注入");
        assertEquals("", diff.modelContext(), "未变化差异仍包含模型文本");
    }

    /**
     * 验证修改分区明确替换旧上下文，删除分区产生明确撤销标记。
     */
    private static void changedAndRemovedSections() {
        WorldStateSnapshot previous = snapshot("r1", "规则一", "main");
        WorldStateSnapshot current = WorldStateSnapshot.create(
                "r2",
                List.of(WorldStateSectionSnapshot.create(
                        "project-instructions",
                        "rules-v2",
                        "规则二"
                ))
        );
        WorldStateDiff diff = current.diffFrom(previous);
        assertEquals(
                List.of("project-instructions", "git-status"),
                diff.changedSectionIds(),
                "变化与删除分区顺序错误"
        );
        assertTrue(diff.modelContext().contains("规则二"), "修改分区正文缺失");
        assertTrue(diff.modelContext().contains("替换此前提供的全部项目指令"),
                "项目指令修改缺少显式替换说明");
        assertTrue(diff.modelContext().contains("world-state-removed"), "删除分区撤销说明缺失");
        assertTrue(!diff.modelContext().contains("规则一"), "旧分区正文被错误重复注入");
    }

    /**
     * 验证世界状态先绑定步骤，再能按步骤和最近完成步骤恢复。
     */
    private static void snapshotPersistence() {
        Instant now = Instant.parse("2026-07-18T00:00:00Z");
        InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        UUID threadId = UUID.randomUUID();
        UUID turnId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID stepId = UUID.randomUUID();
        ModelRef model = new ModelRef("fake", "deterministic-v1");
        WorkspaceRef workspace = new WorkspaceRef("fixture", "module/src");
        store.createThread(threadId, model, workspace, now);
        AgentTask task = AgentTask.regular(
                taskId,
                threadId,
                turnId,
                modelSnapshot(model),
                8,
                4096,
                true,
                "config-v1",
                now
        ).withStatus(TaskStatus.QUEUED, now);
        store.createActiveTask(activeTaskCreation(task, "读取代码", now));
        WorldStateSnapshot snapshot = snapshot("r1", "规则一", "main");
        AgentStep step = new AgentStep(
                stepId,
                taskId,
                1,
                1,
                StepStatus.MODEL_RUNNING,
                "step-fingerprint",
                "tool-catalog",
                snapshot.hash(),
                snapshot.workspaceRevision(),
                now,
                now
        );
        assertTrue(store.prepareModelStep(
                threadId, turnId, taskId, task.attempt(),
                new ModelStepPreparation(step, snapshot, List.of(), List.of(), now)
        ), "步骤与世界状态没有原子持久化");
        assertTrue(store.completeStep(
                step.withStatus(StepStatus.COMPLETED, now),
                task.attempt(),
                new ItemWrite(UUID.randomUUID(), AgentItemType.STEP_COMPLETED, "{}", now),
                now
        ), "步骤没有原子完成");
        assertEquals(snapshot, store.findWorldStateSnapshot(stepId).orElseThrow(),
                "按步骤恢复世界状态失败");
        assertEquals(snapshot, store.findLatestCompletedWorldStateSnapshot(taskId).orElseThrow(),
                "最近完成步骤世界状态恢复失败");
    }

    /**
     * 验证任务和轮次恢复时从 Thread 读取逻辑工作区，而不是依赖宿主机当前目录。
     */
    private static void turnContextKeepsWorkspace() {
        Instant now = Instant.parse("2026-07-18T00:00:00Z");
        InMemoryAgentStateStore store = new InMemoryAgentStateStore();
        UUID threadId = UUID.randomUUID();
        UUID turnId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        ModelRef model = new ModelRef("fake", "deterministic-v1");
        WorkspaceRef workspace = new WorkspaceRef("repo-a", "services/order");
        var thread = store.createThread(threadId, model, workspace, now);
        AgentTask task = AgentTask.regular(
                taskId,
                threadId,
                turnId,
                modelSnapshot(model),
                8,
                4096,
                true,
                "config-v1",
                now
        ).withStatus(TaskStatus.QUEUED, now);
        store.createActiveTask(activeTaskCreation(task, "分析订单服务", now));
        AgentTurn turn = store.findTurn(turnId).orElseThrow();
        TurnContextSnapshot context = TurnContextSnapshot.from(
                task,
                turn,
                thread,
                new ModelInfo(
                        task.modelRef(), ModelProtocol.FAKE,
                        ModelCapabilities.compatibleDefault(), "测试基础指令",
                        "default-v1", "default-route-v1"
                )
        );
        assertEquals(workspace, context.workspaceRef(), "轮次上下文丢失工作区绑定");
    }

    /**
     * 创建包含项目指令和 Git 状态两个稳定分区的世界状态。
     */
    private static WorldStateSnapshot snapshot(
            String revision,
            String projectInstructions,
            String gitStatus
    ) {
        return WorldStateSnapshot.create(
                revision,
                List.of(
                        WorldStateSectionSnapshot.create(
                                "project-instructions",
                                projectInstructions,
                                projectInstructions
                        ),
                        WorldStateSectionSnapshot.create(
                                "git-status",
                                gitStatus,
                                gitStatus
                        )
                )
        );
    }

    /** 创建与 Fake ModelInfo 一致的无凭证任务模型快照。 */
    private static TaskModelSnapshot modelSnapshot(ModelRef modelRef) {
        return new TaskModelSnapshot(
                modelRef, "FAKE", "测试基础指令", true, false, false, false,
                "default-v1", "default-route-v1"
        );
    }

    /** 创建与生产提交循环相同的 Active Turn 分配命令。 */
    private static ActiveTaskCreation activeTaskCreation(
            AgentTask task,
            String userInput,
            Instant now
    ) {
        return new ActiveTaskCreation(
                task,
                userInput,
                new ItemWrite(UUID.randomUUID(), AgentItemType.USER_MESSAGE, "{}", now),
                new ItemWrite(UUID.randomUUID(), AgentItemType.TASK_QUEUED, "{}", now),
                now
        );
    }

    /**
     * 校验条件为真，否则抛出中文断言错误。
     */
    private static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    /**
     * 校验两个值相等，否则输出期望值和实际值。
     */
    private static void assertEquals(Object expected, Object actual, String message) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(message + "，期望=" + expected + "，实际=" + actual);
        }
    }
}
