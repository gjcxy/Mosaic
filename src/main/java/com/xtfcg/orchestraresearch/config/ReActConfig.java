package com.xtfcg.orchestraresearch.config;

import lombok.Data;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;

@Data
@Configuration
@Scope(value = ConfigurableBeanFactory.SCOPE_PROTOTYPE)
public class ReActConfig {

    // 最大步数兜底：正常由 Planner 的 generateNext 显式传入（schema 建议 4~6，最高不超过 8），
    // 此处仅防 Planner 漏传时无限循环
    int maxStep = 16;
    int maxActionPerCall = 10; // 每次调用最多执行多少次动作
    boolean useVision = false;
    // 单次 LLM 调用的最大输出 token 数。
    // AgentOutput 的 JSON 参数包含详细的 thinking/memory 字段，上限过小会导致输出被截断、
    // JSON 解析失败（finish_reason=length），而截断后的整轮重试会白烧一次完整生成，故显式放宽。
    // GLM-4.7-Flash 的 max_tokens 范围 1~131072（默认 4096），8192 是安全的翻倍；
    // 恢复火山 deepseek 模型后可调回 8000
    int maxTokens = 8192;
}
