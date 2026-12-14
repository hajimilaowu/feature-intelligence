# 开源组件调研：复用什么，自己做什么

> 调研日期：2026-12-14。结论用于第一版（MVP）选型，后续阶段会按需复核。

## 1. 结论速览

| 能力 | 结论 | 选用 / 参考 | 说明 |
| --- | --- | --- | --- |
| 读取 Git 仓库（分支、提交、Diff、可达性） | **直接复用** | Eclipse JGit 7（JGit 8 需要 Java 25，第一版固定在 Java 21） | 纯 Java、EPL 许可、维护活跃，支持 `RevWalk`、`DiffFormatter`、`markUninteresting`，满足分支隔离判断 |
| 应用框架 / 模块化单体 | **直接复用** | Spring Boot 4.2 + Spring Modulith 2.2 | Modulith 能在测试里校验模块边界，并提供事务内事件发布登记（outbox），作为第一版的统一事件总线 |
| 关系数据 / 依赖图谱存储 | **直接复用** | PostgreSQL 16+ | 依赖图用邻接表 + 递归 CTE；RAG 阶段加 pgvector。暂不引入 Neo4j，降低私有化部署成本 |
| 数据库迁移 | **直接复用** | Flyway | 版本化 SQL，适合私有化升级 |
| 测试数据库 | **直接复用** | zonky embedded-postgres | 测试使用真实 PostgreSQL 二进制，不依赖 Docker |
| CODEOWNERS 解析 | **自己实现（小）** | GitHub / GitLab 文档语义 | 规则简单（后匹配优先、类 gitignore 模式），自研比引入依赖更可控 |
| 负责人推断 | **自己实现（核心）** | 参考 CodeScene 的知识分布、Backstage 的 owner 模型 | 综合 CODEOWNERS、贡献量、时间衰减、Review 记录和人工确认，必须给出证据 |
| Feature 模型、版本基线、分支生命周期 | **自己实现（核心）** | — | 产品差异化所在 |
| Java 代码依赖分析（第三阶段） | **复用 + 自研组合** | JavaParser（含 Symbol Solver）；多语言时用 tree-sitter；ArchUnit / jQAssistant 作参考 | jQAssistant 依赖 Neo4j，较重，借鉴思路不直接集成 |
| 变更影响分析（第三阶段） | **自己实现（核心）** | 结构化依赖 + RAG + LLM 判断 | 通知必须附 Commit、Diff、方法、契约、规则等证据 |
| MCP Server（第二阶段） | **直接复用** | MCP 官方 Java SDK / Spring AI MCP Server | Harness 通过 MCP 读取 Feature 上下文 |
| LLM 接入（第二、三阶段） | **直接复用** | Spring AI | 屏蔽模型供应商差异，支持私有化部署的本地模型 |
| Git 平台 Webhook（第三阶段） | **自己实现（薄）** | GitHub / GitLab / Gitea Webhook | 只需解析 PR/MR 合并和推送事件，自研适配层更轻 |
| 前端 | **直接复用** | React + Vite + TypeScript；图谱阶段加 React Flow (xyflow) | 生态成熟，后续依赖图可视化成本低 |

## 2. AI Harness 原生扩展能力（第二阶段的基础）

| Harness | 可用机制 | 我们怎么用 |
| --- | --- | --- |
| Claude Code | Hooks：`SessionStart`（可返回 `additionalContext` 注入上下文）、`UserPromptSubmit`、`PostToolUse`、`Stop`、`SessionEnd`、`CwdChanged`、`FileChanged` 等；配置在 `.claude/settings.json` 或插件 `hooks/hooks.json`；支持 MCP | 会话开始时按当前分支注入 Feature 上下文；工具调用后记录文件变化；会话结束生成结构化摘要 |
| OpenAI Codex CLI | Hooks：`SessionStart`、`SessionEnd`、`PreToolUse`、`PostToolUse`、`UserPromptSubmit`、`Stop` 等；配置在 `~/.codex/hooks.json` 或项目 `.codex/hooks.json`（需信任）；支持 MCP | 同上，事件统一转换成 Harness 事件协议 |
| OpenCode | 插件（JS/TS 事件订阅）+ MCP | 第二阶段后半段接入，先验证事件覆盖面 |
| Pi | 扩展机制 + CLI | 第四阶段接入，接入前需再次核实其扩展 API |

共同点：都能在会话开始拿到 `session_id`、`cwd`，工具调用事件里有文件路径。因此统一的 **Harness Adapter** 只需做三件事：识别仓库与分支 → 匹配 Feature → 双向同步上下文与事件。

## 3. 参考但不集成的产品

- **Backstage**：服务目录与 owner 模型成熟，但需要团队手动维护 `catalog-info.yaml`，与"自动获取"的原则相反。后续可支持导入其 owner 信息作为一个证据来源。
- **Sourcegraph / OpenGrok**：代码搜索能力强，但不理解 Feature 和业务规则；部署重。
- **CodeScene**：行为代码分析（热点、知识分布）对负责人推断很有启发；商业产品，不集成。
- **claude-mem 一类的会话记忆插件**：证明了用 Hooks 自动捕获 AI 会话可行；我们的差异是按 Feature 结构化保存，不保存原始聊天全文。

## 4. 不引入的东西（及原因）

- **图数据库（Neo4j 等）**：第一版的依赖规模（百人团队、数十个仓库）用 PostgreSQL 足够，少一个组件就少一份运维成本。
- **消息中间件（Kafka 等）**：模块化单体内用 Spring Modulith 事件 + outbox 足够，等出现跨进程需求再拆。
- **微服务拆分**：见 ADR-0001。

## 参考资料

- Claude Code Hooks 文档：https://code.claude.com/docs/en/hooks
- Codex Hooks 文档：https://developers.openai.com/codex/hooks
- jQAssistant：https://github.com/jqassistant
