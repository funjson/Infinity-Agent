package dev.infinityagent.model.openai.stream;

import com.openai.core.http.AsyncStreamResponse;
import dev.infinityagent.domain.cancellation.CancellationRequestedException;
import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.model.exception.ModelErrorKind;
import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.model.openai.error.OpenAiErrorMapper;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 把 SDK 异步流转换为 Runtime 可取消、带背压的同步拉取游标。
 *
 * <p>异步只停留在线协议适配边界。Runtime 仍以普通调用栈逐事件裁决，不需要传播
 * CompletableFuture。固定容量队列让供应商回调线程在消费者变慢时形成背压，避免文本
 * delta 无限制占用内存。取消会关闭 SDK 流并向等待中的 {@link #next} 投递关闭信号。</p>
 *
 * @param <T> SDK 流事件类型
 */
public final class AsyncSdkEventCursor<T> implements AutoCloseable {
    private static final int BUFFER_CAPACITY = 256;
    private static final long OFFER_WAIT_MILLIS = 100L;

    private final AsyncStreamResponse<T> source;
    private final BlockingQueue<CursorSignal<T>> signals = new ArrayBlockingQueue<>(
            BUFFER_CAPACITY
    );
    private final AtomicBoolean closed = new AtomicBoolean();

    /**
     * 订阅 SDK 异步流，并把回调顺序映射到有界事件队列。
     *
     * @param source SDK 异步流
     */
    public AsyncSdkEventCursor(AsyncStreamResponse<T> source) {
        this.source = Objects.requireNonNull(source, "source 不能为空");
        source.subscribe(new AsyncStreamResponse.Handler<>() {
            /** 按 SDK 回调顺序发布一个供应商事件。 */
            @Override
            public void onNext(T value) {
                publish(new CursorItem<>(Objects.requireNonNull(value, "value 不能为空")));
            }

            /** 把物理完成或底层失败转换成唯一的游标终止信号。 */
            @Override
            public void onComplete(Optional<Throwable> error) {
                if (error.isPresent()) {
                    publish(new CursorFailure<>(error.orElseThrow()));
                } else {
                    publish(new CursorEnd<>());
                }
            }
        });
    }

    /**
     * 拉取下一条 SDK 事件；物理流结束时返回空结果。
     *
     * @param cancellationSignal 当前任务取消信号
     * @return 下一条事件或物理 EOF
     */
    public Optional<T> next(CancellationSignal cancellationSignal) {
        Objects.requireNonNull(cancellationSignal, "cancellationSignal 不能为空");
        cancellationSignal.throwIfCancellationRequested();
        try {
            CursorSignal<T> signal = signals.take();
            cancellationSignal.throwIfCancellationRequested();
            if (signal instanceof CursorItem<?> item) {
                return Optional.of(castValue(item.value()));
            }
            if (signal instanceof CursorFailure<?> failure) {
                if (failure.error() instanceof RuntimeException runtimeFailure) {
                    throw OpenAiErrorMapper.map(runtimeFailure);
                }
                throw new ModelException(
                        ModelErrorKind.RETRYABLE_TRANSPORT,
                        "模型异步流异常结束",
                        failure.error()
                );
            }
            return Optional.empty();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            cancellationSignal.throwIfCancellationRequested();
            throw new ModelException(
                    ModelErrorKind.RETRYABLE_TRANSPORT,
                    "等待模型流事件时线程被中断",
                    interrupted
            );
        } catch (CancellationRequestedException cancellation) {
            throw cancellation;
        }
    }

    /**
     * 关闭 SDK 流并唤醒正在等待事件的 Runtime 调用栈。
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        // 先放入本地关闭事实再释放远程连接，确保 SDK close 较慢时等待线程仍可退出。
        signals.clear();
        signals.offer(new CursorEnd<>());
        source.close();
    }

    /**
     * 在有界队列中发布信号；关闭后丢弃晚到回调。
     */
    private void publish(CursorSignal<T> signal) {
        while (!closed.get()) {
            try {
                if (signals.offer(signal, OFFER_WAIT_MILLIS, TimeUnit.MILLISECONDS)) {
                    return;
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                close();
                return;
            }
        }
    }

    /**
     * 把只在本类有界队列内流转的事件值恢复为游标声明类型。
     */
    @SuppressWarnings("unchecked")
    private T castValue(Object value) {
        return (T) value;
    }

    /** SDK 回调到 Runtime 游标之间的内部信号。 */
    private sealed interface CursorSignal<T> permits CursorItem, CursorFailure, CursorEnd {
    }

    /** 保存一条正常 SDK 事件。 */
    private record CursorItem<T>(T value) implements CursorSignal<T> {
    }

    /** 保存 SDK 异步流的终止异常。 */
    private record CursorFailure<T>(Throwable error) implements CursorSignal<T> {
    }

    /** 表示正常物理 EOF 或由取消触发的本地关闭。 */
    private record CursorEnd<T>() implements CursorSignal<T> {
    }
}
