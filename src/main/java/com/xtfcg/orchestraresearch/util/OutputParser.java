package com.xtfcg.orchestraresearch.util;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;

/**
 * JSON 容错解析
 * <p>
 * 免费/弱模型经常把 JSON 包在 Markdown 围栏、加粗符号或解释文字里输出
 * （如 ```json ... ```、**{...}**、开头带 * 列表），直接 parse 会失败。
 * 本工具先剥离围栏、再截取首尾大括号之间的内容进行解析。
 */
public class OutputParser {

    /**
     * 从模型原始输出中提取 JSON 对象。
     * <p>容错策略：1) 剥离 ``` 围栏；2) 定位第一个 '{' 与最后一个 '}' 截取内容；3) 解析。</p>
     *
     * @param raw 模型原始输出
     * @return 解析成功的 JSONObject，无法解析时返回 null
     */
    public static JSONObject extractJsonObject(String raw) {
        var text = StrUtil.nullToEmpty(raw).trim();

        // 1. 剥离 ``` 围栏
        var fenceStart = text.indexOf("```");
        if (fenceStart >= 0) {
            var contentStart = text.indexOf('\n', fenceStart) + 1;
            var contentEnd = text.indexOf("```", contentStart);
            if (contentEnd > contentStart) {
                text = text.substring(contentStart, contentEnd).trim();
            }
        }

        // 2. 截取首尾大括号之间的内容
        var start = text.indexOf('{');
        var end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }

        // 3. 解析
        try {
            return JSONUtil.parseObj(text.substring(start, end + 1));
        } catch (Exception e) {
            return null;
        }
    }
}
