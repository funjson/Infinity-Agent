package dev.infinityagent.workspace.file;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * 使用空字节和严格 UTF-8 解码识别不应进入模型上下文的二进制文件。
 */
public final class BinaryFileDetector {
    /**
     * 创建无状态二进制文件识别器。
     */
    public BinaryFileDetector() {
    }

    /**
     * 判断字节前缀是否包含空字节或无法按 UTF-8 严格解码。
     *
     * @param bytes 文件字节前缀
     * @return 应按二进制拒绝时返回 {@code true}
     */
    public boolean isBinary(byte[] bytes) {
        if (containsNullByte(bytes)) {
            return true;
        }
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes));
            return false;
        } catch (CharacterCodingException invalidUtf8) {
            return true;
        }
    }

    /**
     * 判断字节中是否存在文本文件不应包含的空字节。
     *
     * @param bytes 待检查字节
     * @return 包含空字节时返回 {@code true}
     */
    public boolean containsNullByte(byte[] bytes) {
        for (byte value : bytes) {
            if (value == 0) {
                return true;
            }
        }
        return false;
    }
}
