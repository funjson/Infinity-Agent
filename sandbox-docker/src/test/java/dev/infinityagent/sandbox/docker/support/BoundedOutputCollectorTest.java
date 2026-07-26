package dev.infinityagent.sandbox.docker.support;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证输出超过预览预算后仍统计完整排空字节数。 */
class BoundedOutputCollectorTest {
    /** 验证预览截断不停止底层流读取。 */
    @Test
    void drainsBytesAfterPreviewLimit() throws Exception {
        byte[] content = "0123456789".getBytes(StandardCharsets.UTF_8);
        var output = new BoundedOutputCollector(4).collect(new ByteArrayInputStream(content));

        assertEquals("0123", output.preview());
        assertEquals(10, output.totalBytes());
        assertTrue(output.truncated());
    }
}
