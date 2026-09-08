package com.xtfcg.orchestraresearch.message;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * WSSession 协作式取消语义单元测试：
 * 1. cancel() 仅当任务在跑（running）时受理；空闲会话拒绝
 * 2. 受理后 isCancelled() 置位（Agent 循环/流式订阅的轮询点）
 * 3. endTask() 随 running 一并复位 cancelled——任务收尾统一复位，避免误伤下一任务
 * 4. 任务结束（复位）后新一轮任务可正常启动、取消窗口重新开放
 */
class WSSessionCancelTest {

    private WSSession session;

    @BeforeEach
    void setUp() {
        session = new WSSession(mock(SimpMessagingTemplate.class), () -> "session-1", "/queue/dialog");
    }

    @Test
    void cancelIsRefusedWhenIdle() {
        // 无任务在跑：取消不受理，标记不置位
        assertThat(session.cancel()).isFalse();
        assertThat(session.isCancelled()).isFalse();
    }

    @Test
    void cancelAcceptedWhileRunningAndResetOnEndTask() {
        assertThat(session.tryStartTask()).isTrue();
        assertThat(session.cancel()).isTrue();
        assertThat(session.isCancelled()).isTrue();

        // 任务收尾：running 与 cancelled 一并复位
        session.endTask();
        assertThat(session.isCancelled()).isFalse();
        // 复位后取消请求重新拒绝（无任务）
        assertThat(session.cancel()).isFalse();
    }

    @Test
    void nextTaskStartsCleanAfterCancelledTaskEnds() {
        session.tryStartTask();
        session.cancel();
        session.endTask();

        // 上一任务取消收尾后，新任务可正常占用、取消窗口重新开放
        assertThat(session.tryStartTask()).isTrue();
        assertThat(session.isCancelled()).isFalse();
        assertThat(session.cancel()).isTrue();
        session.endTask();
        assertThat(session.tryStartTask()).isTrue();
        session.endTask();
    }
}
