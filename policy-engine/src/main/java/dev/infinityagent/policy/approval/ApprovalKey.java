package dev.infinityagent.policy.approval;

import java.util.Objects;

/**
 * 表示可被审批缓存精确识别的一项授权键。
 *
 * <p>工具处理器应在参数解析后生成路径级、命令级或外部资源级键。
 * 键值可能包含敏感资源名称，因此只参与匹配和持久化，禁止写入日志。</p>
 */
public record ApprovalKey(
        String namespace,
        String value
) implements Comparable<ApprovalKey> {
    /**
     * 校验命名空间和值，确保审批键能够稳定排序和比较。
     */
    public ApprovalKey {
        namespace = requireText(namespace, "namespace");
        value = requireText(value, "value");
    }

    /**
     * 按命名空间和值形成稳定顺序，供审批请求去重和持久化使用。
     */
    @Override
    public int compareTo(ApprovalKey other) {
        Objects.requireNonNull(other, "other must not be null");
        int namespaceOrder = namespace.compareTo(other.namespace);
        return namespaceOrder != 0 ? namespaceOrder : value.compareTo(other.value);
    }

    /**
     * 规范化非空文本字段。
     */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " must not be null");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return normalized;
    }
}
