# P0-3 噪声率初判表（20 条 P0-0 query）

> √ = 结果直接对应 query 意图；× = 无关/边缘相关/导航页/范围不符。
> 标注为 AI 初判，待人工复核；原始/规则后 top-5 均附完整 URL。

**总体**：规则前 15/100（15.0%），串行合并 17/100（17.0%），轮转合并 15/100（15.0%）。

| 题号 | 原始词数 | 生效条数 | 规则前噪声 | 串行合并噪声 | 轮转合并噪声 |
|---|---:|---:|---:|---:|---:|
| Q01 | 4 | 1 | 0/5 | 0/5 | 0/5 |
| Q02 | 3 | 1 | 2/5 | 2/5 | 2/5 |
| Q03 | 9 | 2 | 0/5 | 0/5 | 0/5 |
| Q04 | 6 | 1 | 0/5 | 0/5 | 0/5 |
| Q05 | 10 | 2 | 1/5 | 1/5 | 0/5 |
| Q06 | 6 | 1 | 3/5 | 2/5 | 2/5 |
| Q07 | 5 | 1 | 0/5 | 0/5 | 0/5 |
| Q08 | 9 | 2 | 0/5 | 0/5 | 0/5 |
| Q09 | 8 | 1 | 0/5 | 0/5 | 0/5 |
| Q10 | 6 | 1 | 0/5 | 0/5 | 0/5 |
| Q11 | 6 | 1 | 3/5 | 3/5 | 3/5 |
| Q12 | 6 | 1 | 0/5 | 0/5 | 0/5 |
| Q13 | 10 | 2 | 0/5 | 1/5 | 2/5 |
| Q14 | 7 | 1 | 0/5 | 0/5 | 0/5 |
| Q15 | 7 | 1 | 1/5 | 1/5 | 1/5 |
| Q16 | 9 | 2 | 0/5 | 0/5 | 0/5 |
| Q17 | 10 | 2 | 2/5 | 5/5 | 5/5 |
| Q18 | 9 | 2 | 2/5 | 1/5 | 0/5 |
| Q19 | 10 | 2 | 0/5 | 1/5 | 0/5 |
| Q20 | 10 | 2 | 1/5 | 0/5 | 0/5 |

## Q01（原始 4 词 → 生效 1 条）

- 原始 query: `2025年中国人工智能核心产业规模 信通院 增速 亿元`
- 生效 query: `2025年中国人工智能核心产业规模 信通院 增速 亿元`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 今年人工智能核心产业规模有望超万亿元 --经济·科技--人民网 | http://finance.people.com.cn/n1/2025/1215/c1004-40624006.html |
| 2 | √ | 中國通信院料今年內地AI核心產業規模有望逾1.2萬億人幣 | https://hk.finance.yahoo.com/news/%E4%B8%AD%E5%9C%8B%E9%80%9A%E4%BF%A1%E9%99%A2%E6%96%99%E4%BB%8A%E5%B9%B4%E5%85%A7%E5%9C%B0ai%E6%A0%B8%E5%BF%83%E7%94%A2%E6%A5%AD%E8%A6%8F%E6%A8%A1%E6%9C%89%E6%9C%9B%E9%80%BE1-2%E8%90%AC%E5%84%84%E4%BA%BA%E5%B9%A3-061836339.html |
| 3 | √ | 中国信通院：今年我国人工智能核心产业规模有望超过1.2万亿元-新华网 | http://www.xinhuanet.com/tech/20251215/071bdd29f56348f1ae3102b8507ff25e/c.html |
| 4 | √ | 中國通信院料今年內地AI核心產業規模有望逾1.2萬億人幣 | https://hk.finance.yahoo.com/news/中國通信院料今年內地ai核心產業規模有望逾1-2萬億人幣-061836339.html |
| 5 | √ | 中国信通院：2025 年我国人工智能产业规模超 1.2 万亿元，同比增长 40%_新浪科技_新浪网 | https://finance.sina.com.cn/tech/digi/2026-08-03/doc-inikzzhc6133513.shtml |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 今年人工智能核心产业规模有望超万亿元 --经济·科技--人民网 | http://finance.people.com.cn/n1/2025/1215/c1004-40624006.html |
| 2 | √ | 中國通信院料今年內地AI核心產業規模有望逾1.2萬億人幣 | https://hk.finance.yahoo.com/news/%E4%B8%AD%E5%9C%8B%E9%80%9A%E4%BF%A1%E9%99%A2%E6%96%99%E4%BB%8A%E5%B9%B4%E5%85%A7%E5%9C%B0ai%E6%A0%B8%E5%BF%83%E7%94%A2%E6%A5%AD%E8%A6%8F%E6%A8%A1%E6%9C%89%E6%9C%9B%E9%80%BE1-2%E8%90%AC%E5%84%84%E4%BA%BA%E5%B9%A3-061836339.html |
| 3 | √ | 中国信通院：今年我国人工智能核心产业规模有望超过1.2万亿元-新华网 | http://www.xinhuanet.com/tech/20251215/071bdd29f56348f1ae3102b8507ff25e/c.html |
| 4 | √ | 中國通信院料今年內地AI核心產業規模有望逾1.2萬億人幣 | https://hk.finance.yahoo.com/news/中國通信院料今年內地ai核心產業規模有望逾1-2萬億人幣-061836339.html |
| 5 | √ | 中国信通院：2025 年我国人工智能产业规模超 1.2 万亿元，同比增长 40%_新浪科技_新浪网 | https://finance.sina.com.cn/tech/digi/2026-08-03/doc-inikzzhc6133513.shtml |


## Q02（原始 3 词 → 生效 1 条）

- 原始 query: `2025年中国AI人工智能行业投融资规模 融资事件 统计`
- 生效 query: `2025年中国AI人工智能行业投融资规模 融资事件 统计`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 报告：2025年中国AI投资呈脱虚向实、投早投小趋势-经济参考网 _ 新华社《经济参考报》官方网站 | http://jjckb.xinhuanet.com/20251228/28b9a08eda8f49538b014686f105f369/c.html |
| 2 | √ | 2025年8月人工智能投融资观察 · 极新月报 - 维科号V | https://mp.ofweek.com/ai/a056714847507 |
| 3 | × | 2025年机器人投融资大盘点：谁在为“AI+机器人”买单？-36氪 | https://m.36kr.com/p/3322001698645255 |
| 4 | √ | 2025年中国人工智能行业投融资分析报告300+份汇总解读/附 PDF下载_百度_拓端研究室-openvela | https://openvela.csdn.net/694b50005b9f5f31781a16bd.html |
| 5 | × | 介绍2025年人工智能指数报告 - Stanford HAI | https://hai.stanford.edu/assets/files/hai_ai_index_report_2025_chinese_version_061325.pdf |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 报告：2025年中国AI投资呈脱虚向实、投早投小趋势-经济参考网 _ 新华社《经济参考报》官方网站 | http://jjckb.xinhuanet.com/20251228/28b9a08eda8f49538b014686f105f369/c.html |
| 2 | √ | 2025年8月人工智能投融资观察 · 极新月报 - 维科号V | https://mp.ofweek.com/ai/a056714847507 |
| 3 | × | 2025年机器人投融资大盘点：谁在为“AI+机器人”买单？-36氪 | https://m.36kr.com/p/3322001698645255 |
| 4 | √ | 2025年中国人工智能行业投融资分析报告300+份汇总解读/附 PDF下载_百度_拓端研究室-openvela | https://openvela.csdn.net/694b50005b9f5f31781a16bd.html |
| 5 | × | 介绍2025年人工智能指数报告 - Stanford HAI | https://hai.stanford.edu/assets/files/hai_ai_index_report_2025_chinese_version_061325.pdf |


## Q03（原始 9 词 → 生效 2 条）

- 原始 query: `2025年 大模型版本迭代 GPT-5 Gemini 3 Claude 4 发布时间 能力提升`
- 生效 query: `2025年 大模型版本迭代 GPT-5 Gemini 3`；`Claude 4 发布时间 能力提升`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 我的 2025 大模型年度总结 - Eslzzyl - 博客园 | https://www.cnblogs.com/eslzzyl/p/19413143 |
| 2 | √ | 一文读懂GPT-5发布会｜价格屠夫、编程惊艳，新功能乏善可陈 - 华尔街见闻 | https://wallstreetcn.com/articles/3752905 |
| 3 | √ | 2025大模型半年回顾：模型速度变缓-虎嗅网 | https://m.huxiu.com/article/4506219.html |
| 4 | √ | 全球AI模型发布时间线(持续更新) | https://zhuanlan.zhihu.com/p/14903006525 |
| 5 | √ | 重新测试所有AI代码生成器（2025年更新）：GPT-5 vs Claude 4.1 vs Gemini 2.5 Pro——为何“赢家”仍取决于你的技术栈_gpt5和claude4哪个更适合开发软件-CSDN博客 | https://blog.csdn.net/anspire/article/details/151138121 |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 一文读懂谷歌最强大模型Gemini 3：下半年最大惊喜，谷歌王朝回归-36氪 | https://m.36kr.com/p/3559405464648835 |
| 2 | √ | 麻省理工科技评论-Claude 4系列模型正式发布，号称“世界上最好的”AI编程模型 | https://www.mittrchina.com/news/detail/14819 |
| 3 | √ | 25年11月底AI大模型动态跟踪——Gemini 3.0 Pro新王降临 - 知乎 | https://zhuanlan.zhihu.com/p/1974562766535799755 |
| 4 | √ | LLM（十八）/ Anthropic发布史上最强编程模型：Claude 4 | https://zhuanlan.zhihu.com/p/1910364237114610860 |
| 5 | √ | 我的 2025 大模型年度总结 - Eslzzyl - 博客园 | https://www.cnblogs.com/eslzzyl/p/19413143 |


## Q04（原始 6 词 → 生效 1 条）

- 原始 query: `2025年 AI智能体 Agent 推理模型 多模态 突破进展`
- 生效 query: `2025年 AI智能体 Agent 推理模型 多模态 突破进展`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 2025年业界AI智能体技术进展与趋势报告 | https://zhuanlan.zhihu.com/p/1922245926895986673 |
| 2 | √ | 云端智能体AI Agent 技术与应用研究报告（2025 年） | https://www.cdut.edu.cn/__local/4/0D/AA/6FAB908B8B2CFB101E23267E190_939CC54B_120A27.pdf |
| 3 | √ | 2025年企业级智能体开发平台应用报告：从工具到生产力的重塑-阿里云开发者社区 | https://developer.aliyun.com/article/1687373 |
| 4 | √ | 一文看懂2025年Agent六大最新趋势｜AI专栏 | https://blog.ppio.com/yi-wen-kan-dong-2025nian-agentliu-da-zui-xin-qu-shi-aizhuan-lan |
| 5 | √ | 大模型周报(03.01 - 03.08) : AI Agent新进展 | https://www.iyiou.com/data/202603091123525 |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 2025年业界AI智能体技术进展与趋势报告 | https://zhuanlan.zhihu.com/p/1922245926895986673 |
| 2 | √ | 云端智能体AI Agent 技术与应用研究报告（2025 年） | https://www.cdut.edu.cn/__local/4/0D/AA/6FAB908B8B2CFB101E23267E190_939CC54B_120A27.pdf |
| 3 | √ | 2025年企业级智能体开发平台应用报告：从工具到生产力的重塑-阿里云开发者社区 | https://developer.aliyun.com/article/1687373 |
| 4 | √ | 一文看懂2025年Agent六大最新趋势｜AI专栏 | https://blog.ppio.com/yi-wen-kan-dong-2025nian-agentliu-da-zui-xin-qu-shi-aizhuan-lan |
| 5 | √ | 大模型周报(03.01 - 03.08) : AI Agent新进展 | https://www.iyiou.com/data/202603091123525 |


## Q05（原始 10 词 → 生效 2 条）

- 原始 query: `2025年 开源大模型 Qwen DeepSeek Llama 下载量 开源生态 Hugging Face 全球第一`
- 生效 query: `2025年 开源大模型 Qwen DeepSeek Llama`；`下载量 开源生态 Hugging Face 全球第一`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | Hugging Face夏季报告：Qwen下载20.45亿次占开源半壁江山，Agent流量成第一用户 | https://zhuanlan.zhihu.com/p/2073364386014557023 |
| 2 | √ | 开源大模型全球洗牌！阿里千问累计下载量近10亿：美国份额被挤压_新浪科技_新浪网 | https://finance.sina.com.cn/tech/roll/2026-04-11/doc-inhuauvf9648437.shtml |
| 3 | √ | Generative AI 技術交流中心 / 開源大模型被通義千問刷榜 / Facebook | https://www.facebook.com/groups/gaitech/posts/1324291265421752 |
| 4 | × | DeepSeek加速陸大廠AI布局！阿里巴巴Qwen衝刺客戶端 騰訊元寶首超豆包 | https://hk.finance.yahoo.com/news/deepseek%E5%8A%A0%E9%80%9F%E9%99%B8%E5%A4%A7%E5%BB%A0ai%E5%B8%83%E5%B1%80-%E9%98%BF%E9%87%8C%E5%B7%B4%E5%B7%B4qwen%E8%A1%9D%E5%88%BA%E5%AE%A2%E6%88%B6%E7%AB%AF-%E9%A8%B0%E8%A8%8A%E5%85%83%E5%AF%B6%E9%A6%96%E8%B6%85%E8%B1%86%E5%8C%85-052003797.html |
| 5 | √ | 阿里千問3.5登頂Hugging Face！中國大模型霸榜前10佔8席 下載量超過美國 | https://hk.finance.yahoo.com/news/%E9%98%BF%E9%87%8C%E5%8D%83%E5%95%8F3-5%E7%99%BB%E9%A0%82hugging-face-%E4%B8%AD%E5%9C%8B%E5%A4%A7%E6%A8%A1%E5%9E%8B%E9%9C%B8%E6%A6%9C%E5%89%8D10%E4%BD%948%E5%B8%AD-%E4%B8%8B%E8%BC%89%E9%87%8F%E8%B6%85%E9%81%8E%E7%BE%8E%E5%9C%8B-083006425.html |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 開源大模型的“四強爭霸”：Llama、GLM、Qwen 與 DeepSeek的巔峰對決 ！2025 / 科技 / 鉅亨號 / Anue鉅亨 | https://hao.cnyes.com/post/210183 |
| 2 | √ | 阿里通義千問系列模型下載量突破10億次 | https://hk.finance.yahoo.com/news/%E9%98%BF%E9%87%8C%E9%80%9A%E7%BE%A9%E5%8D%83%E5%95%8F%E7%B3%BB%E5%88%97%E6%A8%A1%E5%9E%8B%E4%B8%8B%E8%BC%89%E9%87%8F%E7%AA%81%E7%A0%B410%E5%84%84%E6%AC%A1-034619984.html |
| 3 | √ | 谁是开源大模型之王？Llama、DeepSeek还是Qwen？ | https://zhuanlan.zhihu.com/p/1928899343265538929 |
| 4 | √ | 阿里千問3.5登頂Hugging Face！中國大模型霸榜前10佔8席 下載量超過美國 | https://hk.finance.yahoo.com/news/%E9%98%BF%E9%87%8C%E5%8D%83%E5%95%8F3-5%E7%99%BB%E9%A0%82hugging-face-%E4%B8%AD%E5%9C%8B%E5%A4%A7%E6%A8%A1%E5%9E%8B%E9%9C%B8%E6%A6%9C%E5%89%8D10%E4%BD%948%E5%B8%AD-%E4%B8%8B%E8%BC%89%E9%87%8F%E8%B6%85%E9%81%8E%E7%BE%8E%E5%9C%8B-083006425.html |
| 5 | √ | 谁是开源大模型之王？Llama、DeepSeek还是Qwen？_腾讯新闻 | https://news.qq.com/rain/a/20250716A08PSB00 |


## Q06（原始 6 词 → 生效 1 条）

- 原始 query: `2025年AI里程碑事件 DeepSeek 诺贝尔奖 工信部 科技日报 人工智能产业政策`
- 生效 query: `2025年AI里程碑事件 DeepSeek 诺贝尔奖 工信部 人工智能产业政策`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 2025国际十大科技新闻解读 | https://www.stdaily.com/web/gdxw/2025-12/25/content_452583.html |
| 2 | × | 介绍2025年人工智能指数报告 - Stanford HAI | https://hai.stanford.edu/assets/files/hai_ai_index_report_2025_chinese_version_061325.pdf |
| 3 | √ | 国海证券：“AI+制造”政策重磅发布 或将驱动工业软件需求释放 提供者 智通财经 | https://cn.investing.com/news/stock-market-news/article-3157988 |
| 4 | × | DeepSeek | https://tavily.com/knowledge/company/Wx7nH1Ciri18 |
| 5 | × | DeepSeek AI | https://tavily.com/knowledge/company/LAfirX2dI9uN |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 2025人工智能破壁时刻 / DeepSeek火爆一年间-新华网 | https://www.news.cn/digital/20251211/80f702c6c7934ba58497c508d46aeb1c/c.html |
| 2 | √ | 国家知识产权局 媒体视点 中国人工智能创新何以令海外惊叹（人民网） | https://www.cnipa.gov.cn/art/2025/2/18/art_55_197577.html |
| 3 | × | 介绍2025年人工智能指数报告 - Stanford HAI | https://hai.stanford.edu/assets/files/hai_ai_index_report_2025_chinese_version_061325.pdf |
| 4 | √ | 国海证券：“AI+制造”政策重磅发布 或将驱动工业软件需求释放 提供者 智通财经 | https://cn.investing.com/news/stock-market-news/article-3157988 |
| 5 | × | DeepSeek | https://tavily.com/knowledge/company/Wx7nH1Ciri18 |


## Q07（原始 5 词 → 生效 1 条）

- 原始 query: `2025年 全球AI芯片市场规模 英伟达 数据中心GPU 营收`
- 生效 query: `2025年 全球AI芯片市场规模 英伟达 数据中心GPU 营收`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 国内外AI芯片主流产品及未来5年发展计划调研报告 - 知乎 | https://zhuanlan.zhihu.com/p/2035819335441236955 |
| 2 | √ | 海外研选 / 美银：2030年AI数据中心市场将达1.7万亿美元 英伟达维持主导地位 | https://www.cls.cn/detail/2372811 |
| 3 | √ | 2025年10月电子元器件供应链最新动态：全球半导体市场洞察与行情、原厂供应及价格调整 | https://ambleelec.com/NewsDetail/831 |
| 4 | √ | 英伟达恢复中国AI芯片生产,CEO预测订单规模将达1万亿美元 提供者 Investing.com | https://cn.investing.com/news/stock-market-news/article-3266325 |
| 5 | √ | AI系列专题报告（一） - 算力 | https://pdf.dfcfw.com/pdf/H3_AP202506121689781660_1.pdf |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 国内外AI芯片主流产品及未来5年发展计划调研报告 - 知乎 | https://zhuanlan.zhihu.com/p/2035819335441236955 |
| 2 | √ | 海外研选 / 美银：2030年AI数据中心市场将达1.7万亿美元 英伟达维持主导地位 | https://www.cls.cn/detail/2372811 |
| 3 | √ | 2025年10月电子元器件供应链最新动态：全球半导体市场洞察与行情、原厂供应及价格调整 | https://ambleelec.com/NewsDetail/831 |
| 4 | √ | 英伟达恢复中国AI芯片生产,CEO预测订单规模将达1万亿美元 提供者 Investing.com | https://cn.investing.com/news/stock-market-news/article-3266325 |
| 5 | √ | AI系列专题报告（一） - 算力 | https://pdf.dfcfw.com/pdf/H3_AP202506121689781660_1.pdf |


## Q08（原始 9 词 → 生效 2 条）

- 原始 query: `2025年 大模型 推理成本 下降 幅度 API价格 硬件成本 年降 深度求索`
- 生效 query: `2025年 大模型 推理成本 下降 幅度`；`API价格 硬件成本 年降 深度求索`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 大模型推理成本一年降99.7%，背后推手与云计算格局重塑 - CSDN | https://www.csdn.net/detail/webblog_79013181/62969 |
| 2 | √ | AI硬件价格下降最快可能在什么时候出现？/张瑜/芯片/降价/成本/模型_新浪新闻 | https://k.sina.com.cn/article_7880068204_1d5b04c6c06801fdug.html?from=tech |
| 3 | √ | 大模型API价格战白热化：2026下半年推理成本再降90% | https://www.hero-tale.com/ai/news/ai-llm-price-war-2026h2.html |
| 4 | √ | 推理成本 | https://baike.baidu.com/item/推理成本/67480650 |
| 5 | √ | DeepSeek推新版模型 API大幅降價逾五成 | https://hk.finance.yahoo.com/news/deepseek%E6%8E%A8%E6%96%B0%E7%89%88%E6%A8%A1%E5%9E%8B-api%E5%A4%A7%E5%B9%85%E9%99%8D%E5%83%B9%E9%80%BE%E4%BA%94%E6%88%90-230619076.html |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 2025 AI深度前瞻：推理成本暴降90%，智能体迎GPT时刻，空间智能涌现 | https://zhuanlan.zhihu.com/p/16278460843 |
| 2 | √ | “涨价潮”来袭：DeepSeek领涨，国产大模型告别价格战？/界面新闻 · JMedia | https://www.jiemian.com/article/13281087.html |
| 3 | √ | 李飞飞实验室2025 AI报告出炉：AI推理成本降低至1/280，中美AI模型差距更小了 – 量子位 | https://www.qbitai.com/2025/04/271959.html |
| 4 | √ | 涨价的智谱 vs 降价的DeepSeek：同一轮AI竞赛，两种不同的生存逻辑-钛媒体官方网站 | https://www.tmtpost.com/8019143.html |
| 5 | √ | 介绍2025年人工智能指数报告 - Stanford HAI | https://hai.stanford.edu/assets/files/hai_ai_index_report_2025_chinese_version_061325.pdf |


## Q09（原始 8 词 → 生效 1 条）

- 原始 query: `2026年上半年 AI 重大进展 事件 盘点 大模型 机器人 官治智能`
- 生效 query: `2026年上半年 AI 重大进展 事件 盘点 大模型 机器人 官治智能`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 2026年4月第二周AI圈大事件：GPT-6官宣、中国模型称霸、智能体爆发全景解读 - ljbguanli - 博客园 | https://www.cnblogs.com/ljbguanli/p/20036194 |
| 2 | √ | 2026十大AI趋势发布，背后暗藏三条主线 | https://zhuanlan.zhihu.com/p/1993658394272358779 |
| 3 | √ | 关于2026年科技行业的12个关键问答（AI、自动驾驶、机器人、世界模型、美股...）-36氪 | https://m.36kr.com/p/3638729326719750 |
| 4 | √ | 2026 年最新 AI 模型盘点：每项业务任务该选哪个模型 | https://origami.sa/zh/blog/ai-models-2026-which-one-for-each-task |
| 5 | √ | 来自微软研究院的2026年前沿观察 - Microsoft Research | https://www.microsoft.com/en-us/research/articles/whats-next-in-ai |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 2026年4月第二周AI圈大事件：GPT-6官宣、中国模型称霸、智能体爆发全景解读 - ljbguanli - 博客园 | https://www.cnblogs.com/ljbguanli/p/20036194 |
| 2 | √ | 2026十大AI趋势发布，背后暗藏三条主线 | https://zhuanlan.zhihu.com/p/1993658394272358779 |
| 3 | √ | 关于2026年科技行业的12个关键问答（AI、自动驾驶、机器人、世界模型、美股...）-36氪 | https://m.36kr.com/p/3638729326719750 |
| 4 | √ | 2026 年最新 AI 模型盘点：每项业务任务该选哪个模型 | https://origami.sa/zh/blog/ai-models-2026-which-one-for-each-task |
| 5 | √ | 来自微软研究院的2026年前沿观察 - Microsoft Research | https://www.microsoft.com/en-us/research/articles/whats-next-in-ai |


## Q10（原始 6 词 → 生效 1 条）

- 原始 query: `2025年中国企业大模型应用 采用率 渗透率 IDC 调研 应用场景`
- 生效 query: `2025年中国企业大模型应用 采用率 渗透率 IDC 调研 应用场景`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 2025年中国企业级AI Agent应用实践研究报告_市场_采购_智能 | https://www.sohu.com/a/940523168_121826715?scm=10001.8085_13-8085_13.0.0-0-0-0-0.0 |
| 2 | √ | IDC：2024年工业大模型应用市场规模约12.1亿元人民币 提供者 智通财经 | https://cn.investing.com/news/stock-market-news/article-3024249 |
| 3 | √ | 预见2025：《2025年中国大模型行业全景图谱》（附市场规模、竞争格局和发展趋势等） 提供者 前瞻网 | https://cn.investing.com/news/economy-news/article-2767537 |
| 4 | √ | 中国企业AI大模型落地应用现状调研报告 / PDF | https://www.scribd.com/document/950882768/%E4%B8%AD%E5%9B%BD%E4%BC%81%E4%B8%9AAI%E5%A4%A7%E6%A8%A1%E5%9E%8B%E8%90%BD%E5%9C%B0%E5%BA%94%E7%94%A8%E7%8E%B0%E7%8A%B6%E8%B0%83%E7%A0%94%E6%8A%A5%E5%91%8A |
| 5 | √ | 2025年中国多模态大模型行业文娱媒体应用场景 多模态大模型提升文娱媒体创作效率【组图】 提供者 前瞻网 | https://cn.investing.com/news/economy-news/article-2813583 |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 2025年中国企业级AI Agent应用实践研究报告_市场_采购_智能 | https://www.sohu.com/a/940523168_121826715?scm=10001.8085_13-8085_13.0.0-0-0-0-0.0 |
| 2 | √ | IDC：2024年工业大模型应用市场规模约12.1亿元人民币 提供者 智通财经 | https://cn.investing.com/news/stock-market-news/article-3024249 |
| 3 | √ | 预见2025：《2025年中国大模型行业全景图谱》（附市场规模、竞争格局和发展趋势等） 提供者 前瞻网 | https://cn.investing.com/news/economy-news/article-2767537 |
| 4 | √ | 中国企业AI大模型落地应用现状调研报告 / PDF | https://www.scribd.com/document/950882768/%E4%B8%AD%E5%9B%BD%E4%BC%81%E4%B8%9AAI%E5%A4%A7%E6%A8%A1%E5%9E%8B%E8%90%BD%E5%9C%B0%E5%BA%94%E7%94%A8%E7%8E%B0%E7%8A%B6%E8%B0%83%E7%A0%94%E6%8A%A5%E5%91%8A |
| 5 | √ | 2025年中国多模态大模型行业文娱媒体应用场景 多模态大模型提升文娱媒体创作效率【组图】 提供者 前瞻网 | https://cn.investing.com/news/economy-news/article-2813583 |


## Q11（原始 6 词 → 生效 1 条）

- 原始 query: `生成式人工智能行业应用水平评估 2025 信通院 落地 广度 深度`
- 生效 query: `生成式人工智能行业应用水平评估 2025 信通院 落地 广度 深度`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 人工智能产业发展研究报告 | https://www.caict.ac.cn/kxyj/qwfb/bps/202602/P020260202487301304903.pdf |
| 2 | × | 2025 综合算力指数 | http://221.179.172.81/images/20250827/86591756264246958.pdf |
| 3 | √ | 生成式人工智能应用发展报告（2025） | https://pdf.dfcfw.com/pdf/H301_AP202510241768289458_1.pdf |
| 4 | × | 信通院2025人工智能产业十大关键词：基础超级模型、自主性更强的智能体、走向实训的具身智能、萌芽中的世界模型、AI 正在重塑软件、开放智算生态、面向行业的高质量数据集、开源成为标配、缓解模型幻觉、人工智能国际公共产品 – 智慧城市行业分析 | https://www.smartcity.team/news/2025aikeyword |
| 5 | × | 信通院发布《人工智能安全治理研究报告（2025年）》 - 安全内参 / 决策者的网络安全知识库 | https://www.secrss.com/articles/86850 |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 人工智能产业发展研究报告 | https://www.caict.ac.cn/kxyj/qwfb/bps/202602/P020260202487301304903.pdf |
| 2 | × | 2025 综合算力指数 | http://221.179.172.81/images/20250827/86591756264246958.pdf |
| 3 | √ | 生成式人工智能应用发展报告（2025） | https://pdf.dfcfw.com/pdf/H301_AP202510241768289458_1.pdf |
| 4 | × | 信通院2025人工智能产业十大关键词：基础超级模型、自主性更强的智能体、走向实训的具身智能、萌芽中的世界模型、AI 正在重塑软件、开放智算生态、面向行业的高质量数据集、开源成为标配、缓解模型幻觉、人工智能国际公共产品 – 智慧城市行业分析 | https://www.smartcity.team/news/2025aikeyword |
| 5 | × | 信通院发布《人工智能安全治理研究报告（2025年）》 - 安全内参 / 决策者的网络安全知识库 | https://www.secrss.com/articles/86850 |


## Q12（原始 6 词 → 生效 1 条）

- 原始 query: `2025年 ChatGPT 周活跃用户 OpenAI 规模 最新`
- 生效 query: `2025年 ChatGPT 周活跃用户 OpenAI 规模 最新`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 新里程碑！ChatGPT周活躍用戶數突破9億 | https://hk.finance.yahoo.com/news/新里程碑-chatgpt周活躍用戶數突破9億-051026275.html |
| 2 | √ | 3年10倍！OpenAI实现200亿美元年化营收！但最终还是“被迫”卖广告？ | http://www.tradingkey.com/zh-hans/analysis/stocks/us-stock/261490866-openai-revenue-advertisement-tradingkey |
| 3 | √ | 3年10倍！OpenAI实现200亿美元年化营收！但最终还是“被迫”卖广告？ | https://www.tradingkey.com/zh-hans/analysis/stocks/us-stock/261490866-openai-revenue-advertisement-tradingkey |
| 4 | √ | 新里程碑！ChatGPT周活躍用戶數突破9億 | https://hk.finance.yahoo.com/news/%E6%96%B0%E9%87%8C%E7%A8%8B%E7%A2%91-chatgpt%E5%91%A8%E6%B4%BB%E8%BA%8D%E7%94%A8%E6%88%B6%E6%95%B8%E7%AA%81%E7%A0%B49%E5%84%84-051026275.html |
| 5 | √ | OpenAI年营收突破百亿美元大关，ChatGPT强劲增长成关键引擎 - 美南新闻 - 全美最大亚裔多媒体集团 | https://scdaily.com/zh-CN/post/79936 |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 新里程碑！ChatGPT周活躍用戶數突破9億 | https://hk.finance.yahoo.com/news/新里程碑-chatgpt周活躍用戶數突破9億-051026275.html |
| 2 | √ | 3年10倍！OpenAI实现200亿美元年化营收！但最终还是“被迫”卖广告？ | http://www.tradingkey.com/zh-hans/analysis/stocks/us-stock/261490866-openai-revenue-advertisement-tradingkey |
| 3 | √ | 3年10倍！OpenAI实现200亿美元年化营收！但最终还是“被迫”卖广告？ | https://www.tradingkey.com/zh-hans/analysis/stocks/us-stock/261490866-openai-revenue-advertisement-tradingkey |
| 4 | √ | 新里程碑！ChatGPT周活躍用戶數突破9億 | https://hk.finance.yahoo.com/news/%E6%96%B0%E9%87%8C%E7%A8%8B%E7%A2%91-chatgpt%E5%91%A8%E6%B4%BB%E8%BA%8D%E7%94%A8%E6%88%B6%E6%95%B8%E7%AA%81%E7%A0%B49%E5%84%84-051026275.html |
| 5 | √ | OpenAI年营收突破百亿美元大关，ChatGPT强劲增长成关键引擎 - 美南新闻 - 全美最大亚裔多媒体集团 | https://scdaily.com/zh-CN/post/79936 |


## Q13（原始 10 词 → 生效 2 条）

- 原始 query: `AI对就业影响 2025 世界经济论坛 麦肯锡 报告 岗位 生产力提升 生成式AI 贡献 GDP`
- 生效 query: `AI对就业影响 2025 世界经济论坛 麦肯锡 报告`；`岗位 生产力提升 生成式AI 贡献 GDP`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 争辩“AI失业论”：全球8亿岗位将遭AI冲击？人机协同将成主流！AI精英解锁高薪红利 提供者 时代周报 | https://cn.investing.com/news/stock-market-news/article-3122760 |
| 2 | √ | 如何利用生成式AI实现更好的就业？专家观点 / World Economic Forum | https://cn.weforum.org/stories/forum-in-focus/how-to-harness-the-power-of-generative-ai-for-better-jobs |
| 3 | √ | 生成式AI在中国：2万亿美元的经济价值 – McKinsey Greater China | https://www.mckinsey.com.cn/%E7%94%9F%E6%88%90%E5%BC%8Fai%E5%9C%A8%E4%B8%AD%E5%9B%BD%EF%BC%9A2%E4%B8%87%E4%BA%BF%E7%BE%8E%E5%85%83%E7%9A%84%E7%BB%8F%E6%B5%8E%E4%BB%B7%E5%80%BC |
| 4 | √ | 生成式AI或将推动全球GDP增长7% / Goldman Sachs | https://www.goldmansachs.com/worldwide/greater-china/insights/Generative-AI-global-GDP |
| 5 | √ | 全球经济未来情景： 2030年生产力发展 | https://reports.weforum.org/docs/WEF_Global_Economic_Futures_Productivity_in_2030_2025_CN.pdf |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 回顾2025年：就业领域有哪些最值得关注的议题？ / World Economic Forum | https://cn.weforum.org/stories/jobs-and-the-future-of-work/top-jobs-and-labour-market-stories-2025 |
| 2 | × | 生成式人工智能如何成为社会新的平衡力量 / World Economic Forum | https://cn.weforum.org/stories/emerging-technologies/generative-ai-society-equalizer |
| 3 | × | The State of AI: Global Survey 2026 / McKinsey | https://www.mckinsey.com/capabilities/quantumblack/our-insights/the-state-of-ai |
| 4 | √ | 人工智能发展对美国经济的影响 / Bank Of China | https://www.bocusa.com/zh-hans/rengongzhinengfazhanduimeiguojingjideyingxiang |
| 5 | √ | 麦肯锡眼中塑造未来工作的力量：技术、混合办公与人才转型 / World Economic Forum | https://cn.weforum.org/stories/jobs-and-the-future-of-work/future-of-work-ai-digital-technology |


## Q14（原始 7 词 → 生效 1 条）

- 原始 query: `美国 芯片出口管制 2025 英伟达 H20 AI扩散规则 中国`
- 生效 query: `美国 芯片出口管制 2025 英伟达 H20 AI扩散规则 中国`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 山东省商务厅 预警信息 美国国会发布《美国出口管制与中国：先进半导体》报告 | http://commerce.shandong.gov.cn/art/2025/10/11/art_250176_10358929.html |
| 2 | √ | 2025年美国出口管制规则之变 - 安全内参 / 决策者的网络安全知识库 | https://www.secrss.com/articles/86560 |
| 3 | √ | 清华大学战略与安全研究中心-战略青年 | https://ciss.tsinghua.edu.cn/info/wzjx_mggc/9096 |
| 4 | √ | 中国据悉劝退部分国内企业使用英伟达H20芯片 | https://hk.finance.yahoo.com/news/%E4%B8%AD%E5%9B%BD%E6%8D%AE%E6%82%89%E5%8A%9D%E9%80%80%E9%83%A8%E5%88%86%E5%9B%BD%E5%86%85%E4%BC%81%E4%B8%9A%E4%BD%BF%E7%94%A8%E8%8B%B1%E4%BC%9F%E8%BE%BEh20%E8%8A%AF%E7%89%87-050852796.html |
| 5 | √ | 美国继续优先？——评美国人工智能扩散框架和AI芯片出口管制-北京大成（上海）律师事务所 | https://shanghai.dacheng.com/Party_2/1121.html |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 山东省商务厅 预警信息 美国国会发布《美国出口管制与中国：先进半导体》报告 | http://commerce.shandong.gov.cn/art/2025/10/11/art_250176_10358929.html |
| 2 | √ | 2025年美国出口管制规则之变 - 安全内参 / 决策者的网络安全知识库 | https://www.secrss.com/articles/86560 |
| 3 | √ | 清华大学战略与安全研究中心-战略青年 | https://ciss.tsinghua.edu.cn/info/wzjx_mggc/9096 |
| 4 | √ | 中国据悉劝退部分国内企业使用英伟达H20芯片 | https://hk.finance.yahoo.com/news/%E4%B8%AD%E5%9B%BD%E6%8D%AE%E6%82%89%E5%8A%9D%E9%80%80%E9%83%A8%E5%88%86%E5%9B%BD%E5%86%85%E4%BC%81%E4%B8%9A%E4%BD%BF%E7%94%A8%E8%8B%B1%E4%BC%9F%E8%BE%BEh20%E8%8A%AF%E7%89%87-050852796.html |
| 5 | √ | 美国继续优先？——评美国人工智能扩散框架和AI芯片出口管制-北京大成（上海）律师事务所 | https://shanghai.dacheng.com/Party_2/1121.html |


## Q15（原始 7 词 → 生效 1 条）

- 原始 query: `中国 智能算力规模 2025 智算中心 东数西算 统计 EFLOPS`
- 生效 query: `中国 智能算力规模 2025 智算中心 东数西算 统计 EFLOPS`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 先进计算暨算力发展指数蓝皮书 | https://www.caict.ac.cn/kxyj/qwfb/bps/202603/P020260306392232241580.pdf |
| 2 | √ | 什么是智算规模？ - 安徽产业网-产业服务 园区载体 政策解读 | https://www.ahchanye.com/cyxt/59484.html |
| 3 | × | 算力中心铸就大模型时代基座 | https://pdf.dfcfw.com/pdf/H301_AP202305241587129530_1.pdf |
| 4 | √ | 宏观视角看算力：政策、格局、投资 / Investing.com | https://cn.investing.com/analysis/article-200498451 |
| 5 | √ | 专访中科曙光副总裁李斌：国内首个AI计算开放架构发布，国产智能计算迎来生态变革 提供者 时代周报 | https://cn.investing.com/news/stock-market-news/article-2973536 |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 先进计算暨算力发展指数蓝皮书 | https://www.caict.ac.cn/kxyj/qwfb/bps/202603/P020260306392232241580.pdf |
| 2 | √ | 什么是智算规模？ - 安徽产业网-产业服务 园区载体 政策解读 | https://www.ahchanye.com/cyxt/59484.html |
| 3 | × | 算力中心铸就大模型时代基座 | https://pdf.dfcfw.com/pdf/H301_AP202305241587129530_1.pdf |
| 4 | √ | 宏观视角看算力：政策、格局、投资 / Investing.com | https://cn.investing.com/analysis/article-200498451 |
| 5 | √ | 专访中科曙光副总裁李斌：国内首个AI计算开放架构发布，国产智能计算迎来生态变革 提供者 时代周报 | https://cn.investing.com/news/stock-market-news/article-2973536 |


## Q16（原始 9 词 → 生效 2 条）

- 原始 query: `AI大模型 瓶颈 风险 幻觉 能耗 电力短缺 监管 2025 2026`
- 生效 query: `AI大模型 瓶颈 风险 幻觉 能耗`；`电力短缺 监管 2025 2026`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | AI宏论：用AI看产业与未来 | https://podcasts.apple.com/it/podcast/podcast/id1864718206/episodes?l=en |
| 2 | √ | AI大模型行业研究报告（2026） | https://zhuanlan.zhihu.com/p/2076381451608657998 |
| 3 | √ | AI或重塑全球能源格局 | https://paper.people.com.cn/zgnyb/pc/content/202605/04/content_30155220.html |
| 4 | √ | 麻省理工科技评论-高盛发布重磅报告：电力成为AI发展的最大瓶颈，AI基础设施面临挑战 | https://www.mittrchina.com/news/detail/15336 |
| 5 | √ | AI用电的“困”与“破” | https://pdf.dfcfw.com/pdf/H3_AP202512031793176687_1.pdf?1764778685000.pdf= |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 瞭望 / AI幻觉频现 风险挑战几何 | https://www.nsfc.gov.cn/p1/3381/4121/2826/93953.html |
| 2 | √ | AI数据中心加剧电力短缺，各类电源需求大增 | https://pdf.dfcfw.com/pdf/H3_AP202603041820260041_1.pdf |
| 3 | √ | 大模型应用落地的两大瓶颈：机器欺骗与机器幻觉 - 中国指挥与控制学会 | https://www.c2.org.cn/h-nd-1630.html |
| 4 | √ | 国家能源局启动2026年电力综合监管 | https://paper.people.com.cn/zgnyb/pc/content/202604/13/content_30151091.html |
| 5 | √ | 当AI“一本正经”地胡说八道？信通院专家谈大模型幻觉之困 - 安全内参 / 决策者的网络安全知识库 | https://www.secrss.com/articles/91330 |


## Q17（原始 10 词 → 生效 2 条）

- 原始 query: `2025年 微软 谷歌 Meta 亚马逊 资本开支 AI 数据中心 capex 亿美元`
- 生效 query: `2025年 微软 谷歌 Meta 亚马逊`；`资本开支 AI 数据中心 capex 亿美元`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 光大海外：微软暂缓AI数据中心建设 如何看待关税对美股云厂商的影响？ 提供者 智通财经 | https://cn.investing.com/news/stock-market-news/article-2766697 |
| 2 | √ | 6600亿资本支出致9000亿市值蒸发！AI竞赛遭喊停 苹果被嘲无AI 为何赢过谷歌亚马逊？ | http://www.tradingkey.com/zh-hans/analysis/stocks/us-stock/261560177-magnificent-seven-stocks-google-msft-amzn-meta-aapl-apple-capex-tradingkey |
| 3 | √ | 微软为何在日本砸100亿美元？ | https://www.tradingkey.com/zh-hans/analysis/stocks/us-stock/261750365-microsoft-japan-tradingkey |
| 4 | × | Meta | https://tavily.com/knowledge/company/qEUrWqYCMNS1 |
| 5 | × | Meta | https://tavily.com/knowledge/company/x3SEp4jnYMU3 |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | × | 深入研究：博通、苹果、特斯拉、微软、Meta、亚马逊、谷歌、NVIDIA | https://www.tradingkey.com/zh-hans/learn/intermediate/stocks-strategy/deep-dives-broadcom-apple-tesla-microsoft-meta-amazon-google-nvidia-tradingkey |
| 2 | × | 一个七万亿美元的芯片机会-36氪 | https://m.36kr.com/p/3576307862502279 |
| 3 | × | 一周美股财报清单：苹果、微软、谷歌、Meta、亚马逊携手来袭 / Investing.com | https://cn.investing.com/analysis/article-200488863 |
| 4 | × | Global investment in AI infrastructure to hit US$31.6 trillion through 2050 / PwC | https://www.pwc.com/gx/en/news-room/press-releases/2026/global-investment-in-ai-infrastructure.html |
| 5 | × | Meta | https://tavily.com/knowledge/company/qEUrWqYCMNS1 |


## Q18（原始 9 词 → 生效 2 条）

- 原始 query: `中国开源大模型 开发者生态 2025 Hugging Face 下载量 Qwen DeepSeek 全球领先`
- 生效 query: `中国开源大模型 开发者生态 2025 Hugging Face`；`下载量 Qwen DeepSeek 全球领先`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | AI下半场竞争，阿里凭什么当“链主”？ 提供者 时代周报 | https://cn.investing.com/news/stock-market-news/article-2926064 |
| 2 | × | 币安悄悄押注了一家头部大模型公司 / CryptoRank.io | https://cryptorank.io/news/feed/cf2c6-2261828 |
| 3 | × | 币安悄悄押注了一家头部大模型公司 / CryptoRank.io | https://cryptorank.io/zh/news/feed/cf2c6-2261828 |
| 4 | √ | 全球AI大模型迭代提速！中国开源生态爆发 / Investing.com | https://cn.investing.com/analysis/article-200494300 |
| 5 | √ | DeepSeek只是第一枪 全球AI行业恐将被“中国模式”改变 | https://hk.finance.yahoo.com/news/deepseek%E5%8F%AA%E6%98%AF%E7%AC%AC-%E6%9E%AA-%E5%85%A8%E7%90%83ai%E8%A1%8C%E4%B8%9A%E5%B0%86%E8%A2%AB-%E4%B8%AD%E5%9B%BD%E6%A8%A1%E5%BC%8F-%E6%94%B9%E5%8F%98-185201571.html |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | HuggingFace上的热门开源模型，一半都来自中国了-品玩 | https://www.pingwest.com/a/302992 |
| 2 | √ | 当封锁成了广告：阿里Qwen，和它登顶全球的30亿次下载 - 知乎 | https://zhuanlan.zhihu.com/p/2072734162679869786 |
| 3 | √ | State of Open Source on Hugging Face: Spring 2026 | https://huggingface.co/blog/huggingface/state-of-os-hf-spring-2026 |
| 4 | √ | 首超美國！陸AI開源模型17%下載量全球登頂 全球技術競爭升級 | https://hk.finance.yahoo.com/news/%E9%A6%96%E8%B6%85%E7%BE%8E%E5%9C%8B-%E9%99%B8ai%E9%96%8B%E6%BA%90%E6%A8%A1%E5%9E%8B17-%E4%B8%8B%E8%BC%89%E9%87%8F%E5%85%A8%E7%90%83%E7%99%BB%E9%A0%82-%E5%85%A8%E7%90%83%E6%8A%80%E8%A1%93%E7%AB%B6%E7%88%AD%E5%8D%87%E7%B4%9A-203006504.html |
| 5 | √ | AI下半场竞争，阿里凭什么当“链主”？ 提供者 时代周报 | https://cn.investing.com/news/stock-market-news/article-2926064 |


## Q19（原始 10 词 → 生效 2 条）

- 原始 query: `数据中心 绿电 可再生能源 中国 2025 2026 电力供给 AI 算力 可持续`
- 生效 query: `数据中心 绿电 可再生能源 中国 2025`；`2026 电力供给 AI 算力 可持续`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 算电协同：AI时代的绿电消纳与算力布局变革 | https://pdf.dfcfw.com/pdf/H3_AP202607191827105799_1.pdf?1784469750000.pdf= |
| 2 | √ | AI时代，谁能让绿电跟上算力？/  《绿色云端2026》 - 绿色和平 | https://www.greenpeace.org.cn/2026/09/17/ai-green-cloud |
| 3 | √ | 数据中心绿色低碳发展专项行动计划 | https://www.ndrc.gov.cn/xwdt/tzgg/202407/P020240723625616053849.pdf |
| 4 | √ | 绿色算力发展研究报告 | https://www.caict.ac.cn/english/research/whitepapers/202509/P020250903609386521052.pdf |
| 5 | √ | 中国银河证券：算电协同纳入新基建工程 IDC算力景气度提升 提供者 智通财经 | https://cn.investing.com/news/stock-market-news/article-3271853 |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 数据中心绿色低碳发展专项行动计划 | https://www.ndrc.gov.cn/xwdt/tzgg/202407/P020240723625616053849.pdf |
| 2 | √ | AI大规模落地，电力如何跟上？WAIC 2026这场论坛给出了答案 | https://zhuanlan.zhihu.com/p/2062957568952103461 |
| 3 | √ | 中国绿色算力发展研究报告 | https://www.caict.ac.cn/kxyj/qwfb/ztbg/202407/P020240711551514828756.pdf |
| 4 | √ | AI 时代“能源+算力”新业态 - 长城证券 | http://www.cgws.com/cczq/ggdt/ccyj/202406/P020240607310105376201.pdf |
| 5 | √ | 解读：中国如何应对数据中心能源增长的需求 - Carbon Brief | https://www.carbonbrief.org/translations-explainer-how-china-is-managing-the-rising-energy-demand-from-data-centres |


## Q20（原始 10 词 → 生效 2 条）

- 原始 query: `AI监管 处罚 红线 2025 2026 具身智能 风险 幻觉事则 安全事件 量化`
- 生效 query: `AI监管 处罚 红线 2025 2026`；`具身智能 风险 幻觉事则 安全事件 量化`

**规则前（串行 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | 睿扬律师事务所-当机器人开始“在场”：具身智能规模商用的法律规则思辨 | https://www.ruiyanglawyer.com/zh/RuiyangResearch/be9b74c4-06a8-43e8-ce78-08defdca080e |
| 2 | √ | 汉坤具身智能数据合规与治理系列（四）：AI治理 | https://www.hankunlaw.com/portal/article/index/cid/8/id/17093.html |
| 3 | √ | 2026 年国际人工智能安全报告 | https://internationalaisafetyreport.org/sites/default/files/2026-02/international-ai-safety-report-2026-zh.pdf |
| 4 | √ | 北京德和衡律师事务所 | https://www.deheheng.com/dongtai/news/36000.html |
| 5 | × | 人工智能产业发展研究报告 | https://www.caict.ac.cn/kxyj/qwfb/bps/202602/P020260202487301304903.pdf |

**规则后（轮转合并 top-5）**

| # | 相关 | 标题 | URL |
|---|---|---|---|
| 1 | √ | AI安全合规2026：我梳理的企业必须跨过的10道红线 | https://zhuanlan.zhihu.com/p/2082910358205886539 |
| 2 | √ | 具身智能系统安全风险及应对建议 - 安全内参 / 决策者的网络安全知识库 | https://www.secrss.com/articles/89228 |
| 3 | √ | 2026 清朗整治 AI 乱象：未做大模型备案/登记，企业将面临哪些处罚-腾讯云开发者社区-腾讯云 | https://cloud.tencent.com/developer/article/2702866 |
| 4 | √ | Safety in Embodied AI: A Survey of Risks, Attacks, and Defenses | https://www.alphaxiv.org/zh/abs/2605.02900 |
| 5 | √ | AI Regulations 2026: US, EU & China Laws and Deadlines | https://www.questa-ai.com/privacy-cafe/ai-regulation-in-2026-is-breaking-apart-globally |
