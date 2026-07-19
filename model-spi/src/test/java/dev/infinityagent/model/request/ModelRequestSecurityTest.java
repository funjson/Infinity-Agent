package dev.infinityagent.model.request;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.model.info.ModelCapabilities;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.model.message.ModelMessage;
import dev.infinityagent.model.message.UserModelMessage;
import dev.infinityagent.model.protocol.ModelProtocol;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证模型请求和模型信息只提供不含正文的安全文本摘要。
 */
final class ModelRequestSecurityTest {

    /**
     * record 默认摘要不得泄露基础指令、消息正文或工具结构正文。
     */
    @Test
    void redactsTrustedInstructionsAndUntrustedPayloads() {
        String sensitiveInstructions = "敏感可信基础指令";
        String sensitiveMessage = "敏感用户消息";
        String sensitiveToolDescription = "敏感工具说明";
        ModelRef modelRef = new ModelRef("test-provider", "test-model");
        ModelInfo modelInfo = new ModelInfo(
                modelRef,
                ModelProtocol.OPENAI_RESPONSES,
                ModelCapabilities.compatibleDefault(),
                sensitiveInstructions,
                "responses-v1",
                "route-v1"
        );
        ModelRequest request = new ModelRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                1,
                1,
                1,
                "snapshot-v1",
                modelRef,
                modelInfo,
                sensitiveInstructions,
                List.of(new UserModelMessage(sensitiveMessage)),
                List.of(new ModelToolDefinition(
                        "test_tool",
                        sensitiveToolDescription,
                        "{\"type\":\"object\"}"
                )),
                1024
        );

        assertFalse(modelInfo.toString().contains(sensitiveInstructions));
        assertFalse(request.toString().contains(sensitiveInstructions));
        assertFalse(request.toString().contains(sensitiveMessage));
        assertFalse(request.toString().contains(sensitiveToolDescription));
        assertTrue(request.toString().contains("messageCount=1"));
        assertTrue(request.toString().contains("toolCount=1"));
    }

    /**
     * 本次新增校验的异常文本必须保持中文，便于工程读者直接理解失败边界。
     */
    @Test
    void validationMessagesRemainChinese() {
        assertEquals("baseInstructions 不能为空白", assertThrows(
                IllegalArgumentException.class,
                () -> request(" ", List.of(), List.of(), 1024)
        ).getMessage());
        assertEquals("messages 不能为空", assertThrows(
                NullPointerException.class,
                () -> request("测试可信基础指令", null, List.of(), 1024)
        ).getMessage());
        assertEquals("tools 不能为空", assertThrows(
                NullPointerException.class,
                () -> request("测试可信基础指令", List.of(), null, 1024)
        ).getMessage());
        assertEquals(
                "stepNumber、taskAttempt、modelAttempt 和 maxOutputTokens 必须为正数",
                assertThrows(
                        IllegalArgumentException.class,
                        () -> request("测试可信基础指令", List.of(), List.of(), 0)
                ).getMessage()
        );
    }

    /**
     * 创建只改变待校验字段的模型请求。
     *
     * @param baseInstructions 基础指令
     * @param messages 消息历史
     * @param tools 工具目录
     * @param maxOutputTokens 输出预算
     * @return 测试请求
     */
    private static ModelRequest request(
            String baseInstructions,
            List<ModelMessage> messages,
            List<ModelToolDefinition> tools,
            int maxOutputTokens
    ) {
        ModelRef modelRef = new ModelRef("test-provider", "test-model");
        ModelInfo modelInfo = new ModelInfo(
                modelRef,
                ModelProtocol.OPENAI_RESPONSES,
                ModelCapabilities.compatibleDefault(),
                "测试可信基础指令",
                "responses-v1",
                "route-v1"
        );
        return new ModelRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                1,
                1,
                1,
                "snapshot-v1",
                modelRef,
                modelInfo,
                baseInstructions,
                messages,
                tools,
                maxOutputTokens
        );
    }
}
