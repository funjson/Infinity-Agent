package dev.infinityagent.model.info;

import dev.infinityagent.domain.model.ModelRef;
import dev.infinityagent.model.protocol.ModelProtocol;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 验证静态模型目录的稳定枚举语义。
 */
class StaticModelInfoCatalogTest {

    /** 目录必须按 providerId/modelId 排序，不能依赖 Map 的迭代顺序。 */
    @Test
    void listsModelsInStableOrder() {
        ModelInfo second = model("glm", "glm-5");
        ModelInfo first = model("deepseek", "deepseek-chat");
        ModelInfo third = model("glm", "glm-5-code");
        StaticModelInfoCatalog catalog = new StaticModelInfoCatalog(Map.of(
                second.modelRef(), second,
                first.modelRef(), first,
                third.modelRef(), third
        ));

        List<String> ordered = catalog.list().stream()
                .map(info -> info.modelRef().providerId() + "/" + info.modelRef().modelId())
                .toList();

        assertEquals(List.of(
                "deepseek/deepseek-chat",
                "glm/glm-5",
                "glm/glm-5-code"
        ), ordered);
    }

    /** 构造包含敏感内部字段的模型信息，确保目录仍保留完整 Runtime 快照。 */
    private static ModelInfo model(String providerId, String modelId) {
        ModelRef ref = new ModelRef(providerId, modelId);
        return new ModelInfo(
                ref,
                ModelProtocol.OPENAI_CHAT_COMPLETIONS,
                ModelCapabilities.compatibleDefault(),
                "不得暴露到客户端的基础指令",
                "protocol-fingerprint",
                "route-fingerprint"
        );
    }
}
