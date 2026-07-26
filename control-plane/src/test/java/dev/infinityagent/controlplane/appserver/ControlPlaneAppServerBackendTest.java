package dev.infinityagent.controlplane.appserver;

import dev.infinityagent.controlplane.application.AgentFacade;
import dev.infinityagent.controlplane.approval.ApprovalApplicationService;
import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.model.info.ModelCapabilities;
import dev.infinityagent.model.info.ModelInfo;
import dev.infinityagent.model.info.StaticModelInfoCatalog;
import dev.infinityagent.model.protocol.ModelProtocol;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;

/**
 * 验证控制面到 App Server 的客户端安全投影。
 */
class ControlPlaneAppServerBackendTest {

    /** 模型目录不得把可信指令、内部指纹或凭证字段带入客户端协议。 */
    @Test
    void listsOnlySanitizedModelFields() throws Exception {
        ModelRef modelRef = new ModelRef("deepseek", "deepseek-chat");
        ModelInfo modelInfo = new ModelInfo(
                modelRef,
                ModelProtocol.OPENAI_CHAT_COMPLETIONS,
                new ModelCapabilities(true, false, false, true),
                "绝不允许进入客户端的可信基础指令",
                "private-protocol-fingerprint",
                "private-route-fingerprint"
        );
        ControlPlaneAppServerBackend backend = new ControlPlaneAppServerBackend(
                mock(AgentFacade.class),
                mock(ApprovalApplicationService.class),
                new StaticModelInfoCatalog(Map.of(modelRef, modelInfo))
        );

        var result = backend.listModels();
        String json = JsonMapper.builder().build().writeValueAsString(result);

        assertEquals(1, result.size());
        assertEquals("deepseek", result.getFirst().providerId());
        assertEquals("deepseek-chat", result.getFirst().modelId());
        assertEquals("OPENAI_CHAT_COMPLETIONS", result.getFirst().protocol());
        assertEquals(true, result.getFirst().capabilities().functionTools());
        assertEquals(false, result.getFirst().capabilities().parallelToolCalls());
        assertFalse(json.contains("绝不允许进入客户端的可信基础指令"));
        assertFalse(json.contains("private-protocol-fingerprint"));
        assertFalse(json.contains("private-route-fingerprint"));
        assertFalse(json.toLowerCase().contains("apikey"));
    }
}
