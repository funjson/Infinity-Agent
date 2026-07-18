
package dev.infinityagent.workspace.context;

import dev.infinityagent.workspace.path.WorkspaceAccessException;
import dev.infinityagent.workspace.path.WorkspaceAccessFailure;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;

/**
 * 提供严格 UTF-8 校验和不会截断多字节字符的有界文本转换。
 */
public final class Utf8Text {
    /**
     * 禁止创建纯静态工具类实例。
     */
    private Utf8Text() {
    }

    /**
     * 严格解码完整字节数组；非法 UTF-8 会被转换为稳定工作区错误。
     *
     * @param bytes 待解码字节
     * @param source 模型可见来源标签
     * @return UTF-8 文本
     */
    public static String decodeStrict(byte[] bytes, String source) {
        Objects.requireNonNull(bytes, "bytes 不能为空");
        try {
            CharBuffer decoded = decoder().decode(ByteBuffer.wrap(bytes));
            return decoded.toString();
        } catch (CharacterCodingException invalidUtf8) {
            throw new WorkspaceAccessException(
                    WorkspaceAccessFailure.BINARY_FILE_DENIED,
                    "文件不是有效 UTF-8 文本：" + source,
                    invalidUtf8
            );
        }
    }

    /**
     * 从文件前缀中取得不超过预算且保持 UTF-8 字符完整的文本。
     *
     * <p>调用方通常会额外读取四个字节用于判断截断。这里从预算位置向前寻找首个
     * 可严格解码的前缀，最多回退一个 UTF-8 字符的长度。</p>
     *
     * @param bytes 已读取文件前缀
     * @param maximumBytes 允许进入上下文的最大字节数
     * @param source 模型可见来源标签
     * @return 安全截断后的文本
     */
    public static String decodePrefix(byte[] bytes, int maximumBytes, String source) {
        Objects.requireNonNull(bytes, "bytes 不能为空");
        if (maximumBytes < 1) {
            throw new IllegalArgumentException("maximumBytes 必须大于零");
        }
        int limit = Math.min(bytes.length, maximumBytes);
        int minimum = Math.max(0, limit - 4);
        CharacterCodingException lastFailure = null;
        for (int length = limit; length >= minimum; length--) {
            try {
                return decoder().decode(ByteBuffer.wrap(bytes, 0, length)).toString();
            } catch (CharacterCodingException invalidBoundary) {
                lastFailure = invalidBoundary;
            }
        }
        byte[] fullCandidate = Arrays.copyOf(bytes, limit);
        try {
            return decoder().decode(ByteBuffer.wrap(fullCandidate)).toString();
        } catch (CharacterCodingException invalidUtf8) {
            throw new WorkspaceAccessException(
                    WorkspaceAccessFailure.BINARY_FILE_DENIED,
                    "文件不是有效 UTF-8 文本：" + source,
                    lastFailure == null ? invalidUtf8 : lastFailure
            );
        }
    }

    /**
     * 按 UTF-8 字节预算截断 Java 字符串，并显式返回是否发生截断。
     *
     * @param value 待限制文本
     * @param maximumBytes 最大 UTF-8 字节数
     * @return 有界文本
     */
    public static BoundedText bound(String value, int maximumBytes) {
        Objects.requireNonNull(value, "value 不能为空");
        if (maximumBytes < 1) {
            throw new IllegalArgumentException("maximumBytes 必须大于零");
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maximumBytes) {
            return new BoundedText(value, bytes.length, false);
        }
        String text = decodePrefix(bytes, maximumBytes, "模型上下文");
        return new BoundedText(text, text.getBytes(StandardCharsets.UTF_8).length, true);
    }

    /**
     * 创建每次调用独立的严格 UTF-8 解码器，避免解码器状态跨线程共享。
     */
    private static java.nio.charset.CharsetDecoder decoder() {
        return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
    }

    /**
     * 保存按字节预算截断后的文本、实际字节数和截断标记。
     *
     * @param text 有界文本
     * @param byteLength UTF-8 字节数
     * @param truncated 是否发生截断
     */
    public record BoundedText(String text, int byteLength, boolean truncated) {
        /**
         * 校验有界文本和实际字节数。
         */
        public BoundedText {
            text = Objects.requireNonNull(text, "text 不能为空");
            if (byteLength < 0) {
                throw new IllegalArgumentException("byteLength 不能为负数");
            }
        }
    }
}
