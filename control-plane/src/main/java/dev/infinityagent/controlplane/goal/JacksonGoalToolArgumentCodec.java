package dev.infinityagent.controlplane.goal;

import dev.infinityagent.goal.model.GoalStatus;
import dev.infinityagent.goal.model.ThreadGoal;
import dev.infinityagent.goal.plan.PlanItem;
import dev.infinityagent.goal.plan.PlanItemStatus;
import dev.infinityagent.goal.plan.TaskPlan;
import dev.infinityagent.goal.tool.CreateGoalArguments;
import dev.infinityagent.goal.tool.GoalToolArgumentCodec;
import dev.infinityagent.goal.tool.UpdateGoalArguments;
import dev.infinityagent.goal.tool.UpdatePlanArguments;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 使用 Jackson 3 严格实现 Goal 与 Plan 工具参数协议。
 *
 * <p>模型参数属于不可信数据。解码器显式限制字段集合和类型，不依赖宽松 POJO 映射，
 * 从而避免拼写错误被静默忽略后改变长期目标。</p>
 */
public final class JacksonGoalToolArgumentCodec implements GoalToolArgumentCodec {
    private final JsonMapper jsonMapper;

    /**
     * 创建 Goal 工具 JSON 编解码器。
     *
     * @param jsonMapper Spring Boot 4 提供的 Jackson 3 映射器
     */
    public JacksonGoalToolArgumentCodec(JsonMapper jsonMapper) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper 不能为空");
    }

    /**
     * 解码创建长期目标的模型工具参数，并拒绝未声明字段。
     *
     * @param argumentsJson 模型返回的原始 JSON 参数
     * @return 经过字段、类型和预算范围校验的创建命令参数
     */
    @Override
    public CreateGoalArguments decodeCreateGoal(String argumentsJson) {
        JsonNode root = objectRoot(argumentsJson);
        requireOnlyFields(root, Set.of("objective", "token_budget"));
        String objective = requiredText(root, "objective");
        JsonNode budget = root.get("token_budget");
        Long tokenBudget = budget == null || budget.isNull()
                ? null
                : positiveLong(budget, "token_budget");
        return new CreateGoalArguments(objective, tokenBudget);
    }

    /**
     * 解码目标终态更新参数，只允许模型显式提交公开工具支持的终态。
     *
     * @param argumentsJson 模型返回的原始 JSON 参数
     * @return 经过状态白名单校验的目标更新参数
     */
    @Override
    public UpdateGoalArguments decodeUpdateGoal(String argumentsJson) {
        JsonNode root = objectRoot(argumentsJson);
        requireOnlyFields(root, Set.of("status"));
        try {
            return new UpdateGoalArguments(GoalStatus.valueOf(requiredText(root, "status")));
        } catch (IllegalArgumentException invalidStatus) {
            throw new IllegalArgumentException("status 只能是 COMPLETE 或 BLOCKED", invalidStatus);
        }
    }

    /**
     * 解码计划更新参数，并逐项校验步骤正文和进度状态。
     *
     * @param argumentsJson 模型返回的原始 JSON 参数
     * @return 保持模型步骤顺序的计划更新参数
     */
    @Override
    public UpdatePlanArguments decodeUpdatePlan(String argumentsJson) {
        JsonNode root = objectRoot(argumentsJson);
        requireOnlyFields(root, Set.of("explanation", "plan"));
        JsonNode planNode = root.get("plan");
        if (planNode == null || !planNode.isArray()) {
            throw new IllegalArgumentException("plan 必须是数组");
        }
        List<PlanItem> items = new ArrayList<>();
        for (JsonNode itemNode : planNode) {
            if (!itemNode.isObject()) {
                throw new IllegalArgumentException("plan 中的每个步骤必须是对象");
            }
            requireOnlyFields(itemNode, Set.of("step", "status"));
            PlanItemStatus status;
            try {
                status = PlanItemStatus.valueOf(requiredText(itemNode, "status"));
            } catch (IllegalArgumentException invalidStatus) {
                throw new IllegalArgumentException("计划步骤状态不受支持", invalidStatus);
            }
            items.add(new PlanItem(requiredText(itemNode, "step"), status));
        }
        return new UpdatePlanArguments(optionalText(root, "explanation"), items);
    }

    /**
     * 把当前目标投影编码为工具结果；目标不存在时显式返回空目标。
     *
     * @param goal 当前线程目标投影
     * @return 可作为工具观察结果回传模型的 JSON
     */
    @Override
    public String encodeGoal(Optional<ThreadGoal> goal) {
        Objects.requireNonNull(goal, "goal 不能为空");
        if (goal.isEmpty()) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("goal", null);
            return write(empty);
        }
        ThreadGoal current = goal.orElseThrow();
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("goal_id", current.goalId());
        value.put("thread_id", current.threadId());
        value.put("revision", current.revision());
        value.put("objective", current.objective());
        value.put("status", current.status().name());
        value.put("token_budget", current.tokenBudget());
        value.put("tokens_used", current.tokensUsed());
        value.put("time_used_seconds", current.timeUsedSeconds());
        return write(Map.of("goal", value));
    }

    /**
     * 把持久化计划投影编码为工具结果，保留版本与执行归属信息。
     *
     * @param plan 当前任务计划投影
     * @return 可作为工具观察结果回传模型的 JSON
     */
    @Override
    public String encodePlan(TaskPlan plan) {
        Objects.requireNonNull(plan, "plan 不能为空");
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("thread_id", plan.threadId());
        value.put("turn_id", plan.turnId());
        value.put("task_id", plan.taskId());
        value.put("revision", plan.revision());
        value.put("explanation", plan.explanation());
        value.put("plan", plan.items().stream().map(item -> Map.of(
                "step", item.step(),
                "status", item.status().name()
        )).toList());
        return write(value);
    }

    /** 解析并校验 JSON 根节点必须为对象。 */
    private JsonNode objectRoot(String argumentsJson) {
        Objects.requireNonNull(argumentsJson, "argumentsJson 不能为空");
        try {
            JsonNode root = jsonMapper.readTree(argumentsJson);
            if (root == null || !root.isObject()) {
                throw new IllegalArgumentException("工具参数根节点必须是 JSON 对象");
            }
            return root;
        } catch (JacksonException invalidJson) {
            throw new IllegalArgumentException("工具参数必须是合法 JSON", invalidJson);
        }
    }

    /** 拒绝工具结构未声明的字段。 */
    private static void requireOnlyFields(JsonNode node, Set<String> allowed) {
        node.propertyNames().forEach(name -> {
            if (!allowed.contains(name)) {
                throw new IllegalArgumentException("工具参数包含未知字段：" + name);
            }
        });
    }

    /** 读取必填非空字符串。 */
    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isString() || value.stringValue().isBlank()) {
            throw new IllegalArgumentException(field + " 必须是非空字符串");
        }
        return value.stringValue().trim();
    }

    /** 读取可选字符串并把空白规范化为空值。 */
    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isString()) {
            throw new IllegalArgumentException(field + " 必须是字符串");
        }
        String text = value.stringValue().trim();
        return text.isEmpty() ? null : text;
    }

    /** 读取能够转换为正 long 的整数。 */
    private static long positiveLong(JsonNode node, String field) {
        if (!node.isIntegralNumber() || !node.canConvertToLong() || node.longValue() < 1) {
            throw new IllegalArgumentException(field + " 必须是正整数");
        }
        return node.longValue();
    }

    /** 把领域视图序列化为模型可见 JSON。 */
    private String write(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (JacksonException encodingFailure) {
            throw new IllegalStateException("无法编码 Goal 工具结果", encodingFailure);
        }
    }
}
