package com.xtfcg.orchestraresearch.llm.gateway;

import lombok.Data;

/**
 * 单个候选模型配置。
 * <p>
 * {@code primary=true} 的候选复用 {@code ModelConfig} 已构建的主模型，无需重复配置连接参数；
 * 其余候选必须填写 base-url / api-key / model-name，缺失时启动期告警并跳过。
 */
@Data
public class LlmCandidateProperties {

    private String id;
    private boolean primary;
    private String baseUrl;
    private String apiKey;
    private String modelName;
    private String completionsPath;
    /** 是否支持流式；false 时流式调用退化为单块响应 */
    private boolean stream;
    /** 流式调用块间空闲超时；<=0 表示不限制 */
    private long timeoutMs = 60000;
}
