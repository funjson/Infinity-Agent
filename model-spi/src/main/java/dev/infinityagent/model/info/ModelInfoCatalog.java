package dev.infinityagent.model.info;

import dev.infinityagent.domain.model.ModelRef;

import java.util.List;

/**
 * 按模型引用解析静态模型信息。
 */
public interface ModelInfoCatalog {
    /**
     * 返回当前节点已经启用并登记的模型目录。
     *
     * <p>返回值只用于可信服务端适配器生成脱敏投影；调用方不得把
     * {@link ModelInfo} 中的基础指令或路由指纹直接暴露给客户端。</p>
     *
     * @return 按供应商和模型标识稳定排序的不可变目录
     */
    default List<ModelInfo> list() {
        // Runtime 测试和最小嵌入实现可能只需要精确解析；生产目录实现必须覆盖该方法。
        return List.of();
    }

    /**
     * 返回指定模型的静态信息；未登记模型必须拒绝执行。
     *
     * @param modelRef 模型引用
     * @return 模型静态信息
     */
    ModelInfo require(ModelRef modelRef);
}
