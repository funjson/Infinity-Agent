package dev.infinityagent.controlplane.execution;

import dev.infinityagent.runtime.store.AgentStateStore;
import dev.infinityagent.tools.execution.diff.TurnDiffSnapshot;
import dev.infinityagent.tools.execution.diff.TurnDiffTracker;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Objects;
import java.util.UUID;

/**
 * 提供当前 Control Plane 进程所追踪的 Turn 精确补丁差异查询。
 *
 * <p>该接口只读取 {@link TurnDiffTracker} 已确认的本轮变化，不使用仓库 HEAD Diff
 * 冒充 Turn 归属。若任意结构化进程可能写文件，返回状态会明确为 INVALIDATED。</p>
 */
@RestController
@RequestMapping("/api/v1")
public final class TurnDiffController {
    private final AgentStateStore stateStore;
    private final TurnDiffTracker turnDiffTracker;

    /**
     * 创建 Turn Diff 查询控制器。
     *
     * @param stateStore Agent 状态存储
     * @param turnDiffTracker 共享 Turn 差异追踪器
     */
    public TurnDiffController(
            AgentStateStore stateStore,
            TurnDiffTracker turnDiffTracker
    ) {
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore 不能为空");
        this.turnDiffTracker = Objects.requireNonNull(
                turnDiffTracker,
                "turnDiffTracker 不能为空"
        );
    }

    /**
     * 查询指定 Task 的当前 Turn 差异快照。
     *
     * @param taskId Task 标识
     * @return 精确、空或已失效的差异状态
     */
    @GetMapping("/tasks/{taskId}/diff")
    public TurnDiffSnapshot getTaskDiff(@PathVariable UUID taskId) {
        var task = stateStore.findTask(taskId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Task 不存在")
        );
        return turnDiffTracker.query(task.id(), task.turnId());
    }
}
