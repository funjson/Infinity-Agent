package dev.infinityagent.model.info;

import dev.infinityagent.domain.model.ModelRef;

/**
 * 按模型引用解析静态模型信息。
 */
public interface ModelInfoCatalog {
    /**
     * 返回指定模型的静态信息；未登记模型必须拒绝执行。
     *
     * @param modelRef 模型引用
     * @return 模型静态信息
     */
    ModelInfo require(ModelRef modelRef);
}
