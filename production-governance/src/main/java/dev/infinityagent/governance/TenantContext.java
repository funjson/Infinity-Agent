package dev.infinityagent.governance;

import dev.infinityagent.domain.tenant.TenantRef;

import java.util.Objects;

/**
 * 保存一次同步控制面请求已经认证的租户。
 *
 * <p>该上下文只负责把认证结果传到应用服务，后台任务必须从持久化 Thread 读取租户，
 * 不能继承提交线程的 ThreadLocal。</p>
 */
public final class TenantContext {
    private static final ThreadLocal<TenantRef> CURRENT = new ThreadLocal<>();

    /**
     * 工具类不允许实例化。
     */
    private TenantContext() {
    }

    /**
     * 返回当前认证租户；未安装认证过滤器时使用单租户兼容值。
     *
     * @return 当前租户
     */
    public static TenantRef current() {
        TenantRef value = CURRENT.get();
        return value == null ? TenantRef.defaultRef() : value;
    }

    /**
     * 在当前线程安装租户并返回自动恢复作用域。
     *
     * @param tenantRef 认证租户
     * @return 自动恢复作用域
     */
    public static Scope open(TenantRef tenantRef) {
        TenantRef previous = CURRENT.get();
        CURRENT.set(Objects.requireNonNull(tenantRef, "tenantRef 不能为空"));
        return () -> {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        };
    }

    /**
     * 表示可自动恢复上一租户上下文的同步作用域。
     */
    @FunctionalInterface
    public interface Scope extends AutoCloseable {
        /**
         * 恢复进入作用域之前的租户上下文。
         */
        @Override
        void close();
    }
}
