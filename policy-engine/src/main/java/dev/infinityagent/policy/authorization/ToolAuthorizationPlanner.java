package dev.infinityagent.policy.authorization;

import dev.infinityagent.tool.execution.ToolCall;
import dev.infinityagent.tool.execution.ToolContext;

/**
 * 由工具处理器在真实参数解析后生成动态授权事实。
 *
 * <p>Runtime 必须先调用该端口并评估 Policy，获得 ALLOW 或有效 Approval 后才能调用工具执行。
 * Planner 只能读取和验证，不得产生外部副作用。</p>
 */
public interface ToolAuthorizationPlanner {
    /**
     * 返回该 Planner 对应的工具名称。
     *
     * @return 工具注册名称
     */
    String toolName();

    /**
     * 根据实际参数、工作区版本和沙箱配置生成授权请求。
     *
     * @param call 工具调用
     * @param context 工具上下文
     * @return 动态授权事实
     */
    ToolAuthorizationRequest planAuthorization(ToolCall call, ToolContext context);
}
