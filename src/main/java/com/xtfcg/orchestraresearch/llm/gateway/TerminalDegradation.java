package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;

/**
 * 全部候选失败后的终结降级：关键角色 FAIL 明确报错，非关键角色 EMPTY 返回空响应。
 */
@FunctionalInterface
public interface TerminalDegradation {

    ChatResponse degrade(LlmRole role, Prompt prompt, List<LlmAttemptFailure> failures);

    static TerminalDegradation fail() {
        return (role, prompt, failures) -> {
            var last = failures.isEmpty() ? null : failures.get(failures.size() - 1);
            var kind = last == null ? LlmErrorKind.UNKNOWN : last.kind();
            var detail = failures.stream()
                    .map(failure -> failure.candidateId() + ":" + failure.kind())
                    .toList();
            throw new LlmGatewayException(kind,
                    "LLM 角色 " + role.configKey() + " 全部候选失败 " + detail,
                    last == null ? null : last.cause());
        };
    }

    static TerminalDegradation empty() {
        return (role, prompt, failures) ->
                new ChatResponse(List.of(new Generation(new AssistantMessage(""))));
    }
}
