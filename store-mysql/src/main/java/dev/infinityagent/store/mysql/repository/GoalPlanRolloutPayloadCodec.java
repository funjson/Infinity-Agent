package dev.infinityagent.store.mysql.repository;

import dev.infinityagent.goal.model.GoalRevisionFence;
import dev.infinityagent.goal.model.GoalStatus;
import dev.infinityagent.goal.model.ThreadGoal;
import dev.infinityagent.goal.plan.PlanItem;
import dev.infinityagent.goal.plan.TaskPlan;
import dev.infinityagent.rollout.model.StableRolloutPayload;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 为 Goal/Plan canonical Rollout 生成可重放、无歧义的稳定文本载荷。
 *
 * <p>文本正文使用固定字段顺序，用户正文使用 Base64 编码。该编码是
 * <strong>Infinity 工程适配</strong>，不描述为 Codex 原生 Rollout JSON 结构。</p>
 */
final class GoalPlanRolloutPayloadCodec {
    static final String GOAL_CREATED = "goal.created";
    static final String GOAL_STATUS_UPDATED = "goal.status_updated";
    static final String GOAL_CONTROL_PLANE_UPDATED = "goal.control_plane_updated";
    static final String GOAL_USAGE_RECORDED = "goal.usage_recorded";
    static final String GOAL_CLEARED = "goal.cleared";
    static final String PLAN_UPDATED = "plan.updated";

    private static final int PAYLOAD_VERSION = 1;

    /** 工具类不允许实例化。 */
    private GoalPlanRolloutPayloadCodec() {
    }

    /** 编码 Goal 创建后的完整投影快照。 */
    static StableRolloutPayload goalCreated(ThreadGoal goal) {
        return payload(GOAL_CREATED, encodeGoal(goal));
    }

    /** 编码 Goal 状态更新后的完整投影快照。 */
    static StableRolloutPayload goalStatusUpdated(ThreadGoal goal) {
        return payload(GOAL_STATUS_UPDATED, encodeGoal(goal));
    }

    /** 编码控制面部分更新输入和更新后的完整 Goal 快照。 */
    static StableRolloutPayload goalControlPlaneUpdated(
            Optional<String> objective,
            Optional<GoalStatus> status,
            Optional<Long> tokenBudget,
            ThreadGoal resultingGoal
    ) {
        String content = "objective_present=" + objective.isPresent() + '\n'
                + "requested_objective_b64="
                + objective.map(GoalPlanRolloutPayloadCodec::encodeText).orElse("-") + '\n'
                + "status_present=" + status.isPresent() + '\n'
                + "requested_status=" + status.map(Enum::name).orElse("-") + '\n'
                + "token_budget_present=" + tokenBudget.isPresent() + '\n'
                + "requested_token_budget=" + tokenBudget.map(String::valueOf).orElse("-") + '\n'
                + encodeGoal(resultingGoal);
        return payload(GOAL_CONTROL_PLANE_UPDATED, content);
    }

    /** 编码 Goal 使用量输入和更新后的完整投影快照。 */
    static StableRolloutPayload goalUsageRecorded(
            UUID expectedGoalId,
            long tokenDelta,
            long timeDeltaSeconds,
            ThreadGoal resultingGoal
    ) {
        String content = "expected_goal_id=" + expectedGoalId + '\n'
                + "token_delta=" + tokenDelta + '\n'
                + "time_delta_seconds=" + timeDeltaSeconds + '\n'
                + encodeGoal(resultingGoal);
        return payload(GOAL_USAGE_RECORDED, content);
    }

    /** 编码 Goal 清除所使用的身份和 revision 栅栏。 */
    static StableRolloutPayload goalCleared(UUID threadId, GoalRevisionFence fence) {
        return payload(
                GOAL_CLEARED,
                "thread_id=" + threadId + '\n'
                        + "goal_id=" + fence.goalId() + '\n'
                        + "revision=" + fence.revision() + '\n'
        );
    }

    /** 编码 update_plan 写入的完整计划快照。 */
    static StableRolloutPayload planUpdated(TaskPlan plan) {
        StringBuilder content = new StringBuilder()
                .append("thread_id=").append(plan.threadId()).append('\n')
                .append("turn_id=").append(plan.turnId()).append('\n')
                .append("task_id=").append(plan.taskId()).append('\n')
                .append("revision=").append(plan.revision()).append('\n')
                .append("updated_at=").append(plan.updatedAt()).append('\n')
                .append("explanation_b64=").append(encodeNullable(plan.explanation())).append('\n')
                .append("item_count=").append(plan.items().size()).append('\n');
        for (int index = 0; index < plan.items().size(); index++) {
            PlanItem item = plan.items().get(index);
            content.append("item.").append(index).append(".status=")
                    .append(item.status()).append('\n');
            content.append("item.").append(index).append(".step_b64=")
                    .append(encodeText(item.step())).append('\n');
        }
        return payload(PLAN_UPDATED, content.toString());
    }

    /** 解码已提交 usage 事件，用于返回首次提交的精确结果并阻止 eventId 复用。 */
    static GoalUsageFact decodeGoalUsage(StableRolloutPayload payload) {
        requireType(payload, GOAL_USAGE_RECORDED);
        Map<String, String> fields = parseFields(payload.content());
        ThreadGoal resultingGoal = decodeGoal(fields);
        return new GoalUsageFact(
                UUID.fromString(required(fields, "expected_goal_id")),
                Long.parseLong(required(fields, "token_delta")),
                Long.parseLong(required(fields, "time_delta_seconds")),
                resultingGoal
        );
    }

    /**
     * 解码已提交的控制面部分更新，用于幂等重试时返回首次提交的精确 Goal 快照。
     */
    static GoalControlPlaneUpdateFact decodeGoalControlPlaneUpdate(StableRolloutPayload payload) {
        requireType(payload, GOAL_CONTROL_PLANE_UPDATED);
        Map<String, String> fields = parseFields(payload.content());
        Optional<String> objective = parseOptionalText(
                fields,
                "objective_present",
                "requested_objective_b64"
        );
        Optional<GoalStatus> status = parseOptionalValue(
                fields,
                "status_present",
                "requested_status",
                value -> GoalStatus.valueOf(value)
        );
        Optional<Long> tokenBudget = parseOptionalValue(
                fields,
                "token_budget_present",
                "requested_token_budget",
                Long::valueOf
        );
        return new GoalControlPlaneUpdateFact(
                objective,
                status,
                tokenBudget,
                decodeGoal(fields)
        );
    }

    /** 解码 Goal 创建或状态更新事件中的完整结果快照。 */
    static ThreadGoal decodeGoalSnapshot(StableRolloutPayload payload, String expectedType) {
        requireType(payload, expectedType);
        return decodeGoal(parseFields(payload.content()));
    }

    /** 为 Goal 创建生成稳定幂等事件标识。 */
    static UUID goalCreatedEventId(UUID goalId) {
        return deterministicUuid("goal-created:" + goalId);
    }

    /** 为基于旧 revision 的状态更新生成稳定幂等事件标识。 */
    static UUID goalStatusEventId(GoalRevisionFence fence, GoalStatus status) {
        return deterministicUuid("goal-status:" + fence.goalId() + ':' + fence.revision() + ':' + status);
    }

    /** 为已有 Goal 的控制面部分更新生成稳定幂等事件标识。 */
    static UUID goalControlPlaneUpdateEventId(
            GoalRevisionFence fence,
            Optional<String> objective,
            Optional<GoalStatus> status,
            Optional<Long> tokenBudget
    ) {
        String stableInput = "goal-control-plane-update:" + fence.goalId() + ':' + fence.revision()
                + ":objective=" + objective.map(GoalPlanRolloutPayloadCodec::encodeText).orElse("-")
                + ":status=" + status.map(Enum::name).orElse("-")
                + ":token-budget=" + tokenBudget.map(String::valueOf).orElse("-");
        return deterministicUuid(stableInput);
    }

    /** 为基于旧 revision 的清除操作生成稳定幂等事件标识。 */
    static UUID goalClearedEventId(GoalRevisionFence fence) {
        return deterministicUuid("goal-cleared:" + fence.goalId() + ':' + fence.revision());
    }

    /** 为完整计划 revision 和内容生成稳定幂等事件标识。 */
    static UUID planUpdatedEventId(TaskPlan plan, StableRolloutPayload payload) {
        return deterministicUuid(
                "plan-updated:" + plan.taskId() + ':' + plan.revision() + ':' + payload.contentSha256()
        );
    }

    /** 判断已提交事件是否与当前 Thread 和期望载荷完全一致。 */
    static boolean sameEvent(
            MySqlGoalPlanRolloutWriter.PersistedStableEvent event,
            UUID threadId,
            StableRolloutPayload payload
    ) {
        return event.threadId().equals(threadId)
                && event.payload().canonicalForm().equals(payload.canonicalForm());
    }

    /** 把完整 Goal 快照编码为固定顺序字段。 */
    private static String encodeGoal(ThreadGoal goal) {
        return "thread_id=" + goal.threadId() + '\n'
                + "goal_id=" + goal.goalId() + '\n'
                + "revision=" + goal.revision() + '\n'
                + "objective_b64=" + encodeText(goal.objective()) + '\n'
                + "status=" + goal.status() + '\n'
                + "token_budget=" + (goal.tokenBudget() == null ? "-" : goal.tokenBudget()) + '\n'
                + "tokens_used=" + goal.tokensUsed() + '\n'
                + "time_used_seconds=" + goal.timeUsedSeconds() + '\n'
                + "created_at=" + goal.createdAt() + '\n'
                + "updated_at=" + goal.updatedAt() + '\n';
    }

    /** 从稳定字段还原完整 Goal 快照。 */
    private static ThreadGoal decodeGoal(Map<String, String> fields) {
        String tokenBudget = required(fields, "token_budget");
        return new ThreadGoal(
                UUID.fromString(required(fields, "goal_id")),
                UUID.fromString(required(fields, "thread_id")),
                Long.parseLong(required(fields, "revision")),
                decodeText(required(fields, "objective_b64")),
                GoalStatus.valueOf(required(fields, "status")),
                "-".equals(tokenBudget) ? null : Long.parseLong(tokenBudget),
                Long.parseLong(required(fields, "tokens_used")),
                Long.parseLong(required(fields, "time_used_seconds")),
                Instant.parse(required(fields, "created_at")),
                Instant.parse(required(fields, "updated_at"))
        );
    }

    /** 创建包含 SHA-256 的稳定载荷。 */
    private static StableRolloutPayload payload(String type, String content) {
        return StableRolloutPayload.of(type, PAYLOAD_VERSION, content);
    }

    /** 校验载荷类型和版本后再执行领域解码。 */
    private static void requireType(StableRolloutPayload payload, String expectedType) {
        Objects.requireNonNull(payload, "payload 不能为空");
        if (!expectedType.equals(payload.payloadType()) || payload.payloadVersion() != PAYLOAD_VERSION) {
            throw new IllegalStateException("eventId 已绑定到其他 Rollout 事实");
        }
    }

    /** 解析不包含未编码换行符的固定 key=value 文本。 */
    private static Map<String, String> parseFields(String content) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (String line : content.split("\\n")) {
            if (line.isEmpty()) {
                continue;
            }
            int separator = line.indexOf('=');
            if (separator <= 0) {
                throw new IllegalStateException("Goal Rollout 载荷格式损坏");
            }
            String previous = fields.put(line.substring(0, separator), line.substring(separator + 1));
            if (previous != null) {
                throw new IllegalStateException("Goal Rollout 载荷包含重复字段");
            }
        }
        return fields;
    }

    /** 读取必需字段，缺失时失败关闭。 */
    private static String required(Map<String, String> fields, String key) {
        String value = fields.get(key);
        if (value == null) {
            throw new IllegalStateException("Goal Rollout 载荷缺少字段: " + key);
        }
        return value;
    }

    /** 按显式 present 字段解码可选 Base64 文本，拒绝不一致的哨兵组合。 */
    private static Optional<String> parseOptionalText(
            Map<String, String> fields,
            String presentKey,
            String valueKey
    ) {
        boolean present = parsePresence(fields, presentKey);
        String value = required(fields, valueKey);
        if (!present) {
            if (!"-".equals(value)) {
                throw new IllegalStateException("Goal Rollout 可选文本字段状态不一致: " + valueKey);
            }
            return Optional.empty();
        }
        return Optional.of(decodeText(value));
    }

    /** 按显式 present 字段解码可选标量，拒绝缺失值与伪造哨兵。 */
    private static <T> Optional<T> parseOptionalValue(
            Map<String, String> fields,
            String presentKey,
            String valueKey,
            java.util.function.Function<String, T> decoder
    ) {
        boolean present = parsePresence(fields, presentKey);
        String value = required(fields, valueKey);
        if (!present) {
            if (!"-".equals(value)) {
                throw new IllegalStateException("Goal Rollout 可选字段状态不一致: " + valueKey);
            }
            return Optional.empty();
        }
        if ("-".equals(value)) {
            throw new IllegalStateException("Goal Rollout 可选字段缺少值: " + valueKey);
        }
        return Optional.of(decoder.apply(value));
    }

    /** 严格解析稳定载荷中的布尔存在标记。 */
    private static boolean parsePresence(Map<String, String> fields, String key) {
        return switch (required(fields, key)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalStateException("Goal Rollout 存在标记非法: " + key);
        };
    }

    /** 使用无换行的 Base64 编码任意 UTF-8 用户正文。 */
    private static String encodeText(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    /** 对可空文本使用短横线哨兵；非空文本仍采用 Base64。 */
    private static String encodeNullable(String value) {
        return value == null ? "-" : encodeText(value);
    }

    /** 解码 UTF-8 Base64 正文，非法编码视为 canonical 数据损坏。 */
    private static String decodeText(String value) {
        try {
            return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("Goal Rollout Base64 正文损坏", exception);
        }
    }

    /** 使用稳定 UTF-8 名称生成 UUID，保证同一领域事实跨重试不变化。 */
    private static UUID deterministicUuid(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
    }

    /** 保存已提交 usage 事件的输入和精确结果。 */
    record GoalUsageFact(
            UUID expectedGoalId,
            long tokenDelta,
            long timeDeltaSeconds,
            ThreadGoal resultingGoal
    ) {

        /** 校验解码后的字段存在且使用量增量非负。 */
        GoalUsageFact {
            Objects.requireNonNull(expectedGoalId, "expectedGoalId 不能为空");
            Objects.requireNonNull(resultingGoal, "resultingGoal 不能为空");
            if (tokenDelta < 0 || timeDeltaSeconds < 0) {
                throw new IllegalStateException("Goal usage Rollout 包含负数增量");
            }
        }

        /** 判断重试调用是否与首次提交使用完全相同的业务输入。 */
        boolean matches(UUID goalId, long tokens, long seconds) {
            return expectedGoalId.equals(goalId)
                    && tokenDelta == tokens
                    && timeDeltaSeconds == seconds;
        }
    }

    /** 保存已提交控制面更新的可选输入和精确结果快照。 */
    record GoalControlPlaneUpdateFact(
            Optional<String> objective,
            Optional<GoalStatus> status,
            Optional<Long> tokenBudget,
            ThreadGoal resultingGoal
    ) {

        /** 校验解码出的可选字段和结果快照完整，且预算保持正数。 */
        GoalControlPlaneUpdateFact {
            Objects.requireNonNull(objective, "objective 不能为空");
            Objects.requireNonNull(status, "status 不能为空");
            Objects.requireNonNull(tokenBudget, "tokenBudget 不能为空");
            Objects.requireNonNull(resultingGoal, "resultingGoal 不能为空");
            if (objective.isEmpty() && status.isEmpty() && tokenBudget.isEmpty()) {
                throw new IllegalStateException("Goal control-plane Rollout 不包含更新字段");
            }
            tokenBudget.ifPresent(value -> {
                if (value < 1) {
                    throw new IllegalStateException("Goal control-plane Rollout 包含非法预算");
                }
            });
        }

        /** 判断重试调用是否与首次提交具有完全相同的规范化输入。 */
        boolean matches(
                Optional<String> candidateObjective,
                Optional<GoalStatus> candidateStatus,
                Optional<Long> candidateTokenBudget
        ) {
            return objective.equals(candidateObjective)
                    && status.equals(candidateStatus)
                    && tokenBudget.equals(candidateTokenBudget);
        }
    }
}
