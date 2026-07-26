package dev.infinityagent.rollout.replay;

import java.io.Serial;

/**
 * 表示 Rollout 序列、关联关系、回滚边界或检查点完整性不满足重放不变量。
 */
public class RolloutReplayException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    /** 使用稳定错误信息创建 Replay 失败。 */
    public RolloutReplayException(String message) {
        super(message);
    }
}
