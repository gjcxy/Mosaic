package com.xtfcg.orchestraresearch.agent;

/**
 * 模型输出达到 max_tokens 上限（finish_reason=length）：携带已生成的部分文本，
 * 由调用方决定降级/重试/标记失败，禁止把残缺结果当成完整交付。
 */
public class LlmOutputTruncatedException extends RuntimeException {

    private final String agentName;
    private final String partialText;

    public LlmOutputTruncatedException(String agentName, String partialText) {
        super(agentName + " 输出达到 max_tokens 上限，内容被截断");
        this.agentName = agentName;
        this.partialText = partialText;
    }

    public String getAgentName() {
        return agentName;
    }

    public String getPartialText() {
        return partialText;
    }
}
