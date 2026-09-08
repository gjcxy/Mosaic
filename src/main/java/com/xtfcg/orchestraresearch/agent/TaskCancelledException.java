package com.xtfcg.orchestraresearch.agent;

/**
 * 任务取消信号（协作式取消专用）。
 * <p>
 * Agent 循环/流式订阅发现会话取消标记（{@link com.xtfcg.orchestraresearch.message.MessageSession#isCancelled()}）后抛出，
 * {@link BaseAgent#solveTask(String)} 对该异常放行重抛（不吞成错误字符串），
 * 由顶层（WebSocketServiceImpl）捕获后按"任务已取消"收尾：跳过 result 推送、不落记忆、不保存半成品。
 * <p>
 * 不用 InterruptedException/线程中断的原因：Java 无法可靠强杀阻塞中的 LLM HTTP 调用，
 * 且中断可能破坏 reactor/spring-ai 订阅内部状态；协作式取消（边界检查 + 流订阅 dispose）即可实现有界延迟的取消。
 */
public class TaskCancelledException extends RuntimeException {

    public TaskCancelledException() {
        super("任务已取消");
    }

    public TaskCancelledException(String message) {
        super(message);
    }

    public TaskCancelledException(String message, Throwable cause) {
        super(message, cause);
    }
}
