package com.xtfcg.orchestraresearch.llm.gateway;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class LlmCallContextTest {

    @AfterEach
    void clear() {
        LlmCallContextHolder.clear();
    }

    @Test
    void updateMergesWithoutOverwritingPreviousFields() {
        LlmCallContextHolder.update(ctx -> ctx.withSession("conv-1", "user-1"));
        LlmCallContextHolder.update(ctx -> ctx.withTask("task-1", "PlannerNode"));
        LlmCallContextHolder.update(ctx -> ctx.withAttempt("plan-agent", "primary",
                2, 6, 1, "CLOSED", "streaming"));
        LlmCallContextHolder.update(ctx -> ctx.withFailure(LlmErrorKind.RATE_LIMIT, 6));

        var context = LlmCallContextHolder.current();
        assertThat(context.sessionId()).isEqualTo("conv-1");
        assertThat(context.userId()).isEqualTo("user-1");
        assertThat(context.taskId()).isEqualTo("task-1");
        assertThat(context.agent()).isEqualTo("PlannerNode");
        assertThat(context.role()).isEqualTo("plan-agent");
        assertThat(context.candidate()).isEqualTo("primary");
        assertThat(context.attempt()).isEqualTo(2);
        assertThat(context.maxAttempts()).isEqualTo(6);
        assertThat(context.retryCount()).isEqualTo(1);
        assertThat(context.circuitState()).isEqualTo("CLOSED");
        assertThat(context.streamMode()).isEqualTo("streaming");
        assertThat(context.errorKind()).isEqualTo(LlmErrorKind.RATE_LIMIT);
    }

    @Test
    void clearRemovesContext() {
        LlmCallContextHolder.update(ctx -> ctx.withSession("conv-1", "user-1"));

        LlmCallContextHolder.clear();

        assertThat(LlmCallContextHolder.current().sessionId()).isNull();
    }

    @Test
    void wrapPropagatesContextToAnotherThread() throws Exception {
        LlmCallContextHolder.update(ctx -> ctx.withSession("conv-1", "user-1")
                .withTask("task-1", "PlannerNode"));
        var seen = new AtomicReference<LlmCallContext>();
        var thread = new Thread(LlmCallContextHolder.wrap(() ->
                seen.set(LlmCallContextHolder.current())));

        thread.start();
        thread.join();

        assertThat(seen.get().sessionId()).isEqualTo("conv-1");
        assertThat(seen.get().taskId()).isEqualTo("task-1");
        assertThat(LlmCallContextHolder.current().taskId()).isEqualTo("task-1");
    }

    @Test
    void wrapRestoresCallerContextAfterRun() {
        LlmCallContextHolder.update(ctx -> ctx.withSession("outer", null));
        var wrapped = LlmCallContextHolder.wrap(() ->
                LlmCallContextHolder.update(ctx -> ctx.withSession("inner", null)));

        wrapped.run();

        assertThat(LlmCallContextHolder.current().sessionId()).isEqualTo("outer");
    }
}
