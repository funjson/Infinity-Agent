package dev.infinityagent.collaboration;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.tenant.TenantRef;
import dev.infinityagent.domain.workspace.WorkspaceRef;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证子代理树、Mailbox 和完成通知的核心不变量。
 */
class AgentControlTest {
    /**
     * 验证 spawn_agent 分配独立工作区和规范任务路径。
     */
    @Test
    void spawnsIsolatedSubagent() {
        InMemoryCollaborationStore store = new InMemoryCollaborationStore();
        FakeRuntime runtime = new FakeRuntime();
        AgentControl control = control(store, runtime);
        UUID parent = UUID.randomUUID();

        SubagentNode child = control.spawn(
                parent,
                "inspect_runtime",
                "检查 Runtime",
                HistoryFork.none()
        );

        assertThat(child.parentThreadId()).isEqualTo(parent);
        assertThat(child.canonicalPath()).isEqualTo("/root/inspect_runtime");
        assertThat(child.workspaceRef().workspaceId())
                .isEqualTo("isolated-" + child.threadId());
        assertThat(child.status()).isEqualTo(SubagentStatus.RUNNING);
    }

    /**
     * 验证 send_message 不触发 Turn，但 wait_agent 能观察 Mailbox 更新。
     */
    @Test
    void queuesMessageWithoutTriggeringTurn() {
        InMemoryCollaborationStore store = new InMemoryCollaborationStore();
        FakeRuntime runtime = new FakeRuntime();
        AgentControl control = control(store, runtime);
        UUID parent = UUID.randomUUID();
        SubagentNode child = control.spawn(parent, "reader", "读取", HistoryFork.none());

        control.sendMessage(parent, child.threadId().toString(), UUID.randomUUID(), "补充信息");
        AgentControl.WaitResult result = control.waitForUpdates(
                child.threadId(),
                0,
                Duration.ofMillis(10),
                CancellationSignal.NONE
        );

        assertThat(runtime.deliveries).isZero();
        assertThat(result.updateCount()).isEqualTo(1);
        assertThat(result.updateKinds()).containsExactly("MESSAGE");
    }

    /**
     * 创建固定时钟和确定性容量限制的控制面。
     */
    private static AgentControl control(
            CollaborationStore store,
            FakeRuntime runtime
    ) {
        return new AgentControl(
                store,
                runtime,
                new FakeWorkspace(),
                Clock.fixed(Instant.parse("2026-07-26T00:00:00Z"), ZoneOffset.UTC),
                8,
                3,
                4
        );
    }

    /**
     * 提供不执行真实 Agent 的确定性 Runtime 适配器。
     */
    private static final class FakeRuntime implements SubagentRuntime {
        private int deliveries;
        private final CompletableFuture<Completion> completion = new CompletableFuture<>();

        /**
         * 返回固定父上下文。
         */
        @Override
        public ParentContext parentContext(UUID threadId) {
            return new ParentContext(
                    TenantRef.defaultRef(),
                    new ModelRef("fake", "deterministic"),
                    WorkspaceRef.defaultRef()
            );
        }

        /**
         * 保持子任务运行，以便测试观察 RUNNING 状态。
         */
        @Override
        public CompletionStage<Completion> start(
                SubagentNode node,
                String initialTask,
                HistoryFork fork
        ) {
            return completion;
        }

        /**
         * 统计主动投递次数。
         */
        @Override
        public void deliver(SubagentNode node, String content, boolean triggerTurn) {
            deliveries++;
        }

        /**
         * 确定性接受中断。
         */
        @Override
        public boolean interrupt(SubagentNode node) {
            return true;
        }
    }

    /**
     * 为测试子代理生成不同逻辑工作区。
     */
    private static final class FakeWorkspace implements SubagentWorkspace {
        /**
         * 返回由子 Thread 标识推导的隔离工作区。
         */
        @Override
        public WorkspaceRef provision(WorkspaceRef parentWorkspace, UUID childThreadId) {
            return new WorkspaceRef("isolated-" + childThreadId, ".");
        }

        /**
         * 内存测试工作区不需要进程重启后的物理注册恢复。
         */
        @Override
        public void restore(SubagentNode node) {
            // 测试替身没有 WorkspaceRegistry，持久化恢复由控制面集成测试覆盖。
        }

        /**
         * 测试工作区没有真实资源需要回收。
         */
        @Override
        public void releaseFailedProvision(WorkspaceRef workspaceRef) {
            // 测试只验证逻辑隔离，不创建文件系统资源。
        }
    }
}
