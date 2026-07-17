package dev.infinityagent.controlplane.api;

import dev.infinityagent.controlplane.application.AgentFacade;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * 提供 Runtime 恢复扫描等运维接口。
 */
@RestController
@RequestMapping("/api/v1/runtime")
public class RuntimeController {
    private final AgentFacade facade;
    /**
     * 创建 Runtime 运维控制器，并注入应用服务门面。
     */
    public RuntimeController(AgentFacade facade) {
        this.facade = facade;
    }
    /**
     * 触发一次失效租约扫描，并返回本次重新调度的任务标识。
     */

    @PostMapping("/recovery:run")
    public RecoveryResponse recover() {
        List<UUID> taskIds = facade.recoverAbandonedTasks();
        return new RecoveryResponse(taskIds.size(), taskIds);
    }
    /**
     * 描述一次恢复扫描重新调度的任务数量和任务标识。
     */
    public record RecoveryResponse(int scheduledCount, List<UUID> taskIds) {
        /**
         * 复制恢复任务标识列表，避免 HTTP 响应在返回后被外部修改。
         */
        public RecoveryResponse {
            taskIds = List.copyOf(taskIds);
        }
    }
}
