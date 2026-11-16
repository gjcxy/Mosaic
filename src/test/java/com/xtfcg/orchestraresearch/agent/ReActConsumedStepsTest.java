package com.xtfcg.orchestraresearch.agent;

import com.xtfcg.orchestraresearch.message.MessageSession;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.Message;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * resultStep 语义：currentStep 是"下一步指针"（done 后为 k+1），
 * 实际消耗步数应为 currentStep - 1，且至少为 1。
 */
class ReActConsumedStepsTest {

    static class TestAgent extends ReActBaseAgent {
        TestAgent() {
            super(mock(MessageSession.class));
        }

        @Override
        protected String getCurrentStatus() {
            return "status";
        }

        @Override
        protected void addInitInput(List<Message> inputList, String task) {
        }
    }

    private static TestAgent agentAtStep(int currentStep) {
        var agent = new TestAgent();
        ReflectionTestUtils.setField(agent, "currentStep", currentStep);
        return agent;
    }

    @Test
    void doneAfterOneCallCountsOne() {
        assertThat(agentAtStep(2).consumedSteps()).isEqualTo(1);
    }

    @Test
    void exhaustedMaxStepCountsMaxStep() {
        // maxStep=4 耗尽后 currentStep=5，循环内实际执行 4 步
        assertThat(agentAtStep(5).consumedSteps()).isEqualTo(4);
    }

    @Test
    void neverBelowOne() {
        assertThat(agentAtStep(1).consumedSteps()).isEqualTo(1);
    }
}
