package com.xtfcg.orchestraresearch.llm.gateway;

import cn.hutool.core.util.StrUtil;
import io.micrometer.observation.ObservationRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.deepseek.DeepSeekChatModel;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.deepseek.api.DeepSeekApi;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * 基于 DeepSeekChatModel（OpenAI 兼容协议）的模型工厂，可对接智谱、火山 ARK 等兼容端点；
 * DashScopeChatModel 使用原生协议（messages 嵌套在 input 下），兼容网关会返回 400，故不用。
 * 主模型与备用候选共用同一构建逻辑，并统一关闭内部重试，保证重试只发生在网关一层。
 */
@Slf4j
@Component
public class DeepSeekChatModelFactory implements ChatModelFactory {

    /** 单次尝试：Spring AI 内部不再重试，避免与网关重试叠加放大请求量 */
    private static final RetryTemplate NO_RETRY = RetryTemplate.builder()
            .maxAttempts(1)
            .build();

    private final ObservationRegistry observationRegistry;

    public DeepSeekChatModelFactory(ObservationRegistry observationRegistry) {
        this.observationRegistry = observationRegistry;
    }

    @Override
    public Optional<ChatModel> create(LlmCandidateProperties candidate) {
        if (StrUtil.isBlank(candidate.getBaseUrl())
                || StrUtil.isBlank(candidate.getApiKey())
                || StrUtil.isBlank(candidate.getModelName())) {
            log.warn("LLM 候选 [{}] 缺少 base-url/api-key/model-name，已跳过", candidate.getId());
            return Optional.empty();
        }
        return Optional.of(create(candidate.getBaseUrl(), candidate.getApiKey(),
                candidate.getModelName(), candidate.getCompletionsPath()));
    }

    public ChatModel create(String baseUrl, String apiKey, String modelName, String completionsPath) {
        var apiBuilder = DeepSeekApi.builder()
                .baseUrl(baseUrl)
                .apiKey(apiKey);
        Optional.ofNullable(completionsPath)
                .filter(StrUtil::isNotBlank)
                .ifPresent(apiBuilder::completionsPath);

        var options = DeepSeekChatOptions.builder()
                .model(modelName)
                .build();

        return DeepSeekChatModel.builder()
                .deepSeekApi(apiBuilder.build())
                .defaultOptions(options)
                .retryTemplate(NO_RETRY)
                .observationRegistry(observationRegistry)
                .build();
    }
}
