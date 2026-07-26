package dev.infinityagent.controlplane.memory;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 在 Rollout 进入记忆模型或持久化记忆前移除常见凭证形态。
 *
 * <p>该过滤是纵深防御而非授权机制。日志仍然禁止记录 Rollout 和记忆正文。</p>
 */
public final class MemorySecretRedactor {
    private static final Pattern BEARER = Pattern.compile(
            "(?i)(authorization\\s*[:=]\\s*bearer\\s+)[^\\s,;]+"
    );
    private static final Pattern ASSIGNMENT = Pattern.compile(
            "(?i)((?:api[_-]?key|token|secret|password)\\s*[:=]\\s*)[^\\s,;]+"
    );
    private static final Pattern PRIVATE_KEY = Pattern.compile(
            "(?s)-----BEGIN [A-Z ]*PRIVATE KEY-----.*?-----END [A-Z ]*PRIVATE KEY-----"
    );

    /** 返回脱敏后的文本，并保留足够上下文供模型理解失败过程。 */
    public String redact(String value) {
        String result = Objects.requireNonNull(value, "value 不能为空");
        result = BEARER.matcher(result).replaceAll("$1[REDACTED]");
        result = ASSIGNMENT.matcher(result).replaceAll("$1[REDACTED]");
        return PRIVATE_KEY.matcher(result).replaceAll("[REDACTED_PRIVATE_KEY]");
    }
}
