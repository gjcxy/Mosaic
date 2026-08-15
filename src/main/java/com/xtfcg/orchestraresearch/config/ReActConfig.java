package com.xtfcg.orchestraresearch.config;

import lombok.Data;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;

@Data
@Configuration
@Scope(value = ConfigurableBeanFactory.SCOPE_PROTOTYPE)
public class ReActConfig {

    int maxStep = 100; //最大步数
    int maxActionPerCall = 10; // 每次调用最多执行多少次动作
    boolean useVision = false;
    // 单次 LLM 调用的最大输出 token 数。
    // AgentOutput 的 JSON 参数包含详细的 thinking/memory 字段，默认上限过小会导致输出被截断、
    // JSON 解析失败（finish_reason=length），故显式放宽。
    // 当前上限 4095 对应智谱 GLM-4-Flash 的单次最大输出；恢复火山 deepseek 模型后可调回 8000
    int maxTokens = 4095;
}
