package dev.infinityagent.appserver.transport;

import org.junit.jupiter.api.Test;

import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 验证 stdio 输入不会因无换行大消息无限占用内存。
 */
class BoundedLineReaderTest {
    /** 正常读取 CRLF 和 EOF 尾行。 */
    @Test
    void readsNormalLines() throws Exception {
        try (BoundedLineReader reader = new BoundedLineReader(
                new StringReader("first\r\nsecond"),
                16
        )) {
            assertEquals("first", reader.readLine());
            assertEquals("second", reader.readLine());
            assertEquals(null, reader.readLine());
        }
    }

    /** 超限后排空当前行并允许读取下一条消息。 */
    @Test
    void drainsOversizedLine() throws Exception {
        try (BoundedLineReader reader = new BoundedLineReader(
                new StringReader("123456\nok\n"),
                4
        )) {
            assertThrows(ProtocolLineTooLongException.class, reader::readLine);
            assertEquals("ok", reader.readLine());
        }
    }
}
