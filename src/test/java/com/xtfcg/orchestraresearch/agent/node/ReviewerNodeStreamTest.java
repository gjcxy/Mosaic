package com.xtfcg.orchestraresearch.agent.node;

import com.xtfcg.orchestraresearch.agent.TaskCancelledException;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Reviewer 结构化判定改为静默流式聚合：
 * content delta 要完整拼接，finish_reason=length 要识别，取消/错误不能吞。
 */
class ReviewerNodeStreamTest {

    @Test
    void concatenatesContentDeltas() {
        var result = ReviewerNode.collectReviewStream(Flux.just(
                response("{\"quality_check\":", null),
                response(null, null),
                response("{\"passed\":true}}", "stop")), () -> false);

        assertThat(result.content()).isEqualTo("{\"quality_check\":{\"passed\":true}}");
        assertThat(result.truncated()).isFalse();
    }

    @Test
    void detectsLengthFinishReason() {
        var result = ReviewerNode.collectReviewStream(Flux.just(
                response("{\"quality_check\":", "stop"),
                response("{\"passed\":false", "length")), () -> false);

        assertThat(result.content()).isEqualTo("{\"quality_check\":{\"passed\":false");
        assertThat(result.truncated()).isTrue();
    }

    @Test
    void cancelledBeforeSubscribeThrows() {
        assertThatThrownBy(() -> ReviewerNode.collectReviewStream(
                Flux.just(response("never", "stop")), () -> true))
                .isInstanceOf(TaskCancelledException.class);
    }

    @Test
    void streamErrorPropagates() {
        assertThatThrownBy(() -> ReviewerNode.collectReviewStream(
                Flux.<ChatResponse>error(new IllegalStateException("boom")), () -> false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("boom");
    }

    private static ChatResponse response(String text, String finishReason) {
        var message = new AssistantMessage(text == null ? "" : text);
        var generation = finishReason == null
                ? new Generation(message)
                : new Generation(message,
                        ChatGenerationMetadata.builder().finishReason(finishReason).build());
        return ChatResponse.builder().generations(List.of(generation)).build();
    }
}
