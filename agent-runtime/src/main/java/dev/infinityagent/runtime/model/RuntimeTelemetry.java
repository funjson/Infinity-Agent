package dev.infinityagent.runtime.model;

import dev.infinityagent.model.output.ModelUsage;
import dev.infinityagent.model.request.ModelRequest;

/**
 * 定义 Runtime 模型调用的供应商无关遥测边界。
 *
 * <p>Runtime 只传递低基数标识、状态和 Token 计数，不向实现暴露 Prompt、响应正文、
 * 工具参数或 Secret。OpenTelemetry 是控制面的基础设施适配。</p>
 */
@FunctionalInterface
public interface RuntimeTelemetry {
    /**
     * 开始一次模型调用 Span。
     *
     * @param request 模型请求安全元数据
     * @return 必须关闭的调用作用域
     */
    ModelCallScope openModelCall(ModelRequest request);

    /**
     * 返回不记录遥测的空实现。
     */
    static RuntimeTelemetry noop() {
        return request -> ModelCallScope.NOOP;
    }

    /**
     * 表示一次模型调用的完成或失败作用域。
     */
    interface ModelCallScope extends AutoCloseable {
        /** 空调用作用域。 */
        ModelCallScope NOOP = new ModelCallScope() {
            /**
             * 空实现不记录成功用量。
             */
            @Override
            public void success(ModelUsage usage) {
            }

            /**
             * 空实现不记录失败异常。
             */
            @Override
            public void failure(Throwable failure) {
            }

            /**
             * 空实现无需释放资源。
             */
            @Override
            public void close() {
            }
        };

        /**
         * 标记模型调用成功并附加 Token 计数。
         */
        void success(ModelUsage usage);

        /**
         * 标记模型调用失败，只允许记录异常类型。
         */
        void failure(Throwable failure);

        /**
         * 结束调用 Span。
         */
        @Override
        void close();
    }
}
