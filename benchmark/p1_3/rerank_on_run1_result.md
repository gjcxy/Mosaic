# 检索层评测结果（52 题 × 3 策略，top-5）

## 总体（块级 gold）

| 策略 | Recall@3 | Recall@5 | Precision@3 | MRR@5 | NDCG@5 |
|---|---:|---:|---:|---:|---:|
| hybrid | 100.0% | 100.0% | 38.5% | 0.837 | 0.868 |
| vector | 94.2% | 96.2% | 37.8% | 0.796 | 0.828 |
| es | 94.2% | 100.0% | 37.2% | 0.888 | 0.908 |

## 分题型 Recall@3 / Precision@3 / MRR@5 / NDCG@5

| 题型 | hybrid | vector | es |
|---|---|---|---|
| fact | 100.0% / 36.7% / 0.733 / 0.809 | 100.0% / 36.7% / 0.900 / 0.918 | 80.0% / 26.7% / 0.845 / 0.867 |
| concept | 100.0% / 33.3% / 0.900 / 0.925 | 90.0% / 30.0% / 0.875 / 0.905 | 100.0% / 33.3% / 0.900 / 0.928 |
| keyword | 100.0% / 33.3% / 0.955 / 0.966 | 81.8% / 27.3% / 0.576 / 0.639 | 100.0% / 33.3% / 0.955 / 0.966 |
| semantic | 100.0% / 33.3% / 0.758 / 0.798 | 100.0% / 36.4% / 0.818 / 0.871 | 90.9% / 33.3% / 0.841 / 0.874 |
| cross | 100.0% / 56.7% / 0.833 / 0.840 | 100.0% / 60.0% / 0.833 / 0.821 | 100.0% / 60.0% / 0.900 / 0.902 |

## 分难例 Recall@3 / Precision@3 / MRR@5 / NDCG@5

| 难例 | hybrid | vector | es |
|---|---|---|---|
| paraphrase | 100.0% / 33.3% / 0.758 / 0.798 | 100.0% / 36.4% / 0.818 / 0.871 | 90.9% / 33.3% / 0.841 / 0.874 |
| multi_hop | 100.0% / 52.8% / 0.778 / 0.784 | 100.0% / 58.3% / 0.778 / 0.794 | 100.0% / 58.3% / 0.875 / 0.882 |
| time | 100.0% / 42.4% / 1.000 / 0.982 | 100.0% / 45.5% / 0.955 / 0.952 | 100.0% / 42.4% / 1.000 / 0.989 |
| negation | 100.0% / 40.0% / 0.700 / 0.791 | 100.0% / 40.0% / 0.700 / 0.763 | 60.0% / 20.0% / 0.690 / 0.734 |

## 逐题明细（√=Recall@3 块级命中，k5=仅 top-5 命中，×=未命中）

| 题号 | 题型 | 难例 | 题目 | hybrid | vector | es |
|---|---|---|---|---|---|---|
| F1 | fact | time | 2026年中国人工智能产业规模预计达到多少亿元？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| F2 | fact | - | PER-MAF 框架在实验评估中的任务完成率是多少？ | √ P=0.33 MRR=0.50 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| F3 | fact | - | 智能研究助手的产品核心定位是什么？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| F4 | fact | - | Spring Boot 开发规范中推荐使用哪种依赖注入方式？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| F5 | fact | - | Tavily 搜索结果针对 AI 应用做了哪些优化？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| F6 | fact | - | 产品中质量审核模块（Reviewer）的主要职责是什么？ | √ P=0.33 MRR=0.33 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| F7 | fact | negation,time | 以下哪项不是 2026 年中国 AI 产业发展趋势报告提到的 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| F8 | fact | negation | 以下哪项不是 PER-MAF 论文实验评估中报告的指标？ | √ P=0.33 MRR=0.50 | √ P=0.33 MRR=0.50 | √ P=0.33 MRR=1.00 |
| F9 | fact | negation | 以下哪项不是智能研究助手技术架构中使用的组件？ | √ P=0.33 MRR=0.50 | √ P=0.33 MRR=0.50 | k5 P=0.00 MRR=0.25 |
| F10 | fact | negation | 以下哪项不是 Spring Boot 开发规范推荐的做法？ | √ P=0.67 MRR=0.50 | √ P=0.67 MRR=1.00 | k5 P=0.00 MRR=0.20 |
| C1 | concept | - | 什么是 Plan-Execute-Reflect 模式？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=0.50 |
| C2 | concept | - | 混合检索中向量与关键词结果的融合方式是什么？ | √ P=0.33 MRR=1.00 | k5 P=0.00 MRR=0.25 | √ P=0.33 MRR=1.00 |
| C3 | concept | time | 2026 年大模型技术正在发生哪些演进？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| C4 | concept | - | PER-MAF 的自动反思与修正机制由哪个组件负责？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| C5 | concept | - | 智能研究助手的“研究副驾驶”定位意味着什么？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| C6 | concept | - | 混合 RAG 架构中，Tavily 搜索与本地知识库分别适合 | √ P=0.33 MRR=0.50 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| C7 | concept | - | Spring Boot 规范对依赖注入方式有什么要求？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| C8 | concept | time | 端侧 AI 的普及对推理成本有什么影响？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| C9 | concept | multi_hop | ReAct 模式与 Plan-and-Execute 模式在 | √ P=0.33 MRR=0.50 | √ P=0.33 MRR=0.50 | √ P=0.33 MRR=0.50 |
| C10 | concept | - | Tavily 的结构化输出包含哪些字段，为什么适合直接给 L | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| K1 | keyword | - | tavilysearch 配置中的 include-answ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| K2 | keyword | - | 错误码 USR-1001 对应什么业务场景？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| K3 | keyword | - | 论文编号 CN-2026-049-004 是什么类型的编号？ | √ P=0.33 MRR=1.00 | × P=0.00 MRR=0.00 | √ P=0.33 MRR=1.00 |
| K4 | keyword | - | PER-MAF 中的 P、E、R 分别对应哪三个阶段？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=0.50 | √ P=0.33 MRR=1.00 |
| K5 | keyword | - | 产品说明中，混合检索使用什么融合算法？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=0.33 | √ P=0.33 MRR=1.00 |
| K6 | keyword | time | 2026 年 AI PC 渗透率预计突破多少？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| K7 | keyword | - | XxxServiceImpl 对应 Spring Boot  | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=0.50 | √ P=0.33 MRR=0.50 |
| K8 | keyword | - | Tavily 的 search_depth 支持哪两种配置值 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| K9 | keyword | negation | 以下哪个字段不属于 Tavily 搜索结果的 results | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=0.50 | √ P=0.33 MRR=1.00 |
| K10 | keyword | time | 2026 年企业级 AI Agent 部署量同比增长多少？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=0.50 | √ P=0.33 MRR=1.00 |
| K11 | keyword | - | 论文的引用格式中，页码范围是多少？ | √ P=0.33 MRR=0.50 | × P=0.00 MRR=0.00 | √ P=0.33 MRR=1.00 |
| S1 | semantic | paraphrase | 如何保证生成的研究报告内容真实可信？ | √ P=0.33 MRR=0.50 | √ P=0.33 MRR=0.50 | √ P=0.33 MRR=1.00 |
| S2 | semantic | paraphrase | 有哪些办法可以降低 AI 搜索服务的运营开销？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=0.50 |
| S3 | semantic | paraphrase,time | 现在布局 AI 赛道，钱应该往哪些方向投？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| S4 | semantic | paraphrase | 企业准备把客服流程智能化，应该重点关注哪类 AI 应用形态？ | √ P=0.33 MRR=0.50 | √ P=0.33 MRR=0.50 | √ P=0.33 MRR=0.50 |
| S5 | semantic | paraphrase | 接口出错时，怎么让前端拿到统一格式的错误信息？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| S6 | semantic | paraphrase | 新同事接手一个 Spring Boot 微服务，应该按照什么 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| S7 | semantic | paraphrase | 搜索调用量很大时，怎样控制 Tavily 的使用成本？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| S8 | semantic | paraphrase,time | 多模态能力为什么会成为 2026 年大模型厂商的竞争焦点？ | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.33 MRR=1.00 |
| S9 | semantic | paraphrase | 如何判断一份研究报告是否真正紧扣研究主题？ | √ P=0.33 MRR=0.33 | √ P=0.33 MRR=0.50 | √ P=0.33 MRR=1.00 |
| S10 | semantic | paraphrase,multi_hop | 怎样把外部实时新闻和公司内部资料结合起来做研究？ | √ P=0.33 MRR=0.50 | √ P=0.67 MRR=0.50 | √ P=0.67 MRR=1.00 |
| S11 | semantic | paraphrase | 公司想省钱，搜外网资料时该注意什么？ | √ P=0.33 MRR=0.50 | √ P=0.33 MRR=1.00 | k5 P=0.00 MRR=0.25 |
| X1 | cross | multi_hop | 智能研究助手的多源数据采集能力涉及哪些外部技术与数据源？ | √ P=0.67 MRR=1.00 | √ P=0.33 MRR=1.00 | √ P=0.67 MRR=1.00 |
| X2 | cross | multi_hop | 智能体架构模式经历了怎样的演进路径？ | √ P=0.67 MRR=1.00 | √ P=0.67 MRR=1.00 | √ P=0.33 MRR=1.00 |
| X3 | cross | multi_hop | 项目中 Planner、Analyst、Reviewer 的 | √ P=0.67 MRR=1.00 | √ P=0.67 MRR=1.00 | √ P=0.67 MRR=1.00 |
| X4 | cross | multi_hop | 智能研究助手的报告生成与质量审核流程，分别对应 PER-MA | √ P=0.33 MRR=0.33 | √ P=0.33 MRR=0.33 | √ P=0.33 MRR=0.50 |
| X5 | cross | multi_hop,time | 2026 年中国 AI 产业规模的数据在产业报告和 Tavi | √ P=1.00 MRR=1.00 | √ P=1.00 MRR=1.00 | √ P=1.00 MRR=1.00 |
| X6 | cross | multi_hop | 混合检索的本地知识库与 Tavily 外部搜索，在产品说明与 | √ P=0.67 MRR=0.50 | √ P=0.67 MRR=0.50 | √ P=0.67 MRR=1.00 |
| X7 | cross | multi_hop | Spring Boot 规范的统一异常处理如何支撑研究助手后 | √ P=0.33 MRR=1.00 | √ P=0.67 MRR=1.00 | √ P=0.67 MRR=0.50 |
| X8 | cross | multi_hop,time | 端侧 AI 与 AI Agent 的爆发，会怎样影响企业级研 | √ P=0.67 MRR=1.00 | √ P=0.67 MRR=1.00 | √ P=0.67 MRR=1.00 |
| X9 | cross | multi_hop | PER-MAF 的实验指标与产品 Reviewer 的质量目 | √ P=0.33 MRR=0.50 | √ P=0.33 MRR=0.50 | √ P=0.67 MRR=1.00 |
| X10 | cross | multi_hop,time | Tavily 的 include_answer 返回的产业规 | √ P=0.33 MRR=1.00 | √ P=0.67 MRR=1.00 | √ P=0.33 MRR=1.00 |

非全策略命中题（至少一个策略未 Recall@3 命中）：**6** 道