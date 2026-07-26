package dev.infinityagent.rollout.model;

/**
 * 定义 Rollout 记录载荷的稳定契约。
 *
 * <p>核心模块不依赖 JSON 库。基础设施适配器可以把具体领域对象编码为稳定文本，
 * 但必须保留载荷类型、版本和校验摘要。回滚使用独立的类型化载荷，避免通过解析
 * 任意文本决定历史边界。</p>
 */
public sealed interface RolloutPayload permits StableRolloutPayload, RollbackMarkerPayload {

    /** 返回载荷类型标识。 */
    String payloadType();

    /** 返回载荷自身的结构版本。 */
    int payloadVersion();

    /**
     * 返回参与检查点指纹计算的规范表示。
     *
     * @return 与 JVM、数据库和序列化框架无关的稳定文本
     */
    String canonicalForm();
}
