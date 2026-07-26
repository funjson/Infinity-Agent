package dev.infinityagent.controlplane.governance;

import dev.infinityagent.model.output.ModelUsage;
import dev.infinityagent.model.request.ModelRequest;
import dev.infinityagent.runtime.model.RuntimeTelemetry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;

import java.util.Objects;

/**
 * 使用 Micrometer Observation 把 Runtime 模型调用导出到 OpenTelemetry。
 */
public final class MicrometerRuntimeTelemetry implements RuntimeTelemetry {
    private final ObservationRegistry registry;

    /**
     * 创建 Micrometer 遥测适配器。
     */
    public MicrometerRuntimeTelemetry(ObservationRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry 不能为空");
    }

    /**
     * 开始模型调用 Observation，并只附加低基数供应商和模型标识。
     */
    @Override
    public ModelCallScope openModelCall(ModelRequest request) {
        Observation observation = Observation
                .createNotStarted("infinity.agent.model.call", registry)
                .lowCardinalityKeyValue("provider", request.modelRef().providerId())
                .lowCardinalityKeyValue("model", request.modelRef().modelId())
                .start();
        return new ObservationScope(observation);
    }

    /**
     * 把 Runtime 调用作用域映射到 Micrometer Observation。
     */
    private static final class ObservationScope implements ModelCallScope {
        private final Observation observation;

        /**
         * 创建 Observation 作用域。
         */
        private ObservationScope(Observation observation) {
            this.observation = observation;
        }

        /**
         * 附加 Token 计数并标记成功。
         */
        @Override
        public void success(ModelUsage usage) {
            observation.highCardinalityKeyValue(
                    "input.tokens",
                    Long.toString(usage.inputTokens())
            );
            observation.highCardinalityKeyValue(
                    "output.tokens",
                    Long.toString(usage.outputTokens())
            );
        }

        /**
         * 标记异常；Observation 实现负责只导出异常类型和受控栈信息。
         */
        @Override
        public void failure(Throwable failure) {
            observation.error(failure);
        }

        /**
         * 结束 Observation。
         */
        @Override
        public void close() {
            observation.stop();
        }
    }
}
