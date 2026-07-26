package dev.infinityagent.model.openai.gateway;

import dev.infinityagent.domain.cancellation.CancellationSignal;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.model.ModelGateway;
import dev.infinityagent.model.exception.ModelException;
import dev.infinityagent.model.info.ModelCapabilities;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.model.protocol.ModelProtocol;
import dev.infinityagent.model.output.ModelStep;
import dev.infinityagent.model.output.ModelStopReason;
import dev.infinityagent.model.output.ModelTextOutput;
import dev.infinityagent.model.output.ModelUsage;
import dev.infinityagent.model.request.ModelRequest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoutingModelGatewayTest {
    @Test
    void 按供应商标识路由到对应网关() {
        ModelGateway openai = (request, cancellationSignal) -> new ModelStep(
                List.of(new ModelTextOutput("openai")),
                ModelStopReason.FINAL,
                ModelUsage.unknown()
        );
        ModelGateway deepseek = (request, cancellationSignal) -> new ModelStep(
                List.of(new ModelTextOutput("deepseek")),
                ModelStopReason.FINAL,
                ModelUsage.unknown()
        );
        ModelRef openaiRef = new ModelRef("openai", "test-model");
        ModelRef deepseekRef = new ModelRef("deepseek", "test-model");
        RoutingModelGateway gateway = new RoutingModelGateway(Map.of(
                "openai", openai,
                "deepseek", deepseek
        ), Map.of(
                openaiRef, new ModelInfo(openaiRef, ModelProtocol.OPENAI_RESPONSES,
                        ModelCapabilities.compatibleDefault(), "测试基础指令",
                        "default-v1", "default-route-v1"),
                deepseekRef, new ModelInfo(deepseekRef, ModelProtocol.OPENAI_CHAT_COMPLETIONS,
                        ModelCapabilities.compatibleDefault(), "测试基础指令",
                        "default-v1", "default-route-v1")
        ));

        ModelStep result = gateway.generate(request("deepseek"), CancellationSignal.NONE);

        assertEquals("deepseek", ((ModelTextOutput) result.outputs().getFirst()).text());
        assertTrue(gateway.supports("openai"));
    }

    @Test
    void 未注册供应商返回稳定模型异常() {
        ModelRef openaiRef = new ModelRef("openai", "test-model");
        RoutingModelGateway gateway = new RoutingModelGateway(Map.of(
                "openai",
                (request, cancellationSignal) -> new ModelStep(
                        List.of(),
                        ModelStopReason.FINAL,
                        ModelUsage.unknown()
                )
        ), Map.of(
                openaiRef,
                new ModelInfo(openaiRef, ModelProtocol.OPENAI_RESPONSES,
                        ModelCapabilities.compatibleDefault(), "测试基础指令",
                        "default-v1", "default-route-v1")
        ));

        assertThrows(
                ModelException.class,
                () -> gateway.generate(request("unknown"), CancellationSignal.NONE)
        );
    }

    /** 只枚举已建立路由且已登记的模型，并使用稳定排序。 */
    @Test
    void 模型目录按供应商和模型稳定排序() {
        ModelGateway gatewayDelegate = (request, cancellationSignal) -> new ModelStep(
                List.of(),
                ModelStopReason.FINAL,
                ModelUsage.unknown()
        );
        ModelRef deepseek = new ModelRef("deepseek", "deepseek-chat");
        ModelRef glmCode = new ModelRef("glm", "glm-5-code");
        ModelRef glm = new ModelRef("glm", "glm-5");
        RoutingModelGateway gateway = new RoutingModelGateway(
                Map.of("glm", gatewayDelegate, "deepseek", gatewayDelegate),
                Map.of(
                        glmCode, modelInfo(glmCode),
                        deepseek, modelInfo(deepseek),
                        glm, modelInfo(glm)
                )
        );

        assertEquals(
                List.of(deepseek, glm, glmCode),
                gateway.list().stream().map(ModelInfo::modelRef).toList()
        );
    }

    private static ModelRequest request(String providerId) {
        ModelRef modelRef = new ModelRef(providerId, "test-model");
        ModelProtocol protocol = "openai".equals(providerId)
                ? ModelProtocol.OPENAI_RESPONSES
                : ModelProtocol.OPENAI_CHAT_COMPLETIONS;
        ModelInfo modelInfo = new ModelInfo(
                modelRef, protocol, ModelCapabilities.compatibleDefault(),
                "测试基础指令", "default-v1", "default-route-v1"
        );
        return new ModelRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                1,
                1,
                1,
                "snapshot",
                modelRef,
                modelInfo,
                modelInfo.baseInstructions(),
                List.of(),
                List.of(),
                128
        );
    }

    /** 构造目录枚举测试使用的模型信息。 */
    private static ModelInfo modelInfo(ModelRef modelRef) {
        return new ModelInfo(
                modelRef,
                ModelProtocol.OPENAI_CHAT_COMPLETIONS,
                ModelCapabilities.compatibleDefault(),
                "测试基础指令",
                "default-v1",
                "default-route-v1"
        );
    }
}
