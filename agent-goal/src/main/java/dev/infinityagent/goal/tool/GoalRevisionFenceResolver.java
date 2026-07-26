package dev.infinityagent.goal.tool;

import dev.infinityagent.goal.model.GoalRevisionFence;
import dev.infinityagent.tool.execution.ToolContext;

import java.util.Optional;

/**
 * 从 Step Context 解析模型采样时捕获的 Goal 修订栅栏。
 *
 * <p>update_goal 不能在执行时重新查询“最新 Goal”并直接修改，否则旧模型输出可能污染
 * 已替换的新目标。Harness 集成必须在模型采样前保存栅栏，并通过该端口回取。</p>
 */
@FunctionalInterface
public interface GoalRevisionFenceResolver {

    /**
     * 查询工具所属 Step 在采样时看到的 Goal 栅栏。
     *
     * @param context 工具执行上下文
     * @return 采样时 Goal 栅栏；该 Step 未绑定 Goal 时为空
     */
    Optional<GoalRevisionFence> resolve(ToolContext context);
}
