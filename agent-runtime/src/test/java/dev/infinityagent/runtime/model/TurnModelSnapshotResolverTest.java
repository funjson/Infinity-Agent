package dev.infinityagent.runtime.model;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.model.TaskModelSnapshot;
import dev.infinityagent.domain.task.AgentTask;
import dev.infinityagent.model.exception.ModelErrorKind;
import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.model.info.ModelCapabilities;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.model.protocol.ModelProtocol;
import dev.infinityagent.runtime.exception.ModelConfigurationDriftException;
import dev.infinityagent.runtime.exception.ModelConfigurationDriftKind;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 验证持久化模型快照重建、配置漂移分类和模型删除的 fail-closed 语义。
 */
class TurnModelSnapshotResolverTest {
    private static final ModelRef MODEL = new ModelRef("provider", "model");
    private static final Instant NOW = Instant.parse("2026-07-18T00:00:00Z");

    /** 相同执行契约恢复时必须使用持久化快照重建 ModelInfo。 */
    @Test
    void 相同快照可以重建模型信息() {
        ModelInfo current = modelInfo(
                ModelProtocol.OPENAI_RESPONSES,
                new ModelCapabilities(true, true, true, true),
                "profile-a",
                "route-a"
        );
        AgentTask task = task(current.toTaskModelSnapshot());

        ModelInfo resolved = new TurnModelSnapshotResolver(modelRef -> current).resolve(task);

        assertEquals(task.modelSnapshot(), resolved.toTaskModelSnapshot());
    }

    /** 协议、能力、基础指令、Profile 和 Route 漂移必须得到稳定且可区分的原因。 */
    @Test
    void 执行契约任一字段漂移都会在模型调用前拒绝() {
        ModelInfo original = modelInfo(
                ModelProtocol.OPENAI_RESPONSES,
                new ModelCapabilities(true, true, true, true),
                "profile-a",
                "route-a"
        );
        AgentTask task = task(original.toTaskModelSnapshot());

        assertDrift(task, modelInfo(
                ModelProtocol.OPENAI_CHAT_COMPLETIONS,
                original.capabilities(), "profile-a", "route-a"
        ), ModelConfigurationDriftKind.PROTOCOL_CHANGED);
        assertDrift(task, modelInfo(
                original.protocol(),
                new ModelCapabilities(true, false, true, true), "profile-a", "route-a"
        ), ModelConfigurationDriftKind.CAPABILITIES_CHANGED);
        assertDrift(task, modelInfo(
                original.protocol(), original.capabilities(),
                "变更后的测试基础指令", "profile-a", "route-a"
        ), ModelConfigurationDriftKind.BASE_INSTRUCTIONS_CHANGED);
        assertDrift(task, modelInfo(
                original.protocol(), original.capabilities(), "profile-b", "route-a"
        ), ModelConfigurationDriftKind.PROTOCOL_PROFILE_CHANGED);
        assertDrift(task, modelInfo(
                original.protocol(), original.capabilities(), "profile-a", "route-b"
        ), ModelConfigurationDriftKind.PROVIDER_ROUTE_CHANGED);
    }

    /** 当前节点删除模型以及 V8 前历史任务都必须稳定拒绝，不能猜测配置。 */
    @Test
    void 模型删除和历史快照缺失均稳定拒绝() {
        AgentTask currentTask = task(modelInfo(
                ModelProtocol.OPENAI_RESPONSES,
                ModelCapabilities.compatibleDefault(),
                "profile-a",
                "route-a"
        ).toTaskModelSnapshot());
        TurnModelSnapshotResolver missingModel = new TurnModelSnapshotResolver(modelRef -> {
            throw new ModelException(ModelErrorKind.UNSUPPORTED_CAPABILITY, "模型未登记");
        });
        ModelConfigurationDriftException missing = assertThrows(
                ModelConfigurationDriftException.class,
                () -> missingModel.resolve(currentTask)
        );
        assertEquals(ModelConfigurationDriftKind.MODEL_UNAVAILABLE, missing.driftKind());

        AgentTask legacy = task(TaskModelSnapshot.legacyUnavailable(MODEL));
        ModelConfigurationDriftException legacyFailure = assertThrows(
                ModelConfigurationDriftException.class,
                () -> new TurnModelSnapshotResolver(modelRef -> {
                    throw new AssertionError("历史快照缺失时不应查询当前模型目录");
                }).resolve(legacy)
        );
        assertEquals(
                ModelConfigurationDriftKind.LEGACY_SNAPSHOT_UNAVAILABLE,
                legacyFailure.driftKind()
        );
    }

    /** 校验给定当前模型信息会产生预期漂移分类。 */
    private static void assertDrift(
            AgentTask task,
            ModelInfo current,
            ModelConfigurationDriftKind expected
    ) {
        ModelConfigurationDriftException failure = assertThrows(
                ModelConfigurationDriftException.class,
                () -> new TurnModelSnapshotResolver(modelRef -> current).resolve(task)
        );
        assertEquals(expected, failure.driftKind());
    }

    /** 创建测试使用的模型信息。 */
    private static ModelInfo modelInfo(
            ModelProtocol protocol,
            ModelCapabilities capabilities,
            String profile,
            String route
    ) {
        return modelInfo(protocol, capabilities, "测试基础指令", profile, route);
    }

    /** 创建使用显式基础指令的测试模型信息。 */
    private static ModelInfo modelInfo(
            ModelProtocol protocol,
            ModelCapabilities capabilities,
            String baseInstructions,
            String profile,
            String route
    ) {
        return new ModelInfo(
                MODEL, protocol, capabilities, baseInstructions, profile, route
        );
    }

    /** 创建只用于快照解析测试的持久化任务。 */
    private static AgentTask task(TaskModelSnapshot snapshot) {
        return AgentTask.regular(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), snapshot,
                8, 4096, true, "configuration", NOW
        );
    }
}
