package com.xtfcg.orchestraresearch.llm.gateway;

import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.deepseek.DeepSeekChatModel;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DeepSeekChatModelFactoryTest {

    private final DeepSeekChatModelFactory factory = new DeepSeekChatModelFactory(ObservationRegistry.NOOP);

    @Test
    void buildsModelWithConfiguredOptions() {
        var model = (DeepSeekChatModel) factory.create(
                "https://open.bigmodel.cn/api/paas/v4/", "test-key",
                "glm-4.7-flash", "/chat/completions");

        assertThat(model.getDefaultOptions().getModel()).isEqualTo("glm-4.7-flash");
    }

    @Test
    void disablesInternalRetry() {
        var model = (DeepSeekChatModel) factory.create(
                "https://open.bigmodel.cn/api/paas/v4/", "test-key",
                "glm-4.7-flash", "/chat/completions");
        var attempts = new AtomicInteger();

        assertThatThrownBy(() -> model.retryTemplate.execute(ctx -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("500 Internal Server Error");
        })).isInstanceOf(IllegalStateException.class);

        // 内部重试关闭：失败只尝试一次，重试交给网关
        assertThat(attempts).hasValue(1);
    }

    @Test
    void skipsCandidateWithoutConnectionConfig() {
        var candidate = new LlmCandidateProperties();
        candidate.setId("ark-main-fallback");
        candidate.setModelName("deepseek-v4-flash");

        assertThat(factory.create(candidate)).isEmpty();
    }

    @Test
    void buildsCandidateWhenFullyConfigured() {
        var candidate = new LlmCandidateProperties();
        candidate.setId("ark-main-fallback");
        candidate.setBaseUrl("https://ark.example/api/");
        candidate.setApiKey("test-key");
        candidate.setModelName("deepseek-v4-flash");

        assertThat(factory.create(candidate)).isPresent();
    }
}
