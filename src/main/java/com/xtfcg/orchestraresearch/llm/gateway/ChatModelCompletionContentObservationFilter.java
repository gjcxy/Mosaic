package com.xtfcg.orchestraresearch.llm.gateway;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationFilter;
import org.springframework.ai.chat.observation.ChatModelObservationContext;

/**
 * 把请求/响应正文写入 gen_ai.prompt / gen_ai.completion（Langfuse 据此展示 input/output）。
 * capture-content=false 时跳过正文，只保留元数据与 token usage。
 */
public class ChatModelCompletionContentObservationFilter implements ObservationFilter {

    static final String REQUEST_KEY = "gen_ai.prompt";
    static final String RESPONSE_KEY = "gen_ai.completion";

    private final boolean captureContent;

    public ChatModelCompletionContentObservationFilter(boolean captureContent) {
        this.captureContent = captureContent;
    }

    @Override
    public Observation.Context map(Observation.Context context) {
        if (!captureContent || !(context instanceof ChatModelObservationContext chatContext)) {
            return context;
        }
        var request = chatContext.getRequest();
        if (request != null) {
            context.addHighCardinalityKeyValue(KeyValue.of(REQUEST_KEY, request.getContents()));
        }
        var response = chatContext.getResponse();
        if (response != null && response.getResult() != null && response.getResult().getOutput() != null) {
            context.addHighCardinalityKeyValue(
                    KeyValue.of(RESPONSE_KEY, response.getResult().getOutput().getText()));
        }
        return context;
    }
}
