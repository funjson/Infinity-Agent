package dev.infinityagent.rollout.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * 保存已经由上层编码的稳定 Rollout 载荷及其 SHA-256 摘要。
 *
 * @param payloadType 载荷语义类型
 * @param payloadVersion 载荷结构版本
 * @param content 稳定编码后的正文
 * @param contentSha256 正文 SHA-256
 */
public record StableRolloutPayload(
        String payloadType,
        int payloadVersion,
        String content,
        String contentSha256
) implements RolloutPayload {

    /** 校验载荷标识、版本、正文和内容摘要。 */
    public StableRolloutPayload {
        payloadType = requireText(payloadType, "payloadType");
        content = Objects.requireNonNull(content, "content 不能为空");
        contentSha256 = requireSha256(contentSha256);
        if (payloadVersion <= 0) {
            throw new IllegalArgumentException("payloadVersion 必须大于零");
        }
        if (!contentSha256.equals(sha256(content))) {
            throw new IllegalArgumentException("contentSha256 与载荷正文不一致");
        }
    }

    /** 根据稳定正文计算摘要并创建载荷。 */
    public static StableRolloutPayload of(
            String payloadType,
            int payloadVersion,
            String content
    ) {
        Objects.requireNonNull(content, "content 不能为空");
        return new StableRolloutPayload(
                payloadType,
                payloadVersion,
                content,
                sha256(content)
        );
    }

    /** 返回包含类型、版本、摘要和正文的规范表示。 */
    @Override
    public String canonicalForm() {
        return payloadType + '\n' + payloadVersion + '\n' + contentSha256 + '\n' + content;
    }

    /** 校验普通文本字段非空。 */
    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field + " 不能为空");
        String normalized = value.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException(field + " 不能为空白");
        }
        return normalized;
    }

    /** 校验 SHA-256 使用小写十六进制稳定表示。 */
    private static String requireSha256(String value) {
        String normalized = requireText(value, "contentSha256");
        if (!normalized.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("contentSha256 必须是 64 位小写十六进制");
        }
        return normalized;
    }

    /** 使用 JDK 实现计算 UTF-8 正文的 SHA-256。 */
    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", impossible);
        }
    }
}
