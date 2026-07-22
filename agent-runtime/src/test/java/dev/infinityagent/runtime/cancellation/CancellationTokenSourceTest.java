package dev.infinityagent.runtime.cancellation;

import dev.infinityagent.domain.cancellation.CancellationRegistration;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证任务取消回调在注册、解除和取消竞争中的稳定语义。
 */
class CancellationTokenSourceTest {

    /** 验证一次取消只触发一次已经注册的资源释放动作。 */
    @Test
    void 取消只触发一次已注册回调() {
        CancellationTokenSource source = new CancellationTokenSource();
        AtomicInteger callbacks = new AtomicInteger();
        source.onCancellation(callbacks::incrementAndGet);

        assertTrue(source.cancel(TaskAbortReason.USER_INTERRUPTED));
        assertFalse(source.cancel(TaskAbortReason.USER_INTERRUPTED));
        assertEquals(1, callbacks.get());
    }

    /** 验证正常完成的阻塞读取解除注册后不会再关闭已经移交的资源。 */
    @Test
    void 解除注册后取消不再触发回调() {
        CancellationTokenSource source = new CancellationTokenSource();
        AtomicInteger callbacks = new AtomicInteger();
        CancellationRegistration registration = source.onCancellation(callbacks::incrementAndGet);

        registration.close();
        assertTrue(source.cancel(TaskAbortReason.USER_INTERRUPTED));
        assertEquals(0, callbacks.get());
    }

    /** 验证在取消完成后注册资源关闭动作会立即执行，避免阻塞 I/O 错过通知。 */
    @Test
    void 取消后注册会立即触发回调() {
        CancellationTokenSource source = new CancellationTokenSource();
        AtomicInteger callbacks = new AtomicInteger();
        assertTrue(source.cancel(TaskAbortReason.USER_INTERRUPTED));

        source.onCancellation(callbacks::incrementAndGet);

        assertEquals(1, callbacks.get());
    }

    /** 验证一个失败的资源关闭动作不会阻断其余取消回调。 */
    @Test
    void 单个失败回调不阻断其他回调() {
        CancellationTokenSource source = new CancellationTokenSource();
        AtomicInteger callbacks = new AtomicInteger();
        source.onCancellation(() -> {
            throw new IllegalStateException("受控关闭失败");
        });
        source.onCancellation(callbacks::incrementAndGet);

        assertTrue(source.cancel(TaskAbortReason.USER_INTERRUPTED));
        assertEquals(1, callbacks.get());
    }
}
