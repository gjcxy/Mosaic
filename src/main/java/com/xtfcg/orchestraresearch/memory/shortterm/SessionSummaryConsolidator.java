package com.xtfcg.orchestraresearch.memory.shortterm;

import cn.hutool.core.util.StrUtil;
import com.xtfcg.orchestraresearch.memory.MemorySummarizer;
import com.xtfcg.orchestraresearch.memory.api.MessageRole;
import com.xtfcg.orchestraresearch.memory.api.SessionState;
import com.xtfcg.orchestraresearch.memory.config.SessionMemoryProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 窗口淘汰消息的摘要合并：摘要失败保留在 overflow，不丢消息。
 */
@Slf4j
@Component
public class SessionSummaryConsolidator {

    static final String MERGE_INSTRUCTION =
            "请把「原有摘要」与「新增对话」合并为一份新的摘要，保持时间顺序，冗余内容合并。";
    static final String SHRINK_INSTRUCTION = "请压缩以下会话摘要，保留关键结论与用户偏好。";

    private final MemorySummarizer summarizer;
    private final SessionMemoryProperties props;

    public SessionSummaryConsolidator(MemorySummarizer summarizer, SessionMemoryProperties props) {
        this.summarizer = summarizer;
        this.props = props;
    }

    public Result consolidate(String rollingSummary,
                              List<SessionState.RecentMessage> overflowMessages,
                              List<SessionState.RecentMessage> evictedMessages) {
        var summary = StrUtil.nullToEmpty(rollingSummary);
        var pending = new ArrayList<SessionState.RecentMessage>();
        addAll(pending, overflowMessages);
        addAll(pending, evictedMessages);

        var changed = false;
        if (!pending.isEmpty()) {
            var merged = summarize(summary, pending);
            if (StrUtil.isNotBlank(merged)) {
                summary = merged;
                pending.clear();
                changed = true;
            }
        }
        // 合并失败时 pending 非空：本轮不再尝试压缩摘要，避免连续两次失败调用
        if (pending.isEmpty() && summary.length() > Math.max(1, props.getSummaryMaxChars())) {
            var shrunk = shrink(summary);
            if (shrunk != null && shrunk.length() < summary.length()) {
                summary = shrunk;
                changed = true;
            }
        }
        // 摘要失败且 overflow 超限：最早的消息转固定格式摘录，不静默丢内容
        var overflowMax = Math.max(1, props.getOverflowMax());
        if (pending.size() > overflowMax) {
            var excess = pending.size() - overflowMax;
            var excerpt = new StringBuilder();
            for (int i = 0; i < excess; i++) {
                appendExcerpt(excerpt, pending.get(i));
            }
            summary = summary.isBlank() ? excerpt.toString() : summary + "\n" + excerpt;
            pending = new ArrayList<>(pending.subList(excess, pending.size()));
            changed = true;
            log.warn("会话摘要失败且 overflow 超限，{} 条原文已转为摘录", excess);
        }
        return new Result(summary, pending, changed);
    }

    private String summarize(String existingSummary, List<SessionState.RecentMessage> pending) {
        var input = new ArrayList<Message>();
        if (StrUtil.isNotBlank(existingSummary)) {
            input.add(new SystemMessage(MERGE_INSTRUCTION + "\n原有摘要：\n" + existingSummary));
        }
        for (var message : pending) {
            input.add(toMessage(message));
        }
        return summarizer.summarize(input);
    }

    private String shrink(String summary) {
        var shrunk = summarizer.summarize(List.of(
                new SystemMessage(SHRINK_INSTRUCTION + "\n" + summary)));
        if (StrUtil.isBlank(shrunk)) {
            log.warn("会话摘要超限且重新摘要失败，保留原摘要");
            return null;
        }
        return shrunk;
    }

    private static Message toMessage(SessionState.RecentMessage message) {
        var text = StrUtil.nullToEmpty(message.getText());
        return message.getRole() == MessageRole.ASSISTANT
                ? new AssistantMessage(text)
                : new UserMessage(text);
    }

    private static void appendExcerpt(StringBuilder sb, SessionState.RecentMessage message) {
        if (sb.length() > 0) {
            sb.append('\n');
        }
        sb.append("[未摘要原文] ")
                .append(message.getRole() == MessageRole.ASSISTANT ? "助手: " : "用户: ")
                .append(StrUtil.nullToEmpty(message.getText()));
    }

    private static void addAll(List<SessionState.RecentMessage> target,
                               List<SessionState.RecentMessage> source) {
        if (source == null) {
            return;
        }
        for (var message : source) {
            if (message != null && StrUtil.isNotBlank(message.getText())) {
                target.add(message);
            }
        }
    }

    public record Result(String rollingSummary,
                         List<SessionState.RecentMessage> overflowMessages,
                         boolean summaryChanged) {
    }
}
