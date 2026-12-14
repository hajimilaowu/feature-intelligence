# 第一阶段交付：Git 接入、Feature 管理与项目功能地图

日期：2026-12-14 · 分支：`feat/phase-1-git-feature-map`

## 1. 交付内容

| 能力 | 说明 | 代码位置 |
| --- | --- | --- |
| Git 仓库接入 | 注册本地路径或可克隆地址（远程仓库克隆到工作目录后只读扫描），增量、幂等扫描 | `server/.../git` |
| 分支识别 | 主干 / 集成 / 功能 / 发布 / 其他；集成分支按仓库配置（默认 `develop`）；从 `feature/FT-123-说明` 提取 Feature 编号 | `BranchClassifier` |
| 分支隔离 | 计算每个分支上"还没进入任何共享分支"的独有提交；个人分支阶段 = PERSONAL，共享分支 = SHARED。个人分支上的提交不会改变模块负责人 | `GitScanner`、`GitQueries` |
| Feature 管理 | 新建、修改（乐观锁 If-Match）、确认、关联分支 / 模块 / 依赖、版本基线；从分支名自动发现草稿 Feature，人工新建同编号时直接收编 | `server/.../feature` |
| 自动关联 | 分支独有提交涉及的模块自动关联到 Feature（带证据）；被人工否认的关联不会在下次扫描时复活 | `FeatureService.autoLink` |
| 负责人推断 | 维护人、贡献者、CODEOWNERS、最近修改人、主要评审人分开展示；得分 = 0.35·CODEOWNERS + 0.45·贡献（行数取对数、180 天半衰期）+ 0.20·评审；每条都带证据，可确认、可否认，人工结论不会被覆盖 | `server/.../ownership` |
| 分支上下文 API | `GET /api/v1/context/branch?project=&repository=&branch=` 返回分支所属 Feature、阶段和详情，供第二阶段 AI Harness 在会话开始时注入 | `BranchContextService` |
| 项目功能地图 API | `GET /api/v1/projects/{key}/map` 按业务域聚合 Feature、模块与负责人 | `server/.../featuremap` |
| 前端三个页面 | 项目功能地图、我的 Feature、变更通知中心（第三阶段前为说明页，展示当前集成分支和通知状态） | `web/` |
| 演示数据 | 虚构的金融交易系统：3 个仓库、11 个虚构人员、10 个 Feature、跨仓库 Feature（FT-001）、已合并分支（FT-003）、仅靠分支名发现的 Feature（FT-009）、模块交接中 CODEOWNERS 过期（limit 模块） | `server/.../demo` |
| 交付工程 | Dockerfile、docker-compose、GitHub Actions CI、本地运行脚本 | 仓库根目录 |

全部数据都是程序生成的模拟数据，没有使用任何真实企业代码、金融数据或业务资料。

## 2. 验证结果

| 项目 | 命令 | 结果 |
| --- | --- | --- |
| 后端构建 + 测试 | `cd server && mvn -B verify` | 54 个测试全部通过，BUILD SUCCESS |
| 模块边界 | `ModularityTest`（Spring Modulith `verify()`） | 通过 |
| 前端类型检查 + 测试 | `cd web && npm test && npm run build` | 9 个测试通过，生产构建成功 |
| 运行验证 | 本地 PostgreSQL 16 + `java -jar … --spring.profiles.active=demo` | 健康检查 UP；启动 3 秒内生成演示项目（10 个 Feature）；地图、分支上下文、404 问题详情均符合预期 |
| 真实界面联调 | `FI_SMOKE_URL=http://localhost:8080 npm run smoke` | 用真实接口渲染三个页面并完成点击、选人、切换，通过 |
| 否认后重算 | 否认 limit 模块推断的维护人后重新扫描 | 下一位候选人顶上，被否认的人保留在"已否认"中 |
| 运行镜像 | 用打好的 jar 构建运行层镜像并以非 root 用户启动 | 健康检查 UP，演示项目生成成功 |

测试覆盖：分支分类、CODEOWNERS 匹配、模块识别、Git 扫描（独有提交、评审人、增量）、负责人打分、扫描幂等、Feature 自动发现与收编、合并后进入共享阶段、删除分支、人工结论不被覆盖、个人分支不影响负责人、HTTP 接口（创建 / 冲突 / 校验 / 404）、前端组件交互。集成测试使用内嵌 PostgreSQL（zonky），不依赖 Docker。

### 未能在本环境完成的验证

- **浏览器截图检查**：开发环境不允许下载浏览器，云端浏览器也不能访问本机地址，所以没有做真实浏览器里的截图检查。替代做法是用 jsdom 渲染真实前端并连接运行中的服务端（上表"真实界面联调"）。建议你本地运行后打开 http://localhost:8080 看一眼。
- **完整 Docker 构建**：Docker Hub 对本环境限流（429），`node` 和 `maven` 基础镜像拉不下来；运行层镜像已单独验证。CI 和你的本地环境不受这个限制。

## 3. 如何运行

```bash
# 方式一：Docker（推荐，自带 PostgreSQL）
docker compose up --build
# 打开 http://localhost:8080

# 方式二：本地
./scripts/dev.sh --create-db   # 需要本机 PostgreSQL 16、Java 21、Node 22
```

## 4. 已知限制

- 没有登录，"我的 Feature"通过选择人员模拟；第四阶段接入 OIDC。
- 同一个人多个邮箱目前按邮箱各算一人，后续支持人工合并身份。
- 已删除且从未合并的分支，其提交在下次扫描后会被当作共享历史计入负责人推断；第二阶段按可达性精确判断。
- 业务域需要人工维护，Feature 的业务域暂不自动推断。
- 扫描通过 API 或启动时触发，还没有定时任务和 Webhook（第三阶段）。

## 5. 下一阶段（第二阶段：AI Harness 自动接入）

1. Claude Code `SessionStart` hook 调用分支上下文 API，自动注入当前 Feature、依赖和负责人。
2. Codex / OpenCode 的同类接入；Pi 先核实接口再定方案。
3. 记录 HarnessSession 与开发事件（只存摘要和引用，不存原始对话）。
4. "我的 Feature"页面展示最近的 AI 会话和待确认的推断。
