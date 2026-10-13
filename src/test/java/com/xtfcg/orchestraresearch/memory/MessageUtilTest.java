package com.xtfcg.orchestraresearch.memory;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * MessageUtil 往返转换单元测试：消息经 toJson → toMessage 后必须保真。
 * <p>
 * 重点守卫 metadata：MyMessage 的字段名必须与 Spring AI 的 getMetadata() 对得上，
 * 否则 Hutool 按属性名拷贝时静默跳过（大小写不一致即拷不过来），落 Redis 的 metadata 恒为空。
 */
class MessageUtilTest {

    @Test
    void metadataSurvivesRoundTrip() {
        var original = UserMessage.builder()
                .text("问题")
                .metadata(Map.<String, Object>of("k", "v"))
                .build();

        var restored = MessageUtil.toMessage(MessageUtil.toJson(original));

        assertThat(restored.getText()).isEqualTo("问题");
        assertThat(restored.getMetadata()).containsEntry("k", "v");
    }

    @Test
    void assistantMessageSurvivesRoundTrip() {
        var restored = MessageUtil.toMessage(MessageUtil.toJson(new AssistantMessage("回答")));

        assertThat(restored.getMessageType()).isEqualTo(MessageType.ASSISTANT);
        assertThat(restored.getText()).isEqualTo("回答");
    }

    @Test
    void systemMessageMetadataSurvivesRoundTrip() {
        // 摘要型 SystemMessage 靠 metadata 标记识别（ConsolidatingChatMemory.MEMORY_SUMMARY_KEY）。
        // 旧实现反序列化 SYSTEM 时 new SystemMessage(text) 丢掉 metadata，标记丢失后摘要会被二次摘要
        var original = SystemMessage.builder()
                .text("历史摘要正文")
                .metadata(Map.<String, Object>of(ConsolidatingChatMemory.MEMORY_SUMMARY_KEY, "true"))
                .build();

        var restored = MessageUtil.toMessage(MessageUtil.toJson(original));

        assertThat(restored.getMessageType()).isEqualTo(MessageType.SYSTEM);
        assertThat(restored.getText()).isEqualTo("历史摘要正文");
        assertThat(restored.getMetadata()).containsEntry(ConsolidatingChatMemory.MEMORY_SUMMARY_KEY, "true");
    }
}
