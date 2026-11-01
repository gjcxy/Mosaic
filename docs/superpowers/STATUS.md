# 记忆模块 v2 实施状态

- 更新时间：2026-11-01
- 设计稿：`docs/superpowers/specs/2026-10-18-memory-architecture-design.md`
- 计划目录：`docs/superpowers/plans/`

## 已完成

- [x] **Stage 1：`memory.api` 契约 / DTO + `LlmProvider` 接缝** —— 提交 `67c586b`；12 个定向用例
- [x] **Stage 2：工作记忆分区存储 + 确定性合并 + `ResumeView` + 实体** —— 提交 `ad288f4`；60 个定向用例
- [x] **Stage 3：短期记忆（`SessionState`、20 条原文窗口、滚动摘要并存、overflow 重试）** —— 提交 `6fc3b93`；30 个定向 + 2 个上下文回归
- [x] **Stage 4：晋升（候选提取、8 条准入规则含偏好、六类演示场景）** —— 提交 `9aca996`、`f9a7731`、`3d84ce0`、`ddfc01e`、`0efb9cb`；41 个定向 + 2 个上下文回归
- [x] **Stage 5：长期记忆（`memory_record` 单表、`user_preference` 非向量表、冲突裁决、审计、删除、召回、保留期清理）** —— 提交 `8aa10a3`…`db5828e`、`9caa271`，计划 `384387b`；89 个定向 + 2 个上下文回归
- [x] **Stage 6：上下文装配与 Agent 接线（固定段顺序、偏好固定注入、记忆栅栏每次重装配、Planner 工作记忆分区、done 守卫接线、旧键只读迁移）** —— 提交 `ca14d51`…`d60a733`，计划 `c52282d`；78 个定向/上下文回归 + 29 个存储回归

## 未完成

- [ ] **Stage 7：调试 REST、演示接口与测试** —— `GET /api/memory/...`、`POST /api/memory/demo/{merge,promotion,conflict}`、管理删除与审计查询；默认关闭。
- [ ] **旧类清理** —— `ConsolidatingChatMemory` / `RedisChatMemoryRepository` / `ResearchMemoryService` / `ResearchMemoryStore` 只读兼容一个版本后删除；`application.yaml` 旧 `long-term.top-k` 一并清理。
- [ ] **偏好写入的 `userId` 归属** —— 当前 `PreferenceService.apply` 仍按 `default-owner` / `originConversationId` 解析；读取已支持 `userId`，写入留 Stage 7 与偏好抽取一起切换。
- [ ] **`docs/index.html` 分析页** —— 工作区未跟踪文件，待用户定夺是否入库（不属于记忆模块 Stage 6 提交）。

## 下次入口

先拆 **Stage 7** 详细计划（同 `docs/superpowers/plans/` 格式），再按 subagent-driven 执行；每次 commit 需用户确认。

## 验证基线

```bash
# 编译
mvn -q -DskipTests compile

# Stage 6 定向 + 旧类 + 上下文回归（78）
mvn -q -Dtest=ContextContractJsonTest,ContextPropertiesTest,DefaultContextAssemblerTest,MemoryContextRendererTest,LegacyCheckpointBridgeTest,LegacySessionMigratorTest,LongTermMemoryStoreLegacyMigrationTest,DefaultTaskMemoryCoordinatorTest,WSSessionMemoryIdentityTest,ReActBaseAgentMemoryTest,PlannerMemoryWiringTest,PlannerNodeTest,PlannerParallelExecutionTest,ConsolidatingChatMemoryTest,ResearchMemoryServiceTest,MigrationCheckTest test

# Stage 5 存储回归（29）
mvn -q -Dtest=LongTermMemoryStoreWriteTest,LongTermMemoryStoreReadTest,LongTermMemoryStoreCleanupTest,PreferenceStoreTest test
```
