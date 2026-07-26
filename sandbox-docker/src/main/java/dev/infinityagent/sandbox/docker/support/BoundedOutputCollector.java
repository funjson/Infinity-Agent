package dev.infinityagent.sandbox.docker.support;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 持续排空进程输出并只保留有界 UTF-8 预览。
 */
public final class BoundedOutputCollector {
    private final long maximumBytes;

    /**
     * 创建指定预览上限的收集器。
     *
     * @param maximumBytes 最大保留字节数
     */
    public BoundedOutputCollector(long maximumBytes) {
        if (maximumBytes < 1 || maximumBytes > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("maximumBytes 超出支持范围");
        }
        this.maximumBytes = maximumBytes;
    }

    /**
     * 排空输入流，即使超出预览预算也继续读取，防止子进程管道阻塞。
     *
     * @param input 进程输出流
     * @return 有界预览
     * @throws IOException 读取失败
     */
    public CollectedOutput collect(InputStream input) throws IOException {
        ByteArrayOutputStream retained = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0;
        int read;
        while ((read = input.read(buffer)) >= 0) {
            total += read;
            int available = (int) Math.min(read, Math.max(0, maximumBytes - retained.size()));
            if (available > 0) {
                retained.write(buffer, 0, available);
            }
        }
        return new CollectedOutput(
                retained.toString(StandardCharsets.UTF_8),
                total > maximumBytes,
                total
        );
    }

    /**
     * 保存输出预览、截断标记和真实排空字节数。
     */
    public record CollectedOutput(String preview, boolean truncated, long totalBytes) {
    }
}
