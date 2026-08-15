package com.xtfcg.orchestraresearch;

import com.xtfcg.orchestraresearch.util.OutputParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * OutputParser 测试：JSON 容错解析。
 * 覆盖免费模型常见的输出污染：纯 JSON、```json 围栏、Markdown 加粗包裹、前导解释文字、无法解析的垃圾输出。
 */
class OutputParserTest {

    @Test
    void parsePureJson() {
        var json = OutputParser.extractJsonObject("{\"relevancy\": 0.8, \"correctness\": 0.75, \"faithfulness\": 0.9}");
        assertNotNull(json);
        assertEquals(0.8d, json.getDouble("relevancy"));
        assertEquals(0.75d, json.getDouble("correctness"));
        assertEquals(0.9d, json.getDouble("faithfulness"));
    }

    @Test
    void parseJsonFencedByMarkdown() {
        var raw = "```json\n{\"relevancy\": 0.8, \"correctness\": 0.75, \"faithfulness\": 0.9, \"feedback\": \"ok\"}\n```";
        var json = OutputParser.extractJsonObject(raw);
        assertNotNull(json);
        assertEquals(0.8d, json.getDouble("relevancy"));
        assertEquals("ok", json.getStr("feedback"));
    }

    @Test
    void parseJsonWrappedByBoldAndText() {
        var raw = "**{\"relevancy\": 0.8, \"correctness\": 0.75, \"faithfulness\": 0.9}**";
        var json = OutputParser.extractJsonObject(raw);
        assertNotNull(json);
        assertEquals(0.8d, json.getDouble("relevancy"));
    }

    @Test
    void parseJsonWithLeadingExplanation() {
        var raw = "评估结果如下：\n{\"relevancy\": 0.8, \"correctness\": 0.75, \"faithfulness\": 0.9, \"feedback\": \"数据准确\"}\n以上为评分。";
        var json = OutputParser.extractJsonObject(raw);
        assertNotNull(json);
        assertEquals(0.75d, json.getDouble("correctness"));
        assertEquals("数据准确", json.getStr("feedback"));
    }

    @Test
    void returnNullForInvalidOutput() {
        assertNull(OutputParser.extractJsonObject(null));
        assertNull(OutputParser.extractJsonObject(""));
        assertNull(OutputParser.extractJsonObject("这不是 JSON，也没有大括号"));
        assertNull(OutputParser.extractJsonObject("{invalid json"));
    }
}
