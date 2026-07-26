package dev.infinityagent.worker.security;

import dev.infinityagent.execution.sandbox.NetworkPolicy;
import dev.infinityagent.worker.config.WorkerProperties;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证 Worker 内部 Token 不接受缺失或错误值。 */
class WorkerTokenVerifierTest {
    /** 验证只有完整匹配的 Token 被接受。 */
    @Test
    void verifiesConfiguredToken() {
        String token = "01234567890123456789012345678901";
        WorkerProperties properties = new WorkerProperties(
                "worker-test",
                token,
                "docker",
                "/opt/infinity/bin/infinity-sandbox-patch",
                "",
                Duration.ofSeconds(5),
                Duration.ofSeconds(2),
                100,
                1000,
                32,
                64,
                Map.of("default", new WorkerProperties.Workspace(".")),
                Map.of("test", new WorkerProperties.Sandbox(
                        "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                        1000,
                        1000,
                        true,
                        true,
                        NetworkPolicy.NONE,
                        16,
                        64 * 1024 * 1024L,
                        1.0,
                        16 * 1024 * 1024L,
                        4096,
                        4096,
                        Set.of()
                ))
        );
        WorkerTokenVerifier verifier = new WorkerTokenVerifier(properties);

        assertTrue(verifier.matches(token));
        assertFalse(verifier.matches(null));
        assertFalse(verifier.matches(token + "x"));
    }
}
