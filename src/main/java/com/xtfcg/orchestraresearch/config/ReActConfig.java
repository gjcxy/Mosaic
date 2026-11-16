package com.xtfcg.orchestraresearch.config;

import lombok.Data;
import org.springframework.beans.factory.annotation.Value;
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
    // 单次 LLM 调用的最大输出 token 数。
    // AgentOutput 的 JSON 参数包含详细的 thinking/memory 字段，上限过小会导致输出被截断、
    // JSON 解析失败（finish_reason=length），而截断后的整轮重试会白烧一次完整生成，故显式放宽。
    // 实测（ResearcherNode）："输出采集到的完整数据"的指令会让模型一次吐出上万字符的 done.text，
    // 8192 把 JSON 参数砍在 10588 字符处 → 解析失败。16384 约可容纳两万一千字符，覆盖正常采集量。
    // 注意 max_tokens 是上限、不是预扣，抬高不增加费用；GLM-4.7-Flash 支持 1~131072（默认 4096）。
    int maxTokens = 16384;
    // ReAct 历史 token 预算：超预算时压缩旧观察（保留最近 N 步原文），防止历史随步数平方膨胀。
    @Value("${xtfcg.ai.react.history-token-budget:12000}")
    int historyTokenBudget = 12000;
    @Value("${xtfcg.ai.react.keep-recent-steps:2}")
    int keepRecentSteps = 2;
}
