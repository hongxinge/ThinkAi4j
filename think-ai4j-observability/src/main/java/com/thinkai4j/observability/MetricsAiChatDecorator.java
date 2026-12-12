package com.thinkai4j.observability;

import com.thinkai4j.core.api.AiChat;
import com.thinkai4j.core.model.AiResponse;
import com.thinkai4j.core.model.ChatRequest;
import com.thinkai4j.core.model.ToolDefinition;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * AiChat 指标采集装饰器。
 *
 * <p>包装任意 {@link AiChat} 实现，在 ask / chat / chatWithTools / stream
 * 调用前后自动记录请求总数、错误数、耗时与 Token 消耗，
 * 由 Spring Boot Starter 在 classpath 存在 Micrometer 时自动装配。</p>
 *
 * <p>注意：Token 统计需要 AiResponse 携带 Usage，因此在只返回文本的
 * ask / stream 入口上不会记 Token；这两类入口仅统计请求数、错误数与耗时。</p>
 */
public class MetricsAiChatDecorator implements AiChat {

    private static final String UNKNOWN_PROVIDER = "unknown";

    private final AiChat delegate;
    private final AiMetricsCollector metrics;
    /** 链式 provider() 指定的供应商名，随新实例传递，不污染原始装饰器。 */
    private final String providerName;

    public MetricsAiChatDecorator(AiChat delegate, AiMetricsCollector metrics) {
        this(delegate, metrics, UNKNOWN_PROVIDER);
    }

    public MetricsAiChatDecorator(AiChat delegate, AiMetricsCollector metrics, String providerName) {
        this.delegate = Objects.requireNonNull(delegate, "delegate cannot be null");
        this.metrics = Objects.requireNonNull(metrics, "metrics cannot be null");
        this.providerName = (providerName == null || providerName.isBlank())
                ? UNKNOWN_PROVIDER : providerName;
    }

    @Override
    public String ask(String question) {
        AiResponse response = askWithUsage(question);
        return response != null ? response.getContent() : null;
    }

    /**
     * 同步对话统一走此入口统计 Token。delegate 若未覆盖 askWithUsage，
     * 接口 default 方法会退化为委托 ask，此时 Usage 为 null、行为与旧版一致。
     */
    @Override
    public AiResponse askWithUsage(String question) {
        metrics.recordRequestStart();
        long start = System.nanoTime();
        try {
            AiResponse response = delegate.askWithUsage(question);
            metrics.recordRequestSuccess(elapsed(start),
                    response != null ? response.getUsage() : null, providerName);
            return response;
        } catch (RuntimeException e) {
            metrics.recordRequestError(elapsed(start));
            throw e;
        }
    }

    @Override
    public AiResponse chat(ChatRequest request) {
        metrics.recordRequestStart();
        long start = System.nanoTime();
        String provider = providerOf(request);
        try {
            AiResponse response = delegate.chat(request);
            metrics.recordRequestSuccess(elapsed(start),
                    response != null ? response.getUsage() : null, provider);
            return response;
        } catch (RuntimeException e) {
            metrics.recordRequestError(elapsed(start));
            throw e;
        }
    }

    @Override
    public AiResponse chatWithTools(String question) {
        metrics.recordRequestStart();
        long start = System.nanoTime();
        try {
            AiResponse response = delegate.chatWithTools(question);
            metrics.recordRequestSuccess(elapsed(start),
                    response != null ? response.getUsage() : null, providerName);
            return response;
        } catch (RuntimeException e) {
            metrics.recordRequestError(elapsed(start));
            throw e;
        }
    }

    @Override
    public Flux<String> stream(String question) {
        metrics.recordRequestStart();
        long start = System.nanoTime();
        // 三种终止路径互斥：正常完成、上游报错、客户端取消都只释放一次活跃计数
        AtomicBoolean settled = new AtomicBoolean(false);
        return delegate.stream(question)
                .doOnComplete(() -> {
                    if (settled.compareAndSet(false, true)) {
                        metrics.recordRequestSuccess(elapsed(start), null, providerName);
                    }
                })
                .doOnError(e -> {
                    if (settled.compareAndSet(false, true)) {
                        metrics.recordRequestError(elapsed(start));
                    }
                })
                .doOnCancel(() -> {
                    if (settled.compareAndSet(false, true)) {
                        metrics.recordRequestCancel();
                    }
                });
    }

    private String providerOf(ChatRequest request) {
        return request != null && request.getProvider() != null
                ? request.getProvider() : providerName;
    }

    private static Duration elapsed(long startNanos) {
        return Duration.ofNanos(System.nanoTime() - startNanos);
    }

    // 被包装的 AiChat 采用不可变链式上下文：fluent 方法返回新实例，
    // 装饰器必须包装该新实例，否则链式配置会丢失并污染共享单例。
    @Override
    public AiChat system(String content) {
        return new MetricsAiChatDecorator(delegate.system(content), metrics, providerName);
    }

    @Override
    public AiChat provider(String providerName) {
        return new MetricsAiChatDecorator(delegate.provider(providerName), metrics, providerName);
    }

    @Override
    public AiChat temperature(double temperature) {
        return new MetricsAiChatDecorator(delegate.temperature(temperature), metrics, providerName);
    }

    @Override
    public AiChat maxTokens(int maxTokens) {
        return new MetricsAiChatDecorator(delegate.maxTokens(maxTokens), metrics, providerName);
    }

    @Override
    public AiChat memory(String conversationId) {
        return new MetricsAiChatDecorator(delegate.memory(conversationId), metrics, providerName);
    }

    @Override
    public AiChat registerTool(ToolDefinition definition, Function<String, String> executor) {
        return new MetricsAiChatDecorator(delegate.registerTool(definition, executor), metrics, providerName);
    }

    @Override
    public AiChat toolDefinitions(List<ToolDefinition> definitions) {
        return new MetricsAiChatDecorator(delegate.toolDefinitions(definitions), metrics, providerName);
    }

    /**
     * 获取被包装的 AiChat 实例。
     */
    public AiChat getDelegate() {
        return delegate;
    }
}
