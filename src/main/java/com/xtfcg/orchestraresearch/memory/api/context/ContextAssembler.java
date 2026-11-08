package com.xtfcg.orchestraresearch.memory.api.context;

/**
 * 读侧上下文装配：只读记忆，不写任何存储。
 */
public interface ContextAssembler {

    ContextBundle assemble(ContextRequest request);
}
