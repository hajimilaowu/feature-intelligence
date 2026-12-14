# 第三阶段交付：合入集成分支后的影响分析与变更通知

日期：2026-12-14 · 分支：`feat/phase-3-impact-notifications`

## 1. 交付内容

有人把代码合入集成分支（默认 `develop`）后，平台自动判断哪些人会受影响，只通知这些人，并让他们在"变更通知中心"里处理。
个人分支上的提交、实验、反复修改都不会通知任何人。

| 能力 | 说明 | 代码位置 |
| --- | --- | --- |
| 合入识别 | 每次扫描时，对比集成分支上次和这次的 HEAD，沿 first-parent 找出新进来的提交（合并提交、squash、直接提交都算一条变更）。第一次扫描只记录基线，不产生通知。来源分支从合并信息里解析（`Merge branch 'x'`、`Merge pull request #n from x`），或按"哪个功能分支的 HEAD 就是合并的第二个父提交"推断 | `GitScanner.integrationCommits`、`ScanService.persistIntegrationChanges` |
| Feature 识别 | 先看来源分支名，再看提交标题里的 Feature 编号（如 `[FT-008]`），只认项目里已有的 Feature | 同上、`ImpactService` |
| 影响分析 | 对每条变更找出受影响的人，原因可以叠加，每人每条变更只收一条通知：① 被改 Feature 的负责人 ② 依赖被改 Feature 的负责人 ③ 用到被改模块的其他 Feature 的负责人 ④ 被改模块的维护人（已确认的优先，被否认的不算）⑤ 还没合入、也改了同一模块的个人分支的作者。**变更作者本人不会收到**。已完成、已归档的 Feature 不参与 | `ImpactService.recipients` |
| 证据 | 每个原因带上：相关 Feature、模块、涉及文件（最多 5 个）、分支名、这条关系是"已确认"还是"系统推断" | `ImpactReason` |
| 去重 | 按"规范化 diff 的 SHA-256"给每条变更算指纹。同一仓库里内容相同、还在生效的变更（例如同一修复 cherry-pick 到 release）只记一次"重复合入"，不再通知 | `GitScanner.fingerprint`、`ImpactService.analyse` |
| Revert 重评估 | 识别 `This reverts commit <sha>`。原变更标为"已回滚"；还没处理的通知由系统自动关闭并写明原因；已经处理过的人会收到一条"你处理过的变更被回滚"的新通知（附上他当时的处理说明），提醒检查是否也要撤回跟进的改动；已忽略的不打扰。被回滚的那次合入的作者会收到"你的合入被回滚"（回滚的人就是作者本人时不发）。回滚之后再次合入同样的内容，按新变更重新分析 | `ImpactService.handleRevert` |
| 通知状态 | 待处理 → 处理中 → 已解决 / 已忽略（忽略必须填原因），已解决和已忽略可以重新打开。并发修改用版本号（`If-Match`）保护，每一步都有记录（谁、何时、从什么到什么、说明；系统操作记为"系统"） | `NotificationService`、`NotificationStatus` |
| CI 状态 | 按（仓库、提交、检查名）记录，后到的覆盖先到的。汇总规则：有失败就是失败，有运行中或未知就是运行中，全部通过才是通过。在通知和变更列表上显示 | `CiStatusService`、`CiState` |
| Webhook | `POST /api/v1/webhooks/git`：接收 GitHub / GitLab 的 push 事件或通用格式，按仓库地址匹配后触发扫描（通用格式也可以只写仓库名，但名字必须唯一，重名时要求改用地址）。`POST /api/v1/webhooks/ci`：接收通用格式、GitHub commit status、GitHub check_run、GitLab pipeline | `WebhookController` |
| 机器调用鉴权 | AI 工具 hook 和两个 webhook 必须带 API 令牌（`Authorization: Bearer`、`X-FI-Token`、`X-Gitlab-Token` 或 `?token=`）。令牌只存 SHA-256 摘要，创建时只显示一次，可吊销。管理接口要 `X-Admin-Token`（环境变量 `FI_ADMIN_TOKEN`），没配置时管理接口直接拒绝 | `security` 模块 |
| 本机脚本 | `fi-hook.py` 0.3.0：`FI_TOKEN=<令牌> fi-hook.py install ...` 把令牌存进 `.git/feature-intelligence.json`（权限 600，不进版本库），之后的 hook 调用自动带上。没带令牌时安装会提示 | `integrations/fi-hook.py` |
| 页面 | "变更通知中心"：选择"我是谁"（和"我的 Feature"共用）；按状态筛选；每条通知显示变更、CI、Feature、原因和涉及文件，可开始处理、已解决（可写说明）、忽略（必须写原因）、重新打开、查看处理记录；下方是最近合入集成分支的变更列表 | `web/src/pages/NotificationsPage.tsx` |

### 演示数据里的场景

演示项目初始化后，platform 仓库会模拟最近的一段合入：

1. 杨敏把 `feature/FT-005-rule-engine-dsl` 合入 develop，CI 通过。依赖规则引擎的 FT-001（张伟）、FT-007（赵磊）的负责人收到通知；赵磊已开始处理。
2. 刘洋直接往 develop 提交了一个额度模块的改动（`[FT-008]`），CI 失败。额度负责人黄丽、额度模块维护人赵磊、在个人分支上也改额度模块的张伟收到通知；赵磊核对后标记为已解决。
3. 孙浩回滚了这个改动。黄丽和张伟还没处理的通知被系统自动关闭；赵磊收到"你处理过的变更被回滚"的通知。

FT-002（王芳，个人分支）始终没有合入，因此没有产生任何通知。

### 配置

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `FI_INGEST_AUTH` | `required`（`demo` profile 下为 `off`） | `off` 只用于本机演示，启动时会打印警告 |
| `FI_ADMIN_TOKEN` | 空 | 用于 `/api/v1/admin/tokens` 创建、列出、吊销 API 令牌。为空时这些接口不可用 |

创建令牌：

```bash
curl -X POST http://<服务地址>/api/v1/admin/tokens -H "X-Admin-Token: $FI_ADMIN_TOKEN" \
     -H 'Content-Type: application/json' -d '{"name":"gitlab webhook"}'
# 返回里的 token 只显示这一次
```

GitLab：Webhook 的 Secret token 填这个令牌即可（会作为 `X-Gitlab-Token` 发送）。GitHub：GitHub 的 webhook 只支持 HMAC 签名，不能带自定义请求头，目前把令牌放在地址里（`.../api/v1/webhooks/git?token=...`）；HMAC 校验放到后续。

## 2. 验证结果

| 项目 | 命令 | 结果 |
| --- | --- | --- |
| 后端构建 + 测试 | `cd server && mvn -B verify` | 79 个测试全部通过（新增 12 个），模块边界检查通过 |
| 本机脚本测试 | `python3 -m unittest discover -s integrations -p 'test_*.py'` | 9 个测试通过（新增：令牌以 600 权限保存、以 Bearer 发送、没令牌时安装给出提示） |
| 前端测试 + 构建 | `cd web && npm test && npm run build` | 12 个测试通过，生产构建成功 |
| 数据库升级 | 在第一阶段的数据库上启动新版本 | Flyway 从 v1 连续升级到 v3 成功，原有数据保留 |
| 运行验证 | 打包后的 jar + 演示数据 | 演示场景如上；开启鉴权后：不带令牌调用 webhook 返回 401，不带管理令牌访问管理接口返回 403；用令牌发送 GitLab pipeline 事件后变更的 CI 变为"运行中"；在演示仓库 develop 上直接提交一个 cashflow 改动、再用 push webhook 触发扫描，王芳收到通知（原因：共享模块、模块维护人、个人分支重叠）；`fi-hook.py` 不带令牌安装会提示，带令牌安装后能拿到上下文，配置文件权限为 600 |
| 界面联调 | `FI_SMOKE_URL=http://localhost:8080 npm run smoke` | 通过：在真实服务上以张伟身份打开变更通知中心，看到规则引擎合入的通知，开始处理后再放回待处理，已解决里能看到系统因回滚自动关闭的通知；变更列表显示"合入（已回滚）"和"CI 失败"。连续跑两次都通过 |

真实浏览器截图仍然做不了（这个环境禁用了浏览器下载，远程浏览器访问不到本机服务），界面验证用的是 jsdom 加真实服务端数据。

### 自动化测试覆盖

- `ImpactFlowTest`（真实 PostgreSQL + 真实 Git 仓库）：第一次扫描只记基线、个人分支不通知；合入后的各类原因和作者排除；维护人自己提交不通知自己；cherry-pick 到第二个集成分支记为重复且不再通知；回滚自动关闭、通知处理过的人、回滚的回滚重新分析；状态流转校验和处理记录；CI 汇总。
- `GitScannerTest`：集成分支提交按时间从旧到新返回，超过上限时保留最新的，上次的 HEAD 不存在时重新记基线。
- `DemoApiTest`（HTTP 端到端）：令牌鉴权（无令牌、错误令牌、吊销后均 401，管理接口 403）；演示场景的变更与通知；忽略必须写原因、版本冲突 409、重新打开；GitHub commit status 和通用 push webhook。

## 3. 没有做的和已知限制

- **人的登录还没做**。这一阶段只给机器调用（AI 工具 hook、Git / CI webhook）加了令牌；页面和查询接口仍然是"选择我是谁"，任何能访问服务的人都能看到和修改通知状态。按原计划在第四阶段接 OIDC，如果需要可以提前。
- 通知只在页面里看，没有接邮件、企业微信、钉钉、Slack 等外部渠道。
- GitHub webhook 的 HMAC 签名校验还没做（见上文）。
- 影响分析基于模块和已声明的 Feature 依赖，粒度是模块级，还没做到类、接口或业务规则级。
- 一次扫描最多分析最新的 200 条新进入集成分支的提交，更早的跳过并在日志里写明，防止很久没扫的仓库一下子刷屏。如果集成分支的历史被改写、上次的 HEAD 已经不存在，就重新记基线，不补发通知。
- 合并信息里的来源分支名只认 Git、GitHub 的默认写法；GitLab 的合并信息会走"功能分支 HEAD = 第二个父提交"的推断，如果功能分支已删除，就只能靠提交标题里的 Feature 编号。

## 4. 下一步建议（第四阶段）

- OIDC 登录与权限，通知按登录人展示；
- 知识与负责人检索（自然语言问"这个规则谁负责"）；
- 外部通知渠道和每日汇总；
- 测试影响分析（哪些测试需要重跑）。
