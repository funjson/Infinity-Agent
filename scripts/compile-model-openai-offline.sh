#!/usr/bin/env bash
set -euo pipefail

export LC_ALL=C.utf8
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CORE_BUILD="${ROOT}/.build/v3-runtime-acceptance"
BUILD_DIR="${ROOT}/.build/s3-model-openai"
STUB_SRC="${BUILD_DIR}/stubs-src"
STUB_CLASSES="${BUILD_DIR}/stubs"
MODEL_CLASSES="${BUILD_DIR}/model-openai"

if [[ ! -f "${CORE_BUILD}/.complete" ]]; then
  "${ROOT}/scripts/runtime-acceptance.sh" >/dev/null
fi

rm -rf "${BUILD_DIR}"
mkdir -p \
  "${STUB_SRC}/com/openai/client/okhttp" \
  "${STUB_SRC}/com/openai/client" \
  "${STUB_SRC}/com/openai/core/http" \
  "${STUB_SRC}/com/openai/core" \
  "${STUB_SRC}/com/openai/errors" \
  "${STUB_SRC}/com/openai/models/chat/completions" \
  "${STUB_SRC}/com/openai/models/completions" \
  "${STUB_SRC}/com/openai/models/responses" \
  "${STUB_SRC}/com/openai/models" \
  "${STUB_SRC}/com/openai/services/blocking/chat" \
  "${STUB_SRC}/com/openai/services/blocking" \
  "${STUB_SRC}/tools/jackson/core" \
  "${STUB_SRC}/tools/jackson/databind/json" \
  "${STUB_SRC}/tools/jackson/databind" \
  "${STUB_CLASSES}" "${MODEL_CLASSES}"

cat > "${STUB_SRC}/tools/jackson/core/JacksonException.java" <<'JAVA'
package tools.jackson.core;
public class JacksonException extends RuntimeException {
    public JacksonException() { }
    public JacksonException(String message) { super(message); }
}
JAVA

cat > "${STUB_SRC}/tools/jackson/databind/JsonNode.java" <<'JAVA'
package tools.jackson.databind;
import java.util.Collection;
import java.util.List;
public class JsonNode {
    public boolean isObject() { return false; }
    public boolean isArray() { return false; }
    public boolean isString() { return false; }
    public boolean isTextual() { return isString(); }
    public boolean isBoolean() { return false; }
    public boolean isNumber() { return false; }
    public boolean isNull() { return false; }
    public int size() { return 0; }
    public JsonNode get(String name) { return null; }
    public JsonNode get(int index) { return null; }
    public Collection<String> propertyNames() { return List.of(); }
    public String stringValue() { return ""; }
    public boolean booleanValue() { return false; }
    public Number numberValue() { return 0; }
    public Object getNodeType() { return "UNKNOWN"; }
}
JAVA

cat > "${STUB_SRC}/tools/jackson/databind/json/JsonMapper.java" <<'JAVA'
package tools.jackson.databind.json;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
public class JsonMapper {
    public static Builder builder() { return new Builder(); }
    public JsonNode readTree(String json) throws JacksonException { return new JsonNode(); }
    public static final class Builder {
        public JsonMapper build() { return new JsonMapper(); }
    }
}
JAVA

cat > "${STUB_SRC}/com/openai/core/JsonValue.java" <<'JAVA'
package com.openai.core;
public class JsonValue {
    public static JsonValue from(Object value) { return new JsonValue(); }
}
JAVA

cat > "${STUB_SRC}/com/openai/core/http/Headers.java" <<'JAVA'
package com.openai.core.http;
import java.util.List;
public class Headers {
    public List<String> values(String name) { return List.of(); }
}
JAVA

cat > "${STUB_SRC}/com/openai/errors/OpenAIInvalidDataException.java" <<'JAVA'
package com.openai.errors;
public class OpenAIInvalidDataException extends RuntimeException { }
JAVA

cat > "${STUB_SRC}/com/openai/errors/OpenAIServiceException.java" <<'JAVA'
package com.openai.errors;
import com.openai.core.http.Headers;
import java.util.Optional;
public class OpenAIServiceException extends RuntimeException {
    public int statusCode() { return 500; }
    public Headers headers() { return new Headers(); }
    public Optional<String> code() { return Optional.empty(); }
    public Optional<String> type() { return Optional.empty(); }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/ChatModel.java" <<'JAVA'
package com.openai.models;
public final class ChatModel {
    private ChatModel() { }
    public static ChatModel of(String value) { return new ChatModel(); }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/FunctionParameters.java" <<'JAVA'
package com.openai.models;
import com.openai.core.JsonValue;
public class FunctionParameters {
    public static Builder builder() { return new Builder(); }
    public static class Builder {
        public Builder putAdditionalProperty(String name, JsonValue value) { return this; }
        public FunctionParameters build() { return new FunctionParameters(); }
    }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/FunctionDefinition.java" <<'JAVA'
package com.openai.models;
public class FunctionDefinition {
    public static Builder builder() { return new Builder(); }
    public static class Builder {
        public Builder name(String value) { return this; }
        public Builder description(String value) { return this; }
        public Builder parameters(FunctionParameters value) { return this; }
        public Builder strict(boolean value) { return this; }
        public FunctionDefinition build() { return new FunctionDefinition(); }
    }
}
JAVA

cat > "${STUB_SRC}/com/openai/client/OpenAIClient.java" <<'JAVA'
package com.openai.client;
import com.openai.services.blocking.ChatService;
import com.openai.services.blocking.ResponseService;
public interface OpenAIClient {
    ResponseService responses();
    ChatService chat();
    void close();
}
JAVA

cat > "${STUB_SRC}/com/openai/client/okhttp/OpenAIOkHttpClient.java" <<'JAVA'
package com.openai.client.okhttp;
import com.openai.client.OpenAIClient;
import java.time.Duration;
public final class OpenAIOkHttpClient {
    private OpenAIOkHttpClient() { }
    public static Builder builder() { return new Builder(); }
    public static final class Builder {
        public Builder baseUrl(String value) { return this; }
        public Builder apiKey(String value) { return this; }
        public Builder timeout(Duration value) { return this; }
        public Builder maxRetries(int value) { return this; }
        public OpenAIClient build() { return null; }
    }
}
JAVA

cat > "${STUB_SRC}/com/openai/services/blocking/ResponseService.java" <<'JAVA'
package com.openai.services.blocking;
import com.openai.models.responses.Response;
import com.openai.models.responses.ResponseCreateParams;
public interface ResponseService {
    Response create(ResponseCreateParams params);
}
JAVA

cat > "${STUB_SRC}/com/openai/services/blocking/ChatService.java" <<'JAVA'
package com.openai.services.blocking;
import com.openai.services.blocking.chat.CompletionService;
public interface ChatService {
    CompletionService completions();
}
JAVA

cat > "${STUB_SRC}/com/openai/services/blocking/chat/CompletionService.java" <<'JAVA'
package com.openai.services.blocking.chat;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
public interface CompletionService {
    ChatCompletion create(ChatCompletionCreateParams params);
}
JAVA

cat > "${STUB_SRC}/com/openai/models/responses/EasyInputMessage.java" <<'JAVA'
package com.openai.models.responses;
public class EasyInputMessage {
    public static Builder builder() { return new Builder(); }
    public static class Builder {
        public Builder content(String value) { return this; }
        public Builder role(Role value) { return this; }
        public EasyInputMessage build() { return new EasyInputMessage(); }
    }
    public static final class Role {
        public static final Role DEVELOPER = new Role();
        public static final Role USER = new Role();
        public static final Role ASSISTANT = new Role();
        private Role() { }
    }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/responses/FunctionTool.java" <<'JAVA'
package com.openai.models.responses;
import com.openai.core.JsonValue;
public class FunctionTool {
    public static Builder builder() { return new Builder(); }
    public static class Builder {
        public Builder name(String value) { return this; }
        public Builder description(String value) { return this; }
        public Builder parameters(Parameters value) { return this; }
        public Builder strict(boolean value) { return this; }
        public FunctionTool build() { return new FunctionTool(); }
    }
    public static class Parameters {
        public static Parameters.Builder builder() { return new Parameters.Builder(); }
        public static class Builder {
            public Builder putAdditionalProperty(String name, JsonValue value) { return this; }
            public Parameters build() { return new Parameters(); }
        }
    }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/responses/ResponseCreateParams.java" <<'JAVA'
package com.openai.models.responses;
import com.openai.models.ChatModel;
import java.util.List;
public class ResponseCreateParams {
    public static Builder builder() { return new Builder(); }
    public static class Builder {
        public Builder model(ChatModel value) { return this; }
        public Builder input(Input value) { return this; }
        public Builder parallelToolCalls(boolean value) { return this; }
        public Builder maxOutputTokens(long value) { return this; }
        public Builder addTool(FunctionTool value) { return this; }
        public ResponseCreateParams build() { return new ResponseCreateParams(); }
    }
    public static class Input {
        public static Input ofResponse(List<ResponseInputItem> value) { return new Input(); }
    }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/responses/ResponseInputItem.java" <<'JAVA'
package com.openai.models.responses;
public class ResponseInputItem {
    public static ResponseInputItem ofEasyInputMessage(EasyInputMessage value) { return new ResponseInputItem(); }
    public static ResponseInputItem ofFunctionCall(ResponseFunctionToolCall value) { return new ResponseInputItem(); }
    public static ResponseInputItem ofFunctionCallOutput(FunctionCallOutput value) { return new ResponseInputItem(); }
    public static class FunctionCallOutput {
        public static Builder builder() { return new Builder(); }
        public static class Builder {
            public Builder callId(String value) { return this; }
            public Builder output(String value) { return this; }
            public FunctionCallOutput build() { return new FunctionCallOutput(); }
        }
    }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/responses/ResponseFunctionToolCall.java" <<'JAVA'
package com.openai.models.responses;
public class ResponseFunctionToolCall {
    public static Builder builder() { return new Builder(); }
    public String callId() { return ""; }
    public String name() { return ""; }
    public String arguments() { return "{}"; }
    public static class Builder {
        public Builder callId(String value) { return this; }
        public Builder name(String value) { return this; }
        public Builder arguments(String value) { return this; }
        public ResponseFunctionToolCall build() { return new ResponseFunctionToolCall(); }
    }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/responses/Response.java" <<'JAVA'
package com.openai.models.responses;
import java.util.List;
import java.util.Optional;
public class Response {
    public List<ResponseOutputItem> output() { return List.of(); }
    public Optional<ResponseStatus> status() { return Optional.empty(); }
    public Optional<ResponseUsage> usage() { return Optional.empty(); }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/responses/ResponseOutputItem.java" <<'JAVA'
package com.openai.models.responses;
public class ResponseOutputItem {
    public boolean isMessage() { return false; }
    public boolean isFunctionCall() { return false; }
    public ResponseOutputMessage asMessage() { return new ResponseOutputMessage(); }
    public ResponseFunctionToolCall asFunctionCall() { return new ResponseFunctionToolCall(); }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/responses/ResponseOutputMessage.java" <<'JAVA'
package com.openai.models.responses;
import java.util.List;
import java.util.Optional;
public class ResponseOutputMessage {
    public List<Content> content() { return List.of(); }
    public static class Content {
        public Optional<ResponseOutputText> outputText() { return Optional.empty(); }
    }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/responses/ResponseOutputText.java" <<'JAVA'
package com.openai.models.responses;
public class ResponseOutputText {
    public String text() { return ""; }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/responses/ResponseStatus.java" <<'JAVA'
package com.openai.models.responses;
public class ResponseStatus {
    public static final ResponseStatus INCOMPLETE = new ResponseStatus();
    public static final ResponseStatus FAILED = new ResponseStatus();
}
JAVA

cat > "${STUB_SRC}/com/openai/models/responses/ResponseUsage.java" <<'JAVA'
package com.openai.models.responses;
public class ResponseUsage {
    public long inputTokens() { return 0; }
    public long outputTokens() { return 0; }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/chat/completions/ChatCompletionCreateParams.java" <<'JAVA'
package com.openai.models.chat.completions;
import com.openai.models.ChatModel;
public class ChatCompletionCreateParams {
    public static Builder builder() { return new Builder(); }
    public static class Builder {
        public Builder model(ChatModel value) { return this; }
        public Builder maxCompletionTokens(long value) { return this; }
        public Builder parallelToolCalls(boolean value) { return this; }
        public Builder addDeveloperMessage(String value) { return this; }
        public Builder addUserMessage(String value) { return this; }
        public Builder addAssistantMessage(String value) { return this; }
        public Builder addMessage(ChatCompletionAssistantMessageParam value) { return this; }
        public Builder addMessage(ChatCompletionToolMessageParam value) { return this; }
        public Builder addTool(ChatCompletionFunctionTool value) { return this; }
        public ChatCompletionCreateParams build() { return new ChatCompletionCreateParams(); }
    }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/chat/completions/ChatCompletionAssistantMessageParam.java" <<'JAVA'
package com.openai.models.chat.completions;
public class ChatCompletionAssistantMessageParam {
    public static Builder builder() { return new Builder(); }
    public static class Builder {
        public Builder addToolCall(ChatCompletionMessageFunctionToolCall value) { return this; }
        public ChatCompletionAssistantMessageParam build() { return new ChatCompletionAssistantMessageParam(); }
    }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/chat/completions/ChatCompletionToolMessageParam.java" <<'JAVA'
package com.openai.models.chat.completions;
public class ChatCompletionToolMessageParam {
    public static Builder builder() { return new Builder(); }
    public static class Builder {
        public Builder toolCallId(String value) { return this; }
        public Builder content(String value) { return this; }
        public ChatCompletionToolMessageParam build() { return new ChatCompletionToolMessageParam(); }
    }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/chat/completions/ChatCompletionMessageFunctionToolCall.java" <<'JAVA'
package com.openai.models.chat.completions;
public class ChatCompletionMessageFunctionToolCall {
    public static Builder builder() { return new Builder(); }
    public String id() { return ""; }
    public Function function() { return new Function(); }
    public static class Builder {
        public Builder id(String value) { return this; }
        public Builder function(Function value) { return this; }
        public ChatCompletionMessageFunctionToolCall build() { return new ChatCompletionMessageFunctionToolCall(); }
    }
    public static class Function {
        public static Function.Builder builder() { return new Function.Builder(); }
        public String name() { return ""; }
        public String arguments() { return "{}"; }
        public static class Builder {
            public Builder name(String value) { return this; }
            public Builder arguments(String value) { return this; }
            public Function build() { return new Function(); }
        }
    }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/chat/completions/ChatCompletionMessageToolCall.java" <<'JAVA'
package com.openai.models.chat.completions;
public class ChatCompletionMessageToolCall {
    public boolean isFunction() { return true; }
    public ChatCompletionMessageFunctionToolCall asFunction() { return new ChatCompletionMessageFunctionToolCall(); }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/chat/completions/ChatCompletionFunctionTool.java" <<'JAVA'
package com.openai.models.chat.completions;
import com.openai.models.FunctionDefinition;
public class ChatCompletionFunctionTool {
    public static Builder builder() { return new Builder(); }
    public static class Builder {
        public Builder function(FunctionDefinition value) { return this; }
        public ChatCompletionFunctionTool build() { return new ChatCompletionFunctionTool(); }
    }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/chat/completions/ChatCompletionMessage.java" <<'JAVA'
package com.openai.models.chat.completions;
import java.util.List;
import java.util.Optional;
public class ChatCompletionMessage {
    public Optional<String> content() { return Optional.empty(); }
    public Optional<List<ChatCompletionMessageToolCall>> toolCalls() { return Optional.empty(); }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/chat/completions/ChatCompletion.java" <<'JAVA'
package com.openai.models.chat.completions;
import com.openai.models.completions.CompletionUsage;
import java.util.List;
import java.util.Optional;
public class ChatCompletion {
    public List<Choice> choices() { return List.of(); }
    public Optional<CompletionUsage> usage() { return Optional.empty(); }
    public static class Choice {
        public ChatCompletionMessage message() { return new ChatCompletionMessage(); }
        public FinishReason finishReason() { return FinishReason.STOP; }
        public static final class FinishReason {
            public static final FinishReason STOP = new FinishReason();
            public static final FinishReason LENGTH = new FinishReason();
            private FinishReason() { }
        }
    }
}
JAVA

cat > "${STUB_SRC}/com/openai/models/completions/CompletionUsage.java" <<'JAVA'
package com.openai.models.completions;
public class CompletionUsage {
    public long promptTokens() { return 0; }
    public long completionTokens() { return 0; }
}
JAVA

find "${STUB_SRC}" -name '*.java' -print | sort > "${BUILD_DIR}/stub-sources.txt"
javac --release 21 -encoding UTF-8 -d "${STUB_CLASSES}" @"${BUILD_DIR}/stub-sources.txt"

CLASSPATH="${CORE_BUILD}/domain:${CORE_BUILD}/model:${CORE_BUILD}/logging:${STUB_CLASSES}"
find "${ROOT}/model-openai/src/main/java" -name '*.java' -print | sort > "${BUILD_DIR}/model-sources.txt"
javac --release 21 -encoding UTF-8 -Xlint:all -Werror \
  -cp "${CLASSPATH}" -d "${MODEL_CLASSES}" @"${BUILD_DIR}/model-sources.txt"

touch "${BUILD_DIR}/.complete"
echo "S3 MODEL OPENAI OFFLINE COMPILE PASSED"
