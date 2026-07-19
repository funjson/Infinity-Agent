package dev.infinityagent.controlplane.api.error;

import dev.infinityagent.domain.model.ModelRef;

import java.util.Objects;

/**
 * 表示客户端请求的精确模型引用未登记在当前 {@code ModelInfoCatalog} 中。
 *
 * <p>该异常不把供应商异常正文暴露给 HTTP 客户端。供应商目录只用于发现，
 * 控制面的模型准入始终由精确 {@link ModelRef} 目录裁决。</p>
 */
public final class ModelNotRegisteredException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    /**
     * 未登记的精确模型引用，仅供当前进程内安全诊断和测试使用。
     *
     * <p>异常可能被 Java 序列化机制处理，而领域值对象不承担跨进程序列化协议，
     * 因此该诊断字段明确排除在异常序列化载荷之外。</p>
     */
    private final transient ModelRef modelRef;

    /**
     * 创建精确模型未登记异常。
     *
     * @param modelRef 未登记的模型引用
     * @param cause 模型目录返回的标准异常
     */
    public ModelNotRegisteredException(ModelRef modelRef, Throwable cause) {
        super("请求的模型未登记", cause);
        this.modelRef = Objects.requireNonNull(modelRef, "modelRef 不能为空");
    }

    /**
     * 返回未登记的精确模型引用。
     *
     * @return 供应商与模型组成的不可变引用
     */
    public ModelRef modelRef() {
        return modelRef;
    }
}
