## 自动分析结果

### 运行元数据

- conversationId: `p0-baseline-20261118_204524`
- 采集消息: 6 条，收到结束哨兵: False
- 消息类型: {"thinking": 5, "status": 1}
- 消息来源 Agent: {"PlannerNode": 2, "ResearcherNode": 4}
- 首条/末条时间: 2026-11-18T20:45:24.925+08:00 / 2026-11-18T20:46:16.200+08:00

### LLM 调用与 token

| 指标 | 旧 trace (2026-11-16) | 新基线 |
|---|---:|---:|
| 调用次数 | 26 | - |





### 网关调用

| role | candidate | outcome | 次数 |
|---|---|---|---:|
| main-agent | primary | success | 4 |
| plan-agent | dashscope-plan-fallback | success | 1 |
| plan-agent | primary | cancelled | 1 |
| plan-agent | primary | error | 1 |

| role | candidate | 累计 latency(s) |
|---|---|---:|
| main-agent | primary | 55.1 |
| plan-agent | dashscope-plan-fallback | 5.3 |
| plan-agent | primary | 11.2 |

### ReAct 步骤

- step 日志条数: 5
- 连续段（step=1 起算）: 3
- 每段累计 token: [3078, 10643, 10919]
- finishReason: {}

### 查询统计（网络搜索）

- query 总数: 10，去重后: 10
- 重复 query（同线程 Jaccard≥0.8）: 0（0.0%）
- 词数中位数: 9.0，>15 词: 0
- KB 检索次数: 0，命中: 0（0 次有命中记录）
- Tavily 返回条数统计: 10 次

### 错误/降级


### 观察体积

- obs 条数: 5，总字符: 27,398，中位数: 6670，最大: 8,364

### 逐线程查询明细

- `nner-parallel-2`: 4 条
  - 2025 2026 global artificial intelligence market size forecast IDC Gartner trillion
  - 2025年中国人工智能产业市场规模 增速 信通院  IDC 中国 生成式AI
  - 2025年 AI 融资 大额 OpenAI Anthropic xAI 估值 融资额
  - OpenAI annualized revenue 2025 ChatGPT weekly active users Anthropic revenue enterprise
- `nner-parallel-1`: 6 条
  - 2026年 国内大模型 发布 通义千问 DeepSeek 豆包 Kimi 最新版本 能力
  - 2026 OpenAI GPT-5 Gemini 3 Claude 最新发布 模型 能力 对比
  - 2026 推理模型 思维链 基准测试 SWE-bench GPQA AIME 成绩 提升
  - GPT-5.5 发布 OpenAI Terminal-Bench 82.7 时间 2026
  - 2026 开源大模型 Hugging Face 下载量 Qwen DeepSeek Llama 排名 生态
  - 2026 AI Agent MCP 协议 工具调用 企业落地 市场规模
