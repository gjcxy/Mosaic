## 自动分析结果

### 运行元数据

- conversationId: `p0-baseline-20261118_223233`
- 采集消息: 65 条，收到结束哨兵: True
- 消息类型: {"thinking": 29, "status": 6, "stream": 25, "error": 1, "result": 3, "end": 1}
- 消息来源 Agent: {"PlannerNode": 19, "ResearcherNode": 14, "AnalystNode": 9, "WriterNode": 19, "ReviewerNode": 2}
- 首条/末条时间: 2026-11-18T22:32:33.660+08:00 / 2026-11-18T23:09:14.252+08:00

### LLM 调用与 token

| 指标 | 旧 trace (2026-11-16) | 新基线 |
|---|---:|---:|
| 调用次数 | 26 | - |





### 网关调用

| role | candidate | outcome | 次数 |
|---|---|---|---:|
| main-agent | dashscope-main-fallback | error | 1 |
| main-agent | dashscope-main-fallback | success | 42 |
| main-agent | primary | cancelled | 27 |
| main-agent | primary | error | 31 |
| plan-agent | dashscope-plan-fallback | error | 1 |
| plan-agent | dashscope-plan-fallback | success | 15 |
| plan-agent | primary | cancelled | 12 |
| plan-agent | primary | error | 12 |

| role | candidate | 累计 latency(s) |
|---|---|---:|
| main-agent | dashscope-main-fallback | 1972.6 |
| main-agent | primary | 30.8 |
| plan-agent | dashscope-plan-fallback | 293.6 |
| plan-agent | primary | 4.6 |

### ReAct 步骤

- step 日志条数: 29
- 连续段（step=1 起算）: 4
- 每段累计 token: [39524, 272981, 51605, 65837]
- finishReason: {}

### 查询统计（网络搜索）

- query 总数: 37，去重后: 37
- 重复 query（同线程 Jaccard≥0.8）: 0（0.0%）
- 词数中位数: 7，>15 词: 0
- KB 检索次数: 3，命中: 13（3 次有命中记录）
- KB 平均命中条数: 4.3
- Tavily 返回条数统计: 37 次

### 错误/降级


### 观察体积

- obs 条数: 29，总字符: 134,052，中位数: 5065，最大: 13,042

### 逐线程查询明细

- `nner-parallel-2`: 12 条
  - 2025年中国人工智能核心产业规模 信通院 增速 亿元
  - 2025年全球人工智能市场规模 增速 IDC Gartner 预测
  - 2025年中国AI人工智能行业投融资规模 融资事件 统计
  - 2025年 中国智能算力规模 智算中心 增长 IDC 中国信通院
  - 2025年 全球AI芯片市场规模 英伟达 数据中心GPU 营收
  - 2025年 中国数据中心建设 投资规模 智算中心 累计 电力 消耗
  - 2025年中国企业大模型应用 采用率 渗透率 IDC 调研 应用场景
  - 2025年AI大模型落地 制造业 医疗 金融 教育 政务 典型案例 占比
  - 生成式人工智能行业应用水平评估 2025 信通院 落地 广度 深度
  - 2025年 DeepSeek 豆包 文心一言 通义千问 用户规模 月活 下载量
  - 2025年 ChatGPT 周活跃用户 OpenAI 规模 最新
  - AI对就业影响 2025 世界经济论坛 麦肯锡 报告 岗位 生产力提升 生成式AI 贡献 GDP
- `nner-parallel-1`: 25 条
  - 2025年 大模型版本迭代 GPT-5 Gemini 3 Claude 4 发布时间 能力提升
  - 2025年 中国大模型 DeepSeek Qwen3 通义千问 文心一言 发布 里程碑
  - 2025年 AI智能体 Agent 推理模型 多模态 突破进展
  - 2025 2026年 AI算力 英伟达 训练成本 推理成本下降 智能算力规模 中国
  - 2025年 开源大模型 Qwen DeepSeek Llama 下载量 开源生态 Hugging Face 全球第一
  - 2025年AI里程碑事件 DeepSeek 诺贝尔奖 工信部 科技日报 人工智能产业政策
  - 2025年 大模型 推理成本 下降 幅度 API价格 硬件成本 年降 深度求索
  - 2026年上半年 AI 重大进展 事件 盘点 大模型 机器人 官治智能
  - GPT-5 发布 2025年8月 OpenAI 能力 评估
  - 国务院 "人工智能+" 行动 意见 2025 政策 全文
  - 美国 芯片出口管制 2025 英伟达 H20 AI扩散规则 中国
  - 2025年 全球人工智能 投资 融资规模 资本投入 统计
  - 中国 智能算力规模 2025 智算中心 东数西算 统计 EFLOPS
  - 美国AI行动计划 2025 欧盟AI法案 实施时间表 大型科技公司数据中心投资 万亿美元
  - AI大模型 瓶颈 风险 幻觉 能耗 电力短缺 监管 2025 2026
  - 人工智能生成合成内容标识办法 人工智能安全治理框架 2025 实施 网信办
  - 数据中心 耗电量 2025 AI 电力需求 IEA 预测 TWh
  - 2025年 微软 谷歌 Meta 亚马逊 资本开支 AI 数据中心 capex 亿美元
  - 华为算魂 昇腾 国产AI芯片 2025 产能 应对出口管制 自主可控
  - 中国开源大模型 开发者生态 2025 Hugging Face 下载量 Qwen DeepSeek 全球领先
  - 北京 上海 人工智能政策 2025 算力券 模型券 地方措施 智能算力补贴
  - 数据中心 绿电 可再生能源 中国 2025 2026 电力供给 AI 算力 可持续
  - 中国 人工智能安全治理框架 2.0 2025 发布 AI风险 分级
  - 人工智能 高质量数据集 数据要素 2025 2026 建设 政策 公共数据开放
  - AI监管 处罚 红线 2025 2026 具身智能 风险 幻觉事则 安全事件 量化
