package dev.infinityagent.sandbox.docker;

import dev.infinityagent.execution.sandbox.NetworkPolicy;
import dev.infinityagent.execution.sandbox.SandboxProfile;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 验证执行 Profile 把不可变镜像、运行身份和输入预算纳入能力边界。 */
class SandboxProfileTest {
    private static final String IMAGE =
            "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    /** 验证可变镜像 tag 在到达 Docker 之前被拒绝。 */
    @Test
    void rejectsMutableImageTag() {
        assertThrows(IllegalArgumentException.class, () -> profile("sandbox:latest", 1000, 1000, 4096));
    }

    /** 验证 UID/GID 和 stdin 上限的变化都会改变审批及回执使用的指纹。 */
    @Test
    void fingerprintsExecutionIdentityAndInputBoundary() {
        SandboxProfile baseline = profile(IMAGE, 1000, 1000, 4096);

        assertNotEquals(baseline.fingerprint(), profile(IMAGE, 1001, 1000, 4096).fingerprint());
        assertNotEquals(baseline.fingerprint(), profile(IMAGE, 1000, 1001, 4096).fingerprint());
        assertNotEquals(baseline.fingerprint(), profile(IMAGE, 1000, 1000, 8192).fingerprint());
    }

    /** 创建最小但有效的测试 Profile。 */
    private static SandboxProfile profile(String image, int uid, int gid, long maximumInputBytes) {
        return new SandboxProfile(
                "test",
                image,
                uid,
                gid,
                true,
                true,
                NetworkPolicy.NONE,
                16,
                64 * 1024 * 1024L,
                1.0,
                16 * 1024 * 1024L,
                maximumInputBytes,
                4096,
                Set.of()
        );
    }
}
