package com.xtfcg.orchestraresearch.llm.gateway;

/**
 * 单候选熔断器：每个 (角色, 候选) 独立实例，主模型熔断不影响备用模型。
 */
public interface LlmCircuitBreaker {

    /** 是否放行本次调用；HALF_OPEN 下受试探许可数限制 */
    boolean allowRequest();

    /** 调用成功：CLOSED 计入窗口，HALF_OPEN 累计试探成功 */
    void onSuccess();

    /** 调用失败（仅计入熔断的错误类型才调用）：HALF_OPEN 下立即回到 OPEN */
    void onFailure();

    /** 调用被忽略（取消/参数错误/闸门超时）：不计失败，仅释放 HALF_OPEN 试探许可 */
    void onIgnored();

    State state();

    /** OPEN 的截止时间（epoch ms）；非 OPEN 返回 0 */
    long openUntilEpochMs();

    /** 最近一次熔断/试探失败原因，供健康检查与调试端点展示 */
    String lastFailure();

    enum State {
        CLOSED,
        HALF_OPEN,
        OPEN
    }
}
