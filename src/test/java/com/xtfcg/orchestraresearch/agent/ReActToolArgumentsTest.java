package com.xtfcg.orchestraresearch.agent;

import cn.hutool.json.JSONUtil;
import com.xtfcg.orchestraresearch.agent.bean.ReActInput;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DeepSeek 等模型可能把工具参数再包一层 {"arguments": "<json 字符串>"}；
 * 解析前必须解包，否则 current_state/action 都是空。
 */
class ReActToolArgumentsTest {

    @Test
    void unwrapsNestedArgumentsJsonString() {
        var inner = "{\"current_state\":{\"thinking\":\"t\"},"
                + "\"action\":[{\"searchWeb\":{\"query\":\"q\"}}]}";
        var wrapped = JSONUtil.createObj().set("arguments", inner).toString();

        var normalized = ReActBaseAgent.normalizeToolArguments(wrapped);
        var input = JSONUtil.toBean(normalized, ReActInput.class);

        assertThat(normalized).startsWith("{\"current_state\"");
        assertThat(input.getStatus()).isNotNull();
        assertThat(input.getAction()).hasSize(1);
    }

    @Test
    void keepsDirectArguments() {
        var direct = "{\"current_state\":{\"thinking\":\"t\"},\"action\":[]}";

        assertThat(ReActBaseAgent.normalizeToolArguments(direct)).isEqualTo(direct);
    }

    @Test
    void keepsInvalidJsonAsIs() {
        assertThat(ReActBaseAgent.normalizeToolArguments("not-json")).isEqualTo("not-json");
    }
}
