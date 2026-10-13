package com.xtfcg.orchestraresearch.memory;

import cn.hutool.core.util.StrUtil;
import org.springframework.ai.chat.messages.Message;

import java.util.List;

/**
 * 会话记忆的 token 估算（纯计算工具，不调任何 API）。
 * <p>
 * 规则保守（宁可高估，不要把预算撑爆）：ASCII 每 4 字符约 1 token，其余（中文等）每字符约 1 token；
 * 对所有内容（含代码块围栏 `` ``` ``）都按 4:1 计 ASCII，不做特例，误差方向与"高估"一致。
 */
public final class TokenEstimator {

    private TokenEstimator() {
    }

    /**
     * 估算一段文本的 token 数（null 记 0）
     */
    public static int estimate(String text) {
        if (StrUtil.isEmpty(text)) {
            return 0;
        }
        int tokens = 0;
        int asciiRun = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) < 128) {
                asciiRun++;
            } else {
                // 中文等非 ASCII：每字符 1 token；先结清当前 ASCII 段的不足 4 字符余量
                if (asciiRun > 0) {
                    asciiRun = 0;
                    tokens++;
                }
                tokens++;
            }
            if (asciiRun == 4) {
                tokens++;
                asciiRun = 0;
            }
        }
        // 尾部不足 4 个 ASCII 也按 1 token 记（与"高估"方向一致）
        if (asciiRun > 0) {
            tokens++;
        }
        return tokens;
    }

    /**
     * 估算单条消息的 token 数（按正文文本计）
     */
    public static int estimate(Message message) {
        return message == null ? 0 : estimate(message.getText());
    }

    /**
     * 估算消息列表的 token 总数
     */
    public static int estimate(List<Message> messages) {
        if (messages == null || messages.isEmpty()) {
            return 0;
        }
        int total = 0;
        for (Message message : messages) {
            total += estimate(message);
        }
        return total;
    }
}
