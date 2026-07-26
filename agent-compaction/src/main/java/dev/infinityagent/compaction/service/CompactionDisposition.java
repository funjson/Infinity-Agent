package dev.infinityagent.compaction.service;

/**
 * 描述一次自动压缩检查的稳定结果。
 */
public enum CompactionDisposition {
    /** 当前历史尚未达到触发阈值。 */
    NOT_REQUIRED,
    /** 没有足够长且边界完整的历史前缀。 */
    NO_SAFE_PREFIX,
    /** 新 Replacement History 已原子安装。 */
    INSTALLED,
    /** 其他执行者已经修改历史或接管 Task。 */
    LOST_RACE,
    /** 压缩器失败，旧历史保持不变并允许普通采样继续。 */
    FALLBACK_TO_ORIGINAL
}
