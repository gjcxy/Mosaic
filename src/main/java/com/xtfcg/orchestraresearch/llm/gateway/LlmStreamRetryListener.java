package com.xtfcg.orchestraresearch.llm.gateway;

/**
 * 流式首块前重试回调：由调用方通过 Reactor Context 注册，
 * 用于清空已累积文本并向客户端推送"生成中断，正在重试"状态；未注册时静默重试。
 */
@FunctionalInterface
public interface LlmStreamRetryListener {

    /**
     * @param attempt     即将进行的重试序号（2 表示第一次重试）
     * @param maxAttempts 该错误类别的最大尝试次数
     */
    void onRetry(int attempt, int maxAttempts, LlmErrorKind kind, long backoffMs);
}
