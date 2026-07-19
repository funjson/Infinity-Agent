package dev.infinityagent.model.openai.error;

import dev.infinityagent.domain.cancellation.CancellationRequestedException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 验证模型错误映射不会破坏 Runtime 的取消控制流。
 */
class OpenAiErrorMapperTest {

    /**
     * 取消异常必须原样抛出，不能转换成触发模型重试的传输异常。
     */
    @Test
    void 取消控制流不会被映射为供应商错误() {
        CancellationRequestedException cancellation = new CancellationRequestedException();

        CancellationRequestedException actual = assertThrows(
                CancellationRequestedException.class,
                () -> OpenAiErrorMapper.map(cancellation)
        );

        assertSame(cancellation, actual);
    }
}
