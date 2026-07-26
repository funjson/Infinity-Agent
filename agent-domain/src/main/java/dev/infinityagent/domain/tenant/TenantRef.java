package dev.infinityagent.domain.tenant;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 表示控制面已经认证并归一化的租户边界。
 *
 * <p>租户标识只用于隔离数据、配额、审计和凭证租约，不属于模型上下文，也不能由
 * 模型或仓库内容决定。</p>
 *
 * @param value 稳定租户标识
 */
public record TenantRef(String value) {
    private static final Pattern VALID = Pattern.compile("[a-z0-9][a-z0-9_-]{0,63}");
    private static final TenantRef DEFAULT = new TenantRef("default");

    /**
     * 校验租户标识长度和字符集，避免把未归一化外部输入写入授权主键。
     */
    public TenantRef {
        value = Objects.requireNonNull(value, "value 不能为空").strip().toLowerCase();
        if (!VALID.matcher(value).matches()) {
            throw new IllegalArgumentException("租户标识格式不合法");
        }
    }

    /**
     * 返回单租户兼容部署使用的默认租户。
     *
     * @return 默认租户引用
     */
    public static TenantRef defaultRef() {
        return DEFAULT;
    }
}
