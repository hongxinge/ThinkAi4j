package com.thinkai4j.core.api;

import com.thinkai4j.core.model.AiResponse;
import com.thinkai4j.core.model.ChatRequest;
import com.thinkai4j.core.model.ToolDefinition;
import reactor.core.publisher.Flux;

import java.util.List;

public interface AiChat {

    String ask(String question);

    /**
     * 与 {@link #ask(String)} 等价，但返回携带 Usage 等元数据的完整响应。
     *
     * <p>默认实现委托 ask，Usage 为 null；具体实现类可覆盖以返回真实 Token 消耗。
     * 使用 default 方法是为了让第三方 AiChat 实现无需改动即可兼容。</p>
     */
    default AiResponse askWithUsage(String question) {
        return new AiResponse(ask(question));
    }

    AiChat system(String content);

    AiChat provider(String providerName);

    AiChat temperature(double temperature);

    AiChat maxTokens(int maxTokens);

    AiChat memory(String conversationId);

    Flux<String> stream(String question);

    AiResponse chatWithTools(String question);

    AiResponse chat(ChatRequest request);

    AiChat registerTool(ToolDefinition definition, java.util.function.Function<String, String> executor);

    AiChat toolDefinitions(List<ToolDefinition> definitions);
}
