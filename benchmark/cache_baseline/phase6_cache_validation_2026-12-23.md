# Phase 6 本地缓存冒烟验证记录（2026-12-23）

> 环境：`XTFCG_CACHE_ENABLED=true` 启动应用（`application.yaml` 默认仍为 `enabled: false`），Redis db=2 / ES :9201 / pgvector :5433 在线。
> 日志：`benchmark/cache_baseline/app_phase6.log`

## 1. RAG 检索缓存（/knowledge/search）

测试 query：`2026 年全球 AI 芯片市场规模预计接近多少亿美元？`，topK=3

| 调用 | 耗时 | HTTP | 响应大小 | 命中 |
|---|---:|---:|---:|---|
| 第 1 次（miss） | 0.311s | 200 | 4569 bytes | 3 条结果 |
| 第 2 次（hit） | 0.0064s | 200 | 4569 bytes | 响应完全相同 |

第二次命中缓存后耗时下降约 48 倍；无新增向量通道/ES 查询（缓存直接返回）。

**空结果不缓存**：query `AI芯片供给瓶颈和国产化进展` 两次调用均为 miss（响应 `[]`），只有 Embedding 被缓存。

## 2. Redis 键与 TTL

| Key | TTL | 说明 |
|---|---:|---|
| `CACHE:RAG:v1:...` | 86384s（约 24h） | RAG 检索结果缓存 |
| `CACHE:EMB:v1:...`（2 条） | ~604785s（约 7d） | Embedding 内容缓存 |
| `CACHE:KB:VERSION` | -1（持久） | 知识库缓存版本；启动时内置文档标签回填触发递增，当前值 29 |

## 3. 缓存指标（Actuator）

- `cache.gets`：`domain=rag`: hit=1 / miss=3（包含 2 次空结果 miss + 1 次首次 miss）；`domain=embedding`: hit=1 / miss=2
- `cache.get.latency`：4 次读取总计 2.9ms，最大 1.24ms
- 键前缀 `CACHE:` 与 `MEM:*` 隔离，未影响记忆键

## 4. /knowledge/benchmark 缓存旁路

连续调用 `/knowledge/benchmark?strategy=hybrid` 两次（同一 query）：

- 调用前后 `cache.gets` 计数均为 **7.0**，Redis `CACHE:*` 键集合无变化
- 证明 `CacheBypass` 生效：评测与延迟数据不受缓存影响

## 5. 结论

- 缓存开启：首次 miss 计算并写入，二次 hit 直接返回，TTL 与指标正常，Redis 故障 fail-open（单测覆盖）
- 默认保持 `xtfcg.cache.enabled=false`；需要灰度时用 `XTFCG_CACHE_ENABLED=true` 开启，`enabled=false` 一键回退
- 应用已在验证后停止
