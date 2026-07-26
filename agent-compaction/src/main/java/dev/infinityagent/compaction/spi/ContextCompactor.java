package dev.infinityagent.compaction.spi;

import dev.infinityagent.compaction.model.CompactionRequest;
import dev.infinityagent.compaction.model.CompactionResult;
import dev.infinityagent.domain.cancellation.CancellationSignal;

/**
 * 定义 Local 或 Remote 上下文压缩适配器。
 */
@FunctionalInterface
public interface ContextCompactor {
    /**
     * 把完整历史前缀压缩为可继续推理的 Replacement History 摘要。
     *
     * @param request 固定压缩请求
     * @param cancellationSignal 协作式取消信号
     * @return 压缩结果
     */
    CompactionResult compact(
            CompactionRequest request,
            CancellationSignal cancellationSignal
    );
}
