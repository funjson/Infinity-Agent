package dev.infinityagent.controlplane.appserver;

import dev.infinityagent.appserver.server.AppServerConnection;
import dev.infinityagent.controlplane.stream.ThreadEventSignal;
import dev.infinityagent.model.stream.ModelStreamEvent;
import dev.infinityagent.model.stream.ModelStreamObserver;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 把 Runtime 增量和 Outbox 唤醒转发给当前 stdio 连接。
 *
 * <p>桥接器自身不缓存事件。客户端未连接时，模型 delta 被舍弃，权威 Item 仍保留在 Store；
 * 新连接订阅后会从 sequence 游标恢复。</p>
 */
public final class AppServerEventBridge implements ModelStreamObserver, ThreadEventSignal {
    private final AtomicReference<AppServerConnection> connection = new AtomicReference<>();

    /** 安装当前唯一 stdio 连接。 */
    public void attach(AppServerConnection value) {
        Objects.requireNonNull(value, "value 不能为空");
        if (!connection.compareAndSet(null, value)) {
            throw new IllegalStateException("App Server 已经存在活动连接");
        }
    }

    /** 仅在仍是同一连接时解除关联。 */
    public void detach(AppServerConnection value) {
        connection.compareAndSet(value, null);
    }

    /** 转发持久化 Item 唤醒。 */
    @Override
    public void signal(UUID threadId) {
        AppServerConnection current = connection.get();
        if (current != null) {
            current.signalThread(threadId);
        }
    }

    /** 转发不持久化的模型增量。 */
    @Override
    public void onEvent(ModelStreamEvent event) {
        AppServerConnection current = connection.get();
        if (current != null) {
            current.onEvent(event);
        }
    }
}
