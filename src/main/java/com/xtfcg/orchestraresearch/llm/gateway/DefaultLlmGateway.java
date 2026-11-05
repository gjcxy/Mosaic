package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;
import reactor.core.publisher.SignalType;

import java.util.Map;
import java.util.UUID;

/**
 * 默认网关实现：当前阶段主候选直通，只做角色路由、调用计数与结构化日志；
 * 重试、熔断、降级在后续阶段接入。
 */
public class DefaultLlmGateway implements LlmGateway {

    static final String PRIMARY_CANDIDATE = "primary";

    private final Map<LlmRole, ChatModel> models;
    private final LlmCallCounter callCounter;
    private final LlmCallLogger callLogger;

    public DefaultLlmGateway(Map<LlmRole, ChatModel> models,
                             LlmCallCounter callCounter,
                             LlmCallLogger callLogger) {
        this.models = models;
        this.callCounter = callCounter;
        this.callLogger = callLogger;
    }

    @Override
    public ChatResponse call(LlmRole role, Prompt prompt) {
        var model = model(role);
        var callId = UUID.randomUUID().toString();
        var startedAt = System.nanoTime();
        callCounter.increment();
        try {
            var response = model.call(prompt);
            callLogger.logCall(new LlmCallLog(
                    callId, role, PRIMARY_CANDIDATE, 1, false, elapsedMs(startedAt), "success"));
            return response;
        } catch (RuntimeException e) {
            callLogger.logCall(new LlmCallLog(
                    callId, role, PRIMARY_CANDIDATE, 1, false, elapsedMs(startedAt), "error"));
            throw e;
        }
    }

    @Override
    public Flux<ChatResponse> stream(LlmRole role, Prompt prompt) {
        var model = model(role);
        return Flux.defer(() -> {
            var callId = UUID.randomUUID().toString();
            var startedAt = System.nanoTime();
            callCounter.increment();
            return model.stream(prompt)
                    .doFinally(signal -> callLogger.logCall(new LlmCallLog(
                            callId, role, PRIMARY_CANDIDATE, 1, true,
                            elapsedMs(startedAt), outcome(signal))));
        });
    }

    private ChatModel model(LlmRole role) {
        var model = models.get(role);
        if (model == null) {
            throw new IllegalArgumentException("未配置 LLM 角色: " + role);
        }
        return model;
    }

    private static long elapsedMs(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }

    private static String outcome(SignalType signal) {
        return switch (signal) {
            case ON_COMPLETE -> "success";
            case ON_ERROR -> "error";
            case CANCEL -> "cancelled";
            default -> "unknown";
        };
    }
}
