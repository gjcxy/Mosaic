package com.xtfcg.orchestraresearch.llm.gateway;

import java.util.function.UnaryOperator;

/**
 * 调用上下文 ThreadLocal：入口写入会话/用户，Agent 补任务，网关每次尝试前更新候选与重试信息；
 * 并行线程通过 {@link #wrap(Runnable)} 显式传播，避免 Reactor/线程池切换后丢失。
 */
public final class LlmCallContextHolder {

    private static final ThreadLocal<LlmCallContext> CURRENT = new ThreadLocal<>();

    public static LlmCallContext current() {
        var context = CURRENT.get();
        return context == null ? LlmCallContext.empty() : context;
    }

    /** 合并更新：基于当前值生成新快照，未修改字段保持原值 */
    public static void update(UnaryOperator<LlmCallContext> mutation) {
        CURRENT.set(mutation.apply(current()));
    }

    public static void clear() {
        CURRENT.remove();
    }

    /** 捕获当前上下文并包装任务：在目标线程还原上下文，结束后恢复原值 */
    public static Runnable wrap(Runnable task) {
        var captured = current();
        return () -> {
            var previous = CURRENT.get();
            CURRENT.set(captured);
            try {
                task.run();
            } finally {
                if (previous == null) {
                    CURRENT.remove();
                } else {
                    CURRENT.set(previous);
                }
            }
        };
    }

    private LlmCallContextHolder() {
    }
}
