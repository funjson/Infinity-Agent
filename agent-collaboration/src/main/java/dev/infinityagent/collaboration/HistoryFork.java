package dev.infinityagent.collaboration;

/**
 * 描述创建子代理时继承父会话历史的范围。
 *
 * @param mode 继承模式
 * @param turns LAST_N_TURNS 模式下的轮次数
 */
public record HistoryFork(Mode mode, int turns) {
    /**
     * 定义与 Codex spawn_agent 的 none、all 和最近 N 轮相同的历史范围。
     */
    public enum Mode {
        /** 子代理从空历史开始。 */
        NONE,
        /** 子代理继承父代理可证明安全的完整历史。 */
        ALL,
        /** 子代理只继承父代理最近若干完整 Turn。 */
        LAST_N_TURNS
    }

    /**
     * 校验历史范围；只有最近 N 轮模式允许正数 turns。
     */
    public HistoryFork {
        if (mode == null) {
            throw new IllegalArgumentException("历史继承模式不能为空");
        }
        if (mode == Mode.LAST_N_TURNS && turns < 1) {
            throw new IllegalArgumentException("最近轮数必须为正数");
        }
        if (mode != Mode.LAST_N_TURNS && turns != 0) {
            throw new IllegalArgumentException("当前历史继承模式不能设置轮数");
        }
    }

    /**
     * 返回不继承父历史的默认设置。
     *
     * @return 空历史范围
     */
    public static HistoryFork none() {
        return new HistoryFork(Mode.NONE, 0);
    }
}
