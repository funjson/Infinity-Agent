package dev.infinityagent.contextsource;

import dev.infinityagent.domain.cancellation.CancellationSignal;

/**
 * 定义 Web、RAG 或企业知识源查询端口。
 */
public interface ContextSource {
    /** 返回该来源的模型工具定义和检索元数据。 */
    ContextSourceDefinition definition();

    /** 使用原始结构化参数执行查询并持续观察取消信号。 */
    ContextSourceResult query(String argumentsJson, CancellationSignal cancellationSignal);
}
