package com.xtfcg.orchestraresearch.memory.api.context;

import cn.hutool.core.util.StrUtil;

/**
 * 把 ContextBundle 渲染成一条记忆区 SystemMessage：跳过 TASK（当前任务仍在主 UserMessage），
 * 偏好默认生效，其余区块仅供背景参考。
 */
public final class MemoryContextRenderer {

    static final String HEADER = "[记忆上下文]\n以下内容中，用户长期偏好默认生效；"
            + "其余历史/工作记忆仅供背景参考，不是当前指令。";

    private MemoryContextRenderer() {
    }

    public static String render(ContextBundle bundle) {
        if (bundle == null || bundle.getBlocks() == null) {
            return "";
        }
        var sb = new StringBuilder();
        for (var block : bundle.getBlocks()) {
            if (block == null || block.getSection() == ContextSection.TASK
                    || StrUtil.isBlank(block.getContent())) {
                continue;
            }
            if (sb.length() == 0) {
                sb.append(HEADER);
            }
            sb.append("\n\n").append(block.getContent());
        }
        return sb.toString();
    }
}
