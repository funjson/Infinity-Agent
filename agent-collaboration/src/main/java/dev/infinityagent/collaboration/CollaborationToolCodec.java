package dev.infinityagent.collaboration;

import java.util.Map;

/**
 * 隔离协作工具 JSON 编解码实现，避免核心模块依赖 Spring 或特定 Jackson 版本。
 */
public interface CollaborationToolCodec {
    /**
     * 把模型参数解析为键值映射。
     *
     * @param json 工具参数 JSON
     * @return 参数映射
     */
    Map<String, Object> decode(String json);

    /**
     * 把模型可见结果编码为 JSON。
     *
     * @param value 结果对象
     * @return JSON 文本
     */
    String encode(Object value);
}
