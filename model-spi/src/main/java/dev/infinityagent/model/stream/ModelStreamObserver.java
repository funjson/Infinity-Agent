package dev.infinityagent.model.stream;

import java.util.Objects;

/**
 * 接收一次模型调用产生的 Provider 无关流式观察事件。
 *
 * <p>观察器在模型读取线程中同步调用，必须快速返回，不得记录 Prompt、文本正文或工具
 * 参数到日志。需要网络广播的实现应把事件复制到自己的有界队列，不能阻塞供应商连接。</p>
 */
@FunctionalInterface
public interface ModelStreamObserver {
    /** 不消费任何增量的默认观察器。 */
    ModelStreamObserver NONE = event -> { };

    /**
     * 接收一条已经归一化的模型流事件。
     *
     * @param event 当前事件
     */
    void onEvent(ModelStreamEvent event);

    /**
     * 依次调用当前观察器和后续观察器。
     *
     * @param next 后续观察器
     * @return 组合后的同步观察器
     */
    default ModelStreamObserver andThen(ModelStreamObserver next) {
        Objects.requireNonNull(next, "next must not be null");
        return event -> {
            onEvent(event);
            next.onEvent(event);
        };
    }
}
