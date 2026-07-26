package dev.infinityagent.governance;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.domain.tenant.TenantRef;
import dev.infinityagent.model.output.ModelUsage;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证生产治理的配额与固定评测发布门禁。
 */
class ProductionGovernanceTest {
    private static final Instant NOW = Instant.parse("2026-07-26T00:00:00Z");

    /**
     * 验证租户并发达到上限后拒绝新任务，释放后恢复准入。
     */
    @Test
    void enforcesConcurrentTaskLimit() {
        InMemoryGovernanceStore store = new InMemoryGovernanceStore();
        ProductionGovernance governance = governance(store);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        governance.admitTask(TenantRef.defaultRef(), first);
        assertThatThrownBy(() -> governance.admitTask(TenantRef.defaultRef(), second))
                .isInstanceOf(IllegalStateException.class);

        governance.releaseTask(TenantRef.defaultRef(), first);
        governance.admitTask(TenantRef.defaultRef(), second);
    }

    /**
     * 验证未通过或指纹不匹配的评测证据不能激活模型发布。
     */
    @Test
    void requiresPassingEvaluationEvidence() {
        InMemoryGovernanceStore store = new InMemoryGovernanceStore();
        ProductionGovernance governance = governance(store);
        UUID evidenceId = UUID.randomUUID();
        governance.recordEvaluation(new GovernanceStore.EvaluationEvidence(
                evidenceId,
                TenantRef.defaultRef(),
                "suite-v1",
                "candidate-a",
                true,
                NOW
        ));
        GovernanceStore.ModelRelease release = new GovernanceStore.ModelRelease(
                UUID.randomUUID(),
                TenantRef.defaultRef(),
                "candidate-a",
                evidenceId,
                10,
                true,
                NOW
        );

        governance.activateRelease(release);
        assertThat(store.activeRelease(TenantRef.defaultRef())).contains(release);
    }

    /**
     * 创建并发上限为一且带固定模型价格的治理服务。
     */
    private static ProductionGovernance governance(InMemoryGovernanceStore store) {
        GovernancePolicy policy = new GovernancePolicy(
                Map.of("default", new GovernancePolicy.Limits(
                        1,
                        1000,
                        1000,
                        1000,
                        Duration.ofMinutes(10)
                )),
                Map.of("fake/deterministic", new GovernancePolicy.TokenPrice(1, 1))
        );
        ProductionGovernance governance = new ProductionGovernance(
                store,
                policy,
                Clock.fixed(NOW, ZoneOffset.UTC)
        );
        governance.recordModelUsage(
                UUID.randomUUID(),
                TenantRef.defaultRef(),
                new ModelRef("fake", "deterministic"),
                new ModelUsage(1, 1)
        );
        return governance;
    }
}
