package com.thinkai4j.spring.boot.starter;

import com.thinkai4j.core.api.AiChat;
import com.thinkai4j.core.model.AiResponse;
import com.thinkai4j.core.model.ChatRequest;
import com.thinkai4j.core.model.ToolDefinition;
import com.thinkai4j.core.model.Usage;
import com.thinkai4j.observability.AiMetricsCollector;
import com.thinkai4j.observability.MetricsAiChatDecorator;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 指标装饰器回归用例。
 *
 * <p>覆盖历史缺陷：失败请求不记录耗时、链式 provider 名称未随装饰器传递、
 * 流式订阅取消后活跃请求数不归零，以及 ask 入口拿不到 Usage 导致 Token 恒为 0。</p>
 */
class MetricsAiChatDecoratorTest {

    @Test
    void 失败请求记录耗时且活跃请求归零() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AiMetricsCollector metrics = new AiMetricsCollector(registry);
        StubAiChat stub = new StubAiChat();
        stub.failOnAsk = true;
        MetricsAiChatDecorator decorator = new MetricsAiChatDecorator(stub, metrics);

        assertThrows(IllegalStateException.class, () -> decorator.ask("你好"));

        assertEquals(1.0, counter(registry, "think.ai.errors.total").count(), 0.001);
        assertTrue(timer(registry, "think.ai.request.duration").count() >= 1,
                "失败请求也应记录耗时");
        assertEquals(0, metrics.getActiveRequests(), "失败后活跃请求数须归零");
    }

    @Test
    void 流式取消后活跃请求归零且不计错误() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AiMetricsCollector metrics = new AiMetricsCollector(registry);
        StubAiChat stub = new StubAiChat();
        stub.stream = Flux.never();
        MetricsAiChatDecorator decorator = new MetricsAiChatDecorator(stub, metrics);

        Disposable subscription = decorator.stream("你好").subscribe();
        subscription.dispose();

        assertEquals(0, metrics.getActiveRequests(), "取消订阅后活跃请求数须归零");
        assertEquals(0.0, counter(registry, "think.ai.errors.total").count(), 0.001,
                "客户端取消不应记为错误");
    }

    @Test
    void 链式provider名称传递到Token指标标签() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AiMetricsCollector metrics = new AiMetricsCollector(registry);
        StubAiChat stub = new StubAiChat();
        stub.response.setUsage(new Usage(7, 3, 10));
        MetricsAiChatDecorator decorator = new MetricsAiChatDecorator(stub, metrics);

        decorator.provider("agnes").chat(ChatRequest.builder().build());

        Counter prompt = registry.find("think.ai.tokens.total")
                .tag("type", "prompt").tag("provider", "agnes").counter();
        assertNotNull(prompt, "Token 指标应携带链式指定的 provider");
        assertEquals(7.0, prompt.count(), 0.001);
    }

    @Test
    void 链式配置不污染原始装饰器实例() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AiMetricsCollector metrics = new AiMetricsCollector(registry);
        StubAiChat stub = new StubAiChat();
        stub.response.setUsage(new Usage(7, 3, 10));
        MetricsAiChatDecorator decorator = new MetricsAiChatDecorator(stub, metrics);

        AiChat derived = decorator.provider("agnes");
        assertNotNull(derived);
        decorator.chat(ChatRequest.builder().build());

        assertNull(registry.find("think.ai.tokens.total")
                        .tag("type", "prompt").tag("provider", "agnes").counter(),
                "原始装饰器不应被链式配置污染");
    }

    @Test
    void ask入口也能统计Token且返回文本不变() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        AiMetricsCollector metrics = new AiMetricsCollector(registry);
        StubAiChat stub = new StubAiChat();
        stub.askResponse = new AiResponse("ok");
        stub.askResponse.setUsage(new Usage(7, 3, 10));
        MetricsAiChatDecorator decorator = new MetricsAiChatDecorator(stub, metrics);

        assertEquals("ok", decorator.ask("你好"));

        Counter prompt = registry.find("think.ai.tokens.total")
                .tag("type", "prompt").tag("provider", "unknown").counter();
        assertNotNull(prompt, "ask 入口应通过 askWithUsage 统计 Token");
        assertEquals(7.0, prompt.count(), 0.001);
        assertEquals(0, metrics.getActiveRequests());
    }

    private static Counter counter(SimpleMeterRegistry registry, String name) {
        Counter result = registry.find(name).counter();
        assertNotNull(result, name + " 未注册");
        return result;
    }

    private static Timer timer(SimpleMeterRegistry registry, String name) {
        Timer result = registry.find(name).timer();
        assertNotNull(result, name + " 未注册");
        return result;
    }

    /** 最小 AiChat 桩实现：只覆盖指标装饰器实际调用的方法。 */
    private static class StubAiChat implements AiChat {

        private boolean failOnAsk;
        private AiResponse response = new AiResponse("ok");
        private AiResponse askResponse;
        private Flux<String> stream = Flux.just("ok");

        @Override
        public String ask(String question) {
            if (failOnAsk) {
                throw new IllegalStateException("模拟上游失败");
            }
            return "ok";
        }

        @Override
        public AiResponse askWithUsage(String question) {
            if (askResponse != null) {
                return askResponse;
            }
            return AiChat.super.askWithUsage(question);
        }

        @Override
        public AiResponse chat(ChatRequest request) {
            return response;
        }

        @Override
        public AiResponse chatWithTools(String question) {
            return response;
        }

        @Override
        public Flux<String> stream(String question) {
            return stream;
        }

        @Override
        public AiChat system(String content) {
            return this;
        }

        @Override
        public AiChat provider(String providerName) {
            return this;
        }

        @Override
        public AiChat temperature(double temperature) {
            return this;
        }

        @Override
        public AiChat maxTokens(int maxTokens) {
            return this;
        }

        @Override
        public AiChat memory(String conversationId) {
            return this;
        }

        @Override
        public AiChat registerTool(ToolDefinition definition, Function<String, String> executor) {
            return this;
        }

        @Override
        public AiChat toolDefinitions(List<ToolDefinition> definitions) {
            return this;
        }
    }
}
