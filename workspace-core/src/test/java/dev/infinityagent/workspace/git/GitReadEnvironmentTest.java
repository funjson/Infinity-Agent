package dev.infinityagent.workspace.git;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * 验证 Git 子进程不会继承能够重定向仓库、对象库或索引的调用者环境。
 */
final class GitReadEnvironmentTest {

    /**
     * 所有既有 GIT_* 项都应先移除，只保留服务重新写入的固定只读控制项。
     */
    @Test
    void inheritedGitEnvironmentIsReplacedByFixedReadOnlyValues() {
        Map<String, String> environment = new HashMap<>();
        environment.put("PATH", "test-path");
        environment.put("GIT_DIR", "outside/.git");
        environment.put("Git_Object_Directory", "outside/objects");
        environment.put("GIT_INDEX_FILE", "outside/index");
        environment.put("GIT_CONFIG_GLOBAL", "outside/config");

        GitReadService.configureEnvironment(environment);

        assertEquals("test-path", environment.get("PATH"));
        assertFalse(environment.containsKey("GIT_DIR"));
        assertFalse(environment.containsKey("Git_Object_Directory"));
        assertFalse(environment.containsKey("GIT_INDEX_FILE"));
        assertEquals("0", environment.get("GIT_TERMINAL_PROMPT"));
        assertEquals("1", environment.get("GIT_CONFIG_NOSYSTEM"));
        assertEquals("0", environment.get("GIT_OPTIONAL_LOCKS"));
        assertEquals("cat", environment.get("GIT_PAGER"));
        assertEquals("", environment.get("GIT_EXTERNAL_DIFF"));
        assertEquals("C", environment.get("LC_ALL"));
    }
}
