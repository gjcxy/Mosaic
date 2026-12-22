package com.xtfcg.orchestraresearch.llm.gateway;

import com.xtfcg.orchestraresearch.llm.LlmRole;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;

/**
 * 进程级 token 计数（含重试/降级尝试），按 LLM 角色（main-agent / plan-agent）拆分；
 * 任务结束时 drain 并清零。
 */
@Component
public class LlmTokenCounter {

    private long input;
    private long output;
    private final Map<LlmRole, long[]> byRole = new EnumMap<>(LlmRole.class);

    public void add(Usage usage) {
        add(null, usage);
    }

    public synchronized void add(LlmRole role, Usage usage) {
        if (usage == null) {
            return;
        }
        int prompt = nonNegative(usage.getPromptTokens());
        int completion = nonNegative(usage.getCompletionTokens());
        input += prompt;
        output += completion;
        if (role != null) {
            var totals = byRole.computeIfAbsent(role, ignored -> new long[2]);
            totals[0] += prompt;
            totals[1] += completion;
        }
    }

    public synchronized Tokens drain() {
        var roles = new LinkedHashMap<String, RoleTokens>();
        for (var entry : byRole.entrySet()) {
            roles.put(entry.getKey().configKey(), new RoleTokens(entry.getValue()[0], entry.getValue()[1]));
        }
        var result = new Tokens(input, output, Map.copyOf(roles));
        input = 0;
        output = 0;
        byRole.clear();
        return result;
    }

    private static int nonNegative(Integer value) {
        return value != null && value > 0 ? value : 0;
    }

    public record RoleTokens(long input, long output) {
        public long total() {
            return input + output;
        }
    }

    public record Tokens(long input, long output, Map<String, RoleTokens> byRole) {
        public Tokens(long input, long output) {
            this(input, output, Map.of());
        }

        public long total() {
            return input + output;
        }

        public String byRoleSummary() {
            if (byRole == null || byRole.isEmpty()) {
                return "-";
            }
            var joiner = new StringJoiner("; ");
            byRole.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .forEach(entry -> joiner.add(entry.getKey()
                            + "=in:" + entry.getValue().input()
                            + ",out:" + entry.getValue().output()));
            return joiner.toString();
        }
    }
}
