package dev.infinityagent.model;

import java.util.Set;

/**
 * 暴露当前进程可以发现的模型供应商目录。
 *
 * <p>该接口只用于管理界面或诊断端点展示供应商，不是模型授权或任务准入依据。
 * 创建 Thread 必须通过 {@code ModelInfoCatalog} 校验完整的 {@code ModelRef}；Runtime
 * 仍然只通过 {@link ModelGateway} 发起模型调用。</p>
 */
public interface ModelProviderCatalog {

    /**
     * 返回当前可以发现的供应商标识。
     *
     * @return 不可变供应商标识集合
     */
    Set<String> providerIds();

    /**
     * 判断供应商是否可以被发现。
     *
     * @param providerId 供应商标识
     * @return 可以发现时为 {@code true}
     */
    boolean supports(String providerId);
}
