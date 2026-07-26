package dev.infinityagent.goal.model;

import java.util.Objects;
import java.util.UUID;

/**
 * 表示模型采样时捕获的 Goal 身份与修订栅栏。
 *
 * <p>Codex 公共 App Server 协议不向客户端暴露该对象；这是 Infinity 为多 JVM、MySQL
 * CAS 和旧执行者晚到结果增加的工程适配。</p>
 *
 * @param goalId 模型采样时的目标标识
 * @param revision 模型采样时的目标修订号
 */
public record GoalRevisionFence(UUID goalId, long revision) {

    /**
     * 校验目标标识存在且修订号为正数。
     */
    public GoalRevisionFence {
        Objects.requireNonNull(goalId, "goalId must not be null");
        if (revision < 1) {
            throw new IllegalArgumentException("revision must be positive");
        }
    }
}
