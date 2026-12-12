## 自动分析结果

### 运行元数据

- conversationId: `p0-baseline-20261118_215805`
- 采集消息: 51 条，收到结束哨兵: True
- 消息类型: {"thinking": 37, "status": 5, "stream": 4, "error": 1, "result": 3, "end": 1}
- 消息来源 Agent: {"PlannerNode": 13, "ResearcherNode": 28, "AnalystNode": 1, "WriterNode": 6, "ReviewerNode": 1}
- 首条/末条时间: 2026-11-18T21:58:05.823+08:00 / 2026-11-18T22:15:48.008+08:00

### LLM 调用与 token

| 指标 | 旧 trace (2026-11-16) | 新基线 |
|---|---:|---:|
| 调用次数 | 26 | - |





### 网关调用

| role | candidate | outcome | 次数 |
|---|---|---|---:|
| main-agent | dashscope-main-fallback | success | 11 |
| main-agent | primary | cancelled | 12 |
| main-agent | primary | error | 12 |
| main-agent | primary | success | 22 |
| plan-agent | dashscope-plan-fallback | success | 9 |
| plan-agent | primary | cancelled | 7 |
| plan-agent | primary | error | 7 |

| role | candidate | 累计 latency(s) |
|---|---|---:|
| main-agent | dashscope-main-fallback | 602.5 |
| main-agent | primary | 680.0 |
| plan-agent | dashscope-plan-fallback | 80.0 |
| plan-agent | primary | 3.6 |

### ReAct 步骤

- step 日志条数: 38
- 连续段（step=1 起算）: 7
- 每段累计 token: [61273, 42796, 66825, 48344, 167242, 66645, 49579]
- finishReason: {}

### 查询统计（网络搜索）

- query 总数: 55，去重后: 55
- 重复 query（同线程 Jaccard≥0.8）: 0（0.0%）
- 词数中位数: 11，>15 词: 6
- KB 检索次数: 5，命中: 16（5 次有命中记录）
- KB 平均命中条数: 3.2
- Tavily 返回条数统计: 55 次

### 错误/降级


### 观察体积

- obs 条数: 37，总字符: 235,642，中位数: 6516，最大: 14,690

### 逐线程查询明细

- `nner-parallel-1`: 20 条
  - 2025年 大模型 版本迭代 GPT-5 Claude Gemini 通义千问 DeepSeek 能力 提升
  - 2026年 中国 大模型 最新进展 阿里 通义 百度 文心 DeepSeek V4 多模态
  - 大模型 推理成本 下降 2025 2026 训练成本 API token 价格 降幅 统计
  - 2026年 AI芯片 进展 英伟达 Blackwell Rubin 华为昇腾 910C 国产GPU 智算中心 算力规模
  - 2025 2026 AI 里程碑 时间线 重要事件 大模型 发布 汇总 行业年度报告
  - 中国 算力总规模 EFLOPS 智算中心 数量 2025 2026 东数西算 智能算力 统计 信通院
  - SWE-bench GAIA 基准 2025 2026 AI Agent 能力 得分 Claude GPT-5 提升
  - GPT-5 Gemini 3 Pro Claude 上下文窗口 参数 多模态 2025 2026 发布 规格
  - 2026年 全国 算力规模 EFLOPS 万卡集群 建设 智能算力 增长 工信部
  - 大模型 训练成本 亿 美元 2025 2026 GPT-5 训练 算力 投入 测试时计算 强化学习 进展
  - 2026 AI 技术 突破 视频生成 具身智能 世界模型 长上下文 推理能力 年度报告 中国信通院
  - OpenAI GPT-5 GPT-5.1 GPT-5.2 release date benchmarks GPQA SWE-bench 2025 2026
  - Google Gemini 3 Pro Flash release November 2025 benchmarks LMArena ARC-AGI
  - Anthropic Claude Opus 4.5 Sonnet 4.5 release October 2025 benchmarks SWE-bench verified
  - DeepSeek V3.2 发布 时间 基准测试 分数 2025 2026 API价格
  - 阿里 通义千问 Qwen3 Max Qwen3.5 发布 参数 上下文 基准成绩 2025 2026
  - Kimi K2 月之暗面 智谱 GLM-4.6 GLM-5 发布 SWE-bench 基准 2025 2026
  - 字节跳动 豆包 Doubao 1.8 2.0 发布 2025 2026 多模态 上下文 基准 百度 文心一言 5.0 发布
  - 2026 flagship LLM release GPT-5.4 GPT-6 Claude Opus 5 Gemini 3.1 Pro benchmarks context window
  - 2025 2026 大模型 上下文长度 1M token 突破 多模态 视频 Agent 能力 进展 报告
- `nner-parallel-2`: 35 条
  - global AI market size 2025 2026 forecast IDC Gartner billion USD growth rate
  - 中国人工智能市场规模 2025 2026 信通院 增速 亿元
  - AI data center capex 2025 2026 Microsoft Google Meta Amazon hyperscaler capital expenditure
  - 中国人工智能核心产业规模 2025年 2026年 万亿元 增长率 工信部
  - AI venture capital funding 2025 global investment $ billion generative AI startups Crunchbase PitchBook
  - 生成式人工智能 用户规模 2025年 中国 CNNIC 普及率 统计报告
  - AI coding assistant adoption 2025 2026 GitHub Copilot developers percentage code written statistics enterprise
  - Nvidia OpenAI Anthropic revenue 2025 2026 AI company annualized revenue billion data center
  - McKinsey state of AI 2026 enterprise adoption ROI generative AI use cases financial services healthcare manufacturing
  - 人工智能+ 行业应用 落地 案例 2026 效率提升 金融 医疗 制造 教育 政务 数据
  - why AI accelerated 2025 2026 inference cost decline reasoning models test-time compute drivers Stanford AI Index
  - cost per unit of AI intelligence decline 9x per year Epoch AI training inference price drop 2025 2026
  - 2026 AI capex guidance Microsoft Alphabet Amazon Meta data center spending electricity gigawatts Reuters
  - 国务院 关于深入实施"人工智能+"行动的意见 2027年 普及率70% 2030年 90% 智能经济 成为重要增长引擎
  - AI Index 2026 open source models share industry researchers talent
  - 2025 2026 推理模型 测试时计算 test-time compute 长思维链 进展 Gemini 3 GPT-5 Claude Opus 4.5 DeepSeek
  - 2026 large language model releases MoE architecture active parameters context length 1M tokens benchmark
  - 2025 2026 大模型 上下文长度 100万token MoE 多模态 架构 进展 国内 科技媒体
  - SWE-bench Verified score 2026 Claude Opus 4.5 GPT-5.2 Gemini 3 Terminal-bench GAIA benchmark results
  - AI training cost 2026 frontier model training compute million dollars Grok 4 Gemini 3 Epoch AI estimate
  - 2026 多模态大模型 原生统一架构 视频生成 世界模型 具身智能 VLM 进展 报告
  - Gemini 3 Deep Think thinking budget test-time compute scaling 2026 reasoning effort GPT-5.2 Pro inference tokens cost per million
  - 2026 LLM API pricing per million tokens comparison GPT-5.2 Gemini 3 Claude Opus 4.5 DeepSeek V4 price drop
  - 中国信通院 大模型 2026 技术进展 推理能力 智能体 Agent 标准化 报告 AI Index 2026 reasoning models
  - 2025 2026 AI芯片进展 英伟达Blackwell GB300 Rubin 华为昇腾910C 出货量 良率
  - 2025 2026 AI算力基础设施 数据中心 Stargate星际之门 项目进展 里程碑
  - 英伟达数据中心营收 2025财年 2026财年 GB300 出货 财报 增长
  - 2025 2026 AI重要事件时间线 DeepSeek-R1 Manus 人工智能+行动 政策 里程碑
  - 中国智能算力规模 2025 2026 EFLOPS 智算中心 建设进展
  - 国务院 深入实施人工智能+行动 意见 2025年8月 政策内容 目标
  - 美国 AI行动计划 America's AI Action Plan 2025年7月 白宫 主要内容
  - 2026年上半年 AI大事件盘点 里程碑 模型发布 芯片 重要事件
  - DeepSeek R1 英伟达股价暴跌 2025年1月 市值蒸发 标志性事件
  - 中国 算力电力协同 国家算力枢纽节点 2025 2026 政策 东数西算
  - GB300 NVL72 2025年量产 液冷 数据中心 里程碑 半年
