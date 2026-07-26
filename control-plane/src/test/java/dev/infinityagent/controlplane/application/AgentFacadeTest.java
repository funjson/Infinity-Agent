package dev.infinityagent.controlplane.application;

import dev.infinityagent.controlplane.api.error.ModelNotRegisteredException;
import dev.infinityagent.controlplane.workspace.WorkspaceBindingService;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.thread.AgentThread;
import dev.infinityagent.domain.workspace.WorkspaceRef;
import dev.infinityagent.domain.tenant.TenantRef;
import dev.infinityagent.model.exception.ModelErrorKind;
import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.model.info.ModelInfoCatalog;
import dev.infinityagent.runtime.api.AgentRuntime;
import dev.infinityagent.runtime.api.RunTurnCommand;
import dev.infinityagent.runtime.scheduler.TaskHandle;
import dev.infinityagent.runtime.exception.UserInputRejectedException;
import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.runtime.submission.SubmissionDisposition;
import dev.infinityagent.runtime.submission.SubmissionReceipt;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 验证控制面应用服务在写入工作区或 Runtime 状态前完成精确模型与输入协议校验。
 */
class AgentFacadeTest {

    /**
     * 未登记的供应商与模型组合必须由精确模型目录拒绝，且不能产生工作区或数据库写入。
     */
    @Test
    void 未登记完整ModelRef在任何外部状态变更前被拒绝() {
        Fixture fixture = new Fixture();
        ModelRef unknown = new ModelRef("unknown-provider", "unknown-model");
        when(fixture.modelInfoCatalog.require(unknown)).thenThrow(new ModelException(
                ModelErrorKind.UNSUPPORTED_CAPABILITY,
                "测试供应商返回的内部消息"
        ));

        ModelNotRegisteredException failure = assertThrows(
                ModelNotRegisteredException.class,
                () -> fixture.facade.createThread(
                        unknown.providerId(),
                        unknown.modelId(),
                        "workspace",
                        "."
                )
        );

        assertEquals(unknown, failure.modelRef());
        verify(fixture.modelInfoCatalog).require(unknown);
        verifyNoInteractions(fixture.workspaceBindingService, fixture.stateStore, fixture.agentRuntime);
    }

    /**
     * 已登记模型必须先完成精确校验，随后才允许解析工作区并创建 Thread。
     */
    @Test
    void 精确模型校验先于工作区解析和Thread持久化() {
        Fixture fixture = new Fixture();
        ModelRef modelRef = new ModelRef("deepseek", "deepseek-chat");
        ModelInfo modelInfo = mock(ModelInfo.class);
        WorkspaceRef workspaceRef = new WorkspaceRef("workspace", ".");
        AgentThread persisted = AgentThread.create(
                UUID.randomUUID(),
                modelRef,
                workspaceRef,
                fixture.clock.instant()
        );
        when(fixture.modelInfoCatalog.require(modelRef)).thenReturn(modelInfo);
        when(fixture.workspaceBindingService.bind("workspace", ".")).thenReturn(workspaceRef);
        when(fixture.stateStore.createThread(
                any(UUID.class),
                any(TenantRef.class),
                any(ModelRef.class),
                any(WorkspaceRef.class),
                any(Instant.class)
        )).thenReturn(persisted);

        AgentThread result = fixture.facade.createThread(
                modelRef.providerId(),
                modelRef.modelId(),
                "workspace",
                "."
        );

        assertEquals(persisted, result);
        InOrder order = inOrder(
                fixture.modelInfoCatalog,
                fixture.workspaceBindingService,
                fixture.stateStore
        );
        order.verify(fixture.modelInfoCatalog).require(modelRef);
        order.verify(fixture.workspaceBindingService).bind("workspace", ".");
        order.verify(fixture.stateStore).createThread(
                any(UUID.class),
                any(TenantRef.class),
                any(ModelRef.class),
                any(WorkspaceRef.class),
                any(Instant.class)
        );
    }

    /**
     * 超限输入在 START 或 STEER 判定前由共同命令边界拒绝，不得接触 Runtime 或状态存储。
     */
    @Test
    void 超限输入不会创建Start状态也不会写入Steer收件箱() {
        Fixture fixture = new Fixture();
        String oversized = "用".repeat(RunTurnCommand.MAX_USER_INPUT_TEXT_CHARACTERS + 1);

        UserInputRejectedException failure = assertThrows(
                UserInputRejectedException.class,
                () -> fixture.facade.submitTurn(UUID.randomUUID(), oversized)
        );

        assertEquals(UserInputRejectedException.INPUT_TOO_LARGE, failure.errorCode());
        assertEquals(RunTurnCommand.MAX_USER_INPUT_TEXT_CHARACTERS + 1, failure.actualCharacters());
        verifyNoInteractions(
                fixture.stateStore,
                fixture.agentRuntime,
                fixture.workspaceBindingService,
                fixture.modelInfoCatalog
        );
    }

    /**
     * 缺失输入与纯空白输入使用同一稳定错误，不允许退化为 NullPointerException。
     */
    @Test
    void 缺失和空白输入统一映射为InputRequired() {
        Fixture fixture = new Fixture();

        for (String invalid : new String[]{null, " \n\t "}) {
            UserInputRejectedException failure = assertThrows(
                    UserInputRejectedException.class,
                    () -> fixture.facade.submitTurn(UUID.randomUUID(), invalid)
            );
            assertEquals(UserInputRejectedException.INPUT_REQUIRED, failure.errorCode());
            assertEquals(0, failure.actualCharacters());
        }
        verifyNoInteractions(
                fixture.stateStore,
                fixture.agentRuntime,
                fixture.workspaceBindingService,
                fixture.modelInfoCatalog
        );
    }

    /**
     * 合法输入由 Facade 完成租户与治理校验，Runtime 继续负责活动 Turn 状态裁决。
     */
    @Test
    void 合法提交完成租户授权后交给Runtime() {
        Fixture fixture = new Fixture();
        UUID threadId = UUID.randomUUID();
        ModelRef modelRef = new ModelRef("deepseek", "deepseek-chat");
        AgentThread thread = AgentThread.create(
                threadId,
                modelRef,
                WorkspaceRef.defaultRef(),
                fixture.clock.instant()
        );
        when(fixture.stateStore.findThread(threadId)).thenReturn(Optional.of(thread));
        when(fixture.agentRuntime.submitTurn(any(RunTurnCommand.class))).thenAnswer(invocation -> {
            RunTurnCommand submitted = invocation.getArgument(0);
            return new SubmissionReceipt(
                    UUID.randomUUID(),
                    submitted.threadId(),
                    UUID.randomUUID(),
                    submitted.taskId(),
                    SubmissionDisposition.STARTED,
                    TaskHandle.local(submitted.taskId(), new CompletableFuture<>())
            );
        });

        fixture.facade.submitTurn(threadId, "继续分析 Runtime");

        verify(fixture.stateStore).findThread(threadId);
        verify(fixture.agentRuntime).submitTurn(org.mockito.ArgumentMatchers.argThat(command ->
                command.threadId().equals(threadId)
                        && command.userMessage().equals("继续分析 Runtime")
        ));
    }

    /**
     * 汇总控制面应用服务测试所需的依赖替身，避免各用例遗漏安全边界依赖。
     */
    private static final class Fixture {
        /** 持久化边界替身。 */
        private final AgentStateStore stateStore = mock(AgentStateStore.class);
        /** Runtime 替身。 */
        private final AgentRuntime agentRuntime = mock(AgentRuntime.class);
        /** 工作区绑定替身。 */
        private final WorkspaceBindingService workspaceBindingService = mock(WorkspaceBindingService.class);
        /** 精确模型目录替身。 */
        private final ModelInfoCatalog modelInfoCatalog = mock(ModelInfoCatalog.class);
        /** 可重复时钟。 */
        private final Clock clock = Clock.fixed(
                Instant.parse("2026-07-18T00:00:00Z"),
                ZoneOffset.UTC
        );
        /** 待测试应用服务。 */
        private final AgentFacade facade = new AgentFacade(
                stateStore,
                agentRuntime,
                workspaceBindingService,
                modelInfoCatalog,
                clock
        );
    }
}
