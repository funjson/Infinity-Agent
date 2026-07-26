package dev.infinityagent.memory.tool;

import dev.infinityagent.memory.model.MemoryDocument;

import java.util.List;

/**
 * 隔离长期记忆工具 JSON 协议与纯 Java 记忆领域模型。
 */
public interface MemoryToolArgumentCodec {

    /** 严格解析 search_memory 参数。 */
    SearchMemoryArguments decodeSearch(String argumentsJson);

    /** 严格解析 read_memory 参数。 */
    ReadMemoryArguments decodeRead(String argumentsJson);

    /** 编码紧凑搜索结果，不包含详细正文。 */
    String encodeSearchResult(List<MemoryDocument> documents);

    /** 编码一份带来源和时效状态的完整记忆。 */
    String encodeDocument(MemoryDocument document);
}
