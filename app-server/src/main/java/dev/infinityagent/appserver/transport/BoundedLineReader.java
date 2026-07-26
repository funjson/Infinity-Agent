package dev.infinityagent.appserver.transport;

import java.io.IOException;
import java.io.Reader;
import java.util.Objects;

/**
 * 从字符流读取有明确上限的协议行。
 *
 * <p>{@link java.io.BufferedReader#readLine()} 不限制单行大小。客户端若持续发送无换行内容，
 * 会让普通实现无限扩张内存，因此 App Server 在解析 JSON 前先执行该边界。</p>
 */
public final class BoundedLineReader implements AutoCloseable {
    private final Reader reader;
    private final int maximumCharacters;

    /** 创建有界行读取器。 */
    public BoundedLineReader(Reader reader, int maximumCharacters) {
        this.reader = Objects.requireNonNull(reader, "reader 不能为空");
        if (maximumCharacters < 1) {
            throw new IllegalArgumentException("maximumCharacters 必须为正数");
        }
        this.maximumCharacters = maximumCharacters;
    }

    /**
     * 读取下一行；流结束且没有剩余字符时返回 {@code null}。
     *
     * <p>超限后仍会排空到换行，避免下一次解析从同一条畸形消息中间开始。</p>
     */
    public String readLine() throws IOException {
        StringBuilder line = new StringBuilder(Math.min(4096, maximumCharacters));
        boolean exceeded = false;
        while (true) {
            int value = reader.read();
            if (value == -1 || value == '\n') {
                if (exceeded) {
                    throw new ProtocolLineTooLongException();
                }
                if (value == -1 && line.isEmpty()) {
                    return null;
                }
                int length = line.length();
                if (length > 0 && line.charAt(length - 1) == '\r') {
                    line.setLength(length - 1);
                }
                return line.toString();
            }
            if (!exceeded && line.length() < maximumCharacters) {
                line.append((char) value);
            } else {
                exceeded = true;
            }
        }
    }

    /** 关闭底层输入流。 */
    @Override
    public void close() throws IOException {
        reader.close();
    }
}
