package dev.infinityagent.sandbox.docker.support;

import dev.infinityagent.execution.ExecutionGatewayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证工作区保护清单在预算内生成，并在未完整检查时失败关闭。 */
class WorkspaceMountProtectorTest {
    @TempDir
    private Path workspace;

    /** 验证 Git 元数据和环境文件会进入固定覆盖挂载清单。 */
    @Test
    void protectsSensitivePathsWithinBudget() throws Exception {
        Files.createDirectories(workspace.resolve(".git"));
        Files.writeString(workspace.resolve(".env"), "SECRET=value");
        List<String> command = new ArrayList<>();

        List<Path> temporaryFiles = new WorkspaceMountProtector(32, 8, 8)
                .protect(command, workspace, deadline());

        assertTrue(command.stream().anyMatch(value -> value.endsWith("/workspace/.git:ro")));
        assertTrue(command.stream().anyMatch(value -> value.endsWith("/workspace/.env:ro")));
        assertEquals(1, temporaryFiles.size());
        Files.deleteIfExists(temporaryFiles.getFirst());
    }

    /** 验证条目预算耗尽不会跳过余下路径继续启动容器。 */
    @Test
    void rejectsWorkspaceWhenEntryBudgetIsExceeded() throws Exception {
        Files.writeString(workspace.resolve("a.txt"), "a");
        Files.writeString(workspace.resolve("b.txt"), "b");

        ExecutionGatewayException failure = assertThrows(
                ExecutionGatewayException.class,
                () -> new WorkspaceMountProtector(1, 8, 8)
                        .protect(new ArrayList<>(), workspace, deadline())
        );

        assertEquals("WORKSPACE_PROTECTION_ENTRY_BUDGET_EXCEEDED", failure.failureCode());
    }

    /** 验证达到最大深度的目录不会被当作普通文件放行。 */
    @Test
    void rejectsWorkspaceWhenDepthBudgetIsExceeded() throws Exception {
        Files.createDirectories(workspace.resolve("one").resolve("two"));

        ExecutionGatewayException failure = assertThrows(
                ExecutionGatewayException.class,
                () -> new WorkspaceMountProtector(32, 1, 8)
                        .protect(new ArrayList<>(), workspace, deadline())
        );

        assertEquals("WORKSPACE_PROTECTION_DEPTH_EXCEEDED", failure.failureCode());
    }

    /** 返回足够覆盖小型临时目录扫描的单调时钟截止时间。 */
    private static long deadline() {
        return System.nanoTime() + Duration.ofSeconds(5).toNanos();
    }
}
