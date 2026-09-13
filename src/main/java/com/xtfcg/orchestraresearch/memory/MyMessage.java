package com.xtfcg.orchestraresearch.memory;

import lombok.Data;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.content.Media;

import java.util.List;
import java.util.Map;

@Data
public class MyMessage {

    private String messageType;
    /**
     * 字段名必须叫 metadata：Hutool 是<b>按属性名</b>从 Spring AI 的 Message.getMetadata() 拷贝的，
     * 写成 metaData 会因大小写对不上而静默拷不过来（metadata 恒为空）。
     */
    private Map<String, Object> metadata = Map.of();
    private List<Media> media = List.of();
    private List<AssistantMessage.ToolCall> toolCalls = List.of();
    private String textContent;
    private List<ToolResponseMessage.ToolResponse> toolResponses = List.of();
}
