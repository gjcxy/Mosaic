# 报告契约 canary

用最小 LLM 调用验证报告硬契约是否仍被模型遵守，避免每次改动都靠 7~30 分钟整跑发现新问题。

## 安全默认：不调用 LLM

```bash
# 默认 dry-run：只加载 fixtures、渲染真实提示词、校验占位符，不发网络请求
python benchmark/contract_canary/run_contract_canary.py

# 列出用例
python benchmark/contract_canary/run_contract_canary.py --list
```

只有显式加 `--live` 才会调用 DashScope 模型（消耗额度，执行前请确认）：

```bash
# 单个用例
python benchmark/contract_canary/run_contract_canary.py --live --fixture evidence-single-source

# 全部用例，保存原始输出
python benchmark/contract_canary/run_contract_canary.py --live --out benchmark/contract_canary/out
```

依赖环境变量 `DASH_SCOPE_API_KEY`；模型由 fixture 的 `model` 指定（默认 `qwen4-max`）。

## 用例

| Fixture | 验证点 |
|---|---|
| `outline-conflict` | 任务给出 6 章骨架（缺研究背景/核心结论）时，大纲仍补齐必需章节 |
| `evidence-single-source` | 单一来源证据不得标「强」，必须有独立「证据强度」列 |
| `revision-must-keep` | `REVISION_ITEMS` 要求保留证据强度列时，返修片段不得删列 |
| `source-links` | 要求来源链接时输出可点击 URL |
| `table-render` | HTML 表格有表头 |

fixture 的 `system_file` 指向真实提示词文件，运行器会把 `{{REPORT_CONTRACT}}` / `{{REPORT_SECTION_CONTRACT}}` 渲染为 `fixtures/_contract.json` 中的契约块，避免在 fixture 里重复维护完整提示词。

> `_contract.json` 是 `ReportContract` 的镜像；修改契约时需同步更新。生产提示词注入本身由 Java 侧 `PromptManagementContractTest` 覆盖。

## 断言

- `contains` / `not_contains` / `regex`
- `table_has_column`
- `table_no_strong_single_source`
- `body_claim_consistency`
- `has_http`
- `table_headers`

纯函数在 `contract_rules.py`，与 `benchmark/analyze_langfuse_run.py` 的「契约记分卡」共用。

## 单测（不调用 LLM）

```bash
python benchmark/contract_canary/test_contract_canary.py
```

覆盖：证据强/弱判定、必需章节别名、正文强信源一致性、记分卡、fixture 渲染与断言。

## 模型切换清单

切换 plan-model / main-agent 模型前：

1. `--dry-run` 确认 fixtures 与提示词占位符正常；
2. `--live` 跑全部 canary（确认额度后）；
3. 检查流式首个事件、`finish_reason`、JSON 输出；
4. 检查 max_tokens（16k）与截断；
5. 检查 403/401 是否快速失败并降级；
6. 记录结果与模型名，再决定是否整跑真实任务。
