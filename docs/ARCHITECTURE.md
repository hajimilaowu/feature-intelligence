# 技术架构

版本：v0.3 · 日期：2026-12-14

## 1. 总体形态：模块化单体

```
                ┌─────────────────────── Feature Intelligence (单个 Spring Boot 应用) ───────────────────────┐
  Web UI ──REST─┤  featuremap   feature   ownership   git   people   project   │ harness  context* impact    │
  CLI*   ──REST─┤        ▲         ▲          ▲         ▲      ▲                │ security knowledge         │
  MCP*   ───────┤        └─────────┴──── Spring Modulith 应用事件（outbox）─────┘ testintel                  │
  Webhook  ─────┤                                                                                            │
                └──────────────────────────────────────────┬──────────────────────────────────────────────────┘
                                                           │ JDBC / Flyway
                                                      PostgreSQL
                         * = 后续阶段
```

- **一个进程、一个数据库**，模块之间只通过公开的 Service 接口和应用事件交互；`ApplicationModules.verify()` 测试保证边界不被破坏。
- 需要拆分时（例如影响分析计算量变大），按模块整体拆出，事件 outbox 天然可以换成消息队列。

## 2. 技术栈

| 层 | 选型 | 理由 |
| --- | --- | --- |
| 语言 / 运行时 | Java 21 | 团队熟悉，长期支持版本 |
| 框架 | Spring Boot 4.2、Spring Modulith 2.2 | 成熟、维护活跃；模块边界可校验 |
| Git | Eclipse JGit 7（JGit 8 需要 Java 25，第一版固定在 Java 21） | 纯 Java，无需本机 git |
| 持久化 | PostgreSQL 16+、Spring JDBC（JdbcClient，SQL 显式可控）、Flyway | 私有化部署友好 |
| 前端 | React 19、Vite、TypeScript | 轻量、构建快 |
| 测试 | JUnit 5、AssertJ、embedded-postgres、Vitest | 真实数据库，不依赖 Docker |
| 交付 | 可执行 JAR / Docker 镜像 / docker compose | 一条命令启动 |

## 3. 模块划分

| 模块（Java 包） | 职责 | 阶段 |
| --- | --- | --- |
| `project` | 项目、业务域 | 1 |
| `people` | 人员与 Git 身份合并（同一人多个邮箱） | 1 |
| `git` | 仓库接入、扫描（分支、提交、文件变化、模块、CODEOWNERS）、分支分类 | 1 |
| `feature` | Feature 生命周期、分支自动关联、模块自动关联、版本基线、依赖声明 | 1 |
| `ownership` | 负责人推断（打分 + 证据）与人工确认 | 1 |
| `featuremap` | 项目功能地图视图模型（只读聚合） | 1 |
| `demo` | 生成模拟金融交易仓库和演示数据（仅 `demo` profile） | 1 |
| `harness` | Harness Adapter 层：统一事件协议、Claude Code / Codex / OpenCode / Pi 适配（会话与开发事件、上下文注入、本机脚本 `integrations/fi-hook.py`；OpenCode、Pi 通过脚本生成的插件接入） | 2 ✓、4 ✓ |
| `context` | Feature 上下文组装（供 MCP、Hooks 使用） | 2 |
| `impact` | 集成分支合入检测、去重、回滚识别、影响分析、通知状态机、CI 状态、Git / CI Webhook（已实现，见 `docs/PHASE-3.md`） | 3 ✓ |
| `security` | Hook 与 Webhook 的 API 令牌（只存哈希）、管理员令牌接口、GitHub webhook HMAC 签名校验、人员登录（OIDC，按邮箱对应到人） | 3 ✓、4 ✓ |
| `knowledge` | 负责人、最近修改、依赖关系查找（规则匹配问题类型和对象，回答附依据） | 4 ✓ |
| `testintel` | 测试影响分析：按"本次修改、同名、共同修改历史、同模块、依赖 Feature"打分，生成 Maven 命令 | 4 ✓ |

## 4. 关键设计

### 4.1 数据来源与确认状态

所有"推断出来"的关系表都带：`source`（GIT / CODEOWNERS / COMMIT_HISTORY / REVIEW_TRAILER / MANUAL / BRANCH_NAME …）、`confirmation_status`（INFERRED / CONFIRMED / REJECTED）、`created_at`、`updated_at`、`version`（乐观锁）。重新推断时：**已确认或已驳回的记录不被覆盖**。

### 4.2 Git 扫描（幂等）

1. 打开仓库（本地路径；远程地址先克隆到工作目录，之后 `fetch`）。
2. 同步分支：新增、更新 HEAD、标记已删除分支。
3. 自集成分支和各分支 HEAD 遍历提交，按 `(repository_id, sha)` 去重入库；记录每个提交改动的文件、增删行数及所属模块。
4. 解析 `CODEOWNERS`（`.github/`、根目录、`docs/` 三个位置，后匹配优先）。
5. 发布 `RepositoryScanned` 事件 → `feature` 模块做分支关联、`ownership` 模块重新推断。

### 4.3 分支分类与 Feature 匹配

- 主干：`main`、`master`；集成分支：仓库配置（默认 `develop`）；发布：`release/*`。
- Feature 分支：`feature|feat|bugfix|hotfix/<KEY>-<描述>`，`KEY` 形如 `FT-002`，正则可配置。
- **"Feature 专属提交"** = 从 Feature 分支 HEAD 可达、但从任何集成分支和主干都不可达的提交（JGit `markUninteresting`）。只有这些提交用于自动关联模块，这也是第三阶段"个人阶段 vs 共享阶段"判定的基础。

### 4.4 负责人推断（第一版算法）

对每个模块、每个人计算：

```
score = 0.35 × codeowners      (该人被 CODEOWNERS 指定为该模块路径的 owner → 1，否则 0)
      + 0.45 × contribution    (改动行数取 log 后按半衰期 180 天衰减，再按模块内最大值归一化)
      + 0.20 × review          (提交说明中 Reviewed-by 记录，按同样方式归一化)
```

- 每个分项都保留证据（规则行号、提交数、最近提交时间、审核次数）。
- 角色拆分：`MAINTAINER`（分数最高者）、`CODEOWNER`、`RECENT_MODIFIER`（最近一次提交者）、`REVIEWER`。
- 人工确认的维护者优先；被驳回的人不再作为该模块的推断维护者。
- Feature 负责人：人工指定优先；否则取 Feature 分支专属提交最多的作者。

### 4.5 第二、三阶段的接入点

- `GET /api/v1/context/branch?repository=…&branch=…`：Harness 识别当前 Feature 的入口。
- `RepositoryScanned` 事件：扫描（定时、手动或 Webhook 触发）记录集成分支新增的提交，`ImpactService` 监听后做影响分析（已在第三阶段实现）。

### 4.6 第四阶段：登录、查找、测试影响

- **两套鉴权并存**：人通过 OIDC 登录（Spring Security oauth2-client，会话 + CSRF），网页接口未登录返回 401；机器接口（hook、webhook、令牌管理）走第三阶段的 API 令牌过滤器，或 GitHub 的 HMAC 签名，不受登录影响。登录人按 OIDC 邮箱对应到 `people` 里的人，改通知时以这个人记录。
- **只读取 Git，不另建索引**：`git.GitReader` 按需从参考分支读文件列表和某个路径的提交历史（按仓库 HEAD 缓存文件列表）。`knowledge` 和 `testintel` 都用它，不新增表。
- **结果都带依据**：查找的每个负责人附角色和提交次数，测试建议的每一项附原因和分数，方便人判断要不要相信。

## 5. 部署

- 开发：`./scripts/dev.sh`（本机 PostgreSQL）或 `docker compose up`。
- 生产：`docker compose`（配置写在 `.env`，样例 `.env.example`）或 JAR + 外部 PostgreSQL；只需对代码仓库的只读访问。步骤见 [DEPLOY.md](DEPLOY.md)。

## 6. 测试策略

| 层次 | 内容 |
| --- | --- |
| 单元 | 分支分类、Feature Key 提取、CODEOWNERS 匹配、负责人打分、查找问题解析、测试文件识别 |
| 集成（真实 PostgreSQL + 真实 Git 仓库） | 扫描幂等、分支隔离（专属提交判定）、Feature 自动发现、负责人推断与确认不被覆盖 |
| API | REST 端到端：演示数据初始化 → 地图 → Feature 操作 → 通知 → 查找 → 测试建议；登录（mock-oauth2-server 模拟身份系统） |
| 架构 | Spring Modulith 模块边界校验 |
| 前端 | TypeScript 类型检查、Vitest 单测、生产构建 |
