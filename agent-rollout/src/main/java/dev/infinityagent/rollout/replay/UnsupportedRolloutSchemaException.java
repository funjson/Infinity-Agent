package dev.infinityagent.rollout.replay;

import java.io.Serial;

/**
 * 表示 Replay 遇到当前代码无法解释的 Rollout envelope 版本。
 *
 * <p>未知版本必须失败关闭，禁止跳过记录后继续构造一个看似完整但事实缺失的会话。</p>
 */
public final class UnsupportedRolloutSchemaException extends RolloutReplayException {
    @Serial
    private static final long serialVersionUID = 1L;

    /** 根据不支持的版本创建异常。 */
    public UnsupportedRolloutSchemaException(int schemaVersion) {
        super("不支持的 Rollout schemaVersion: " + schemaVersion);
    }
}
