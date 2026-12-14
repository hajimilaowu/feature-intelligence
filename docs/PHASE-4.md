# 第四阶段交付：登录、负责人查找、测试影响分析、更多 AI 工具和私有化部署

日期：2026-12-14 · 分支：`feat/phase-4`

## 1. 交付内容

| 能力 | 说明 | 代码位置 |
| --- | --- | --- |
| 人员登录（OIDC） | 接公司已有的身份系统（Keycloak、Okta、Entra ID、Authentik、Dex 等标准 OIDC）。`FI_LOGIN=auto` 时配置了 `FI_OIDC_ISSUER` 就要求登录，`oidc` 强制登录，`off` 只用于演示。没登录时页面显示"用公司账号登录"，网页接口返回 401。登录后按邮箱找到这个人提交过的代码，"我的 Feature"和"变更通知中心"直接显示自己的内容，不再需要"选择我是谁"。改通知状态以登录人身份记录；不是自己的通知、或者邮箱在项目里没有对应的人，返回 403。退出时同时退出身份系统（如果它支持）。网页请求有 CSRF 保护 | `security/WebSecurityConfig`、`security/SessionController`、`people/PersonController`、`web/src/App.tsx` |
| 机器接口不受登录影响 | AI 工具 hook、Git / CI webhook、令牌管理接口和 `fi-hook.py` 下载仍然用第三阶段的 API 令牌，不需要人登录 | `security/IngestAuthFilter` |
| GitHub webhook 签名校验 | 配置 `FI_GITHUB_WEBHOOK_SECRET` 后，带 `X-Hub-Signature-256` 的请求按 HMAC-SHA256 校验请求体，签名对就不需要令牌，签名错直接 401（常量时间比较）。GitHub 的 `ping` 事件返回空结果。第三阶段"令牌放在地址里"的临时做法可以不用了 | `security/GithubSignature`、`IngestAuthFilter` |
| 负责人和知识查找 | 页面顶部的问题框，用中文或英文问"谁负责 TradeLedgerService""额度谁负责""最近谁改了 limit""谁依赖 FT-006"。按规则识别问题类型（负责人、最近修改、依赖关系、概况），在 Feature（编号、名称）、模块、文件（类名、文件名、路径）里找对象。回答一句话，后面列出依据：Feature 负责人、模块维护人、CODEOWNERS、主要贡献者、最近修改人（带提交次数和时间），最近的提交，以及双向的依赖关系。CODEOWNERS 写的人和实际维护的人不一致时会指出来。找不到时提示可以怎么问 | `knowledge` 模块、`web/src/components/LookupBox.tsx` |
| 测试影响分析 | 每条合入集成分支的变更都可以点"建议跑的测试"。按五类原因打分排序：本次改了这个测试（100）、测试和被改的类同名（90）、历史上经常和被改文件一起修改（55–85，至少 2 次）、同一模块的测试（50）、依赖这个 Feature 的其他仓库里的测试（30）。原因可以叠加。按 Maven 模块生成可以直接复制的命令，例如 `mvn -pl limit test -Dtest=LimitFlowIT,LimitServiceTest -Dsurefire.failIfNoSpecifiedTests=false`。没有改代码、找不到测试、被改的类没有同名测试时会说明 | `testintel` 模块、`web/src/components/TestPlanPanel.tsx` |
| 更多 AI 工具 | `fi-hook.py` 0.4.0 支持 Claude Code、Codex、OpenCode、Pi 四种。OpenCode 和 Pi 没有 Claude Code 那样的 hook 配置，脚本会生成一个插件（OpenCode：`.opencode/plugins/`；Pi：`.pi/extensions/`），由插件在会话开始、编辑文件、会话结束时调用本机的 `fi-hook.py`，把 Feature 上下文加进系统提示。卸载只删除脚本自己生成的文件，用户自己写的同名文件不动。生成的文件加到本地 `.git/info/exclude`，不进版本库 | `integrations/fi-hook.py` |
| 私有化部署 | `docker-compose.yml` 从 `.env` 读配置（样例见 `.env.example`），默认只监听 127.0.0.1，容器自动重启，数据库密码可配。反向代理后面可以开 `FI_FORWARD_HEADERS=framework`。新增 [部署手册](DEPLOY.md)：OIDC 客户端注册、创建令牌、四种 AI 工具安装、GitHub / GitLab webhook、反向代理、备份和升级 | `docker-compose.yml`、`.env.example`、`docs/DEPLOY.md` |

### 演示数据里的变化

演示仓库生成器现在为每个服务类生成单元测试（如 `LimitServiceTest`）和流程测试（如 `LimitFlowIT`），后续的模拟提交会顺带修改这些测试，这样测试影响分析有真实的历史可用。全部仍是虚构数据。

在演示项目里：

- 问"谁负责 TradeLedgerService"：回答"TradeLedgerService.java 主要由 李娜 维护（10 次提交）"，并列出依据和最近的提交。
- 问"额度谁负责"：额度管理（FT-008）的负责人是黄丽，代码上主要由赵磊维护，并指出 CODEOWNERS 里写的人需要核对。
- 刘洋那次额度改动（`[FT-008] Release limit on early termination of lending deals`）的建议测试：`LimitServiceTest`（100 分，本次改了它、同名）排第一，`LimitFlowIT`（同模块、经常一起修改）第二，然后是依赖额度的借贷、互换、交易台账的测试，按仓库给出 4 条命令。

### 新增配置

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `FI_LOGIN` | `auto` | `auto` / `oidc` / `off` |
| `FI_OIDC_ISSUER`、`FI_OIDC_CLIENT_ID`、`FI_OIDC_CLIENT_SECRET` | 空 | OIDC 身份系统和客户端；回调地址 `https://<服务地址>/login/oauth2/code/oidc` |
| `FI_OIDC_EMAIL_CLAIM` | `email` | 取邮箱的字段，要和提交代码用的邮箱一致 |
| `FI_GITHUB_WEBHOOK_SECRET` | 空 | GitHub webhook 的 Secret |
| `FI_FORWARD_HEADERS` | `none` | 在反向代理后面设为 `framework` |
| `FI_GIT_WORKSPACE` | 临时目录 | 仓库克隆位置（旧名 `FI_WORKSPACE` 仍然可用） |

## 2. 验证结果

| 项目 | 命令 | 结果 |
| --- | --- | --- |
| 后端构建 + 测试 | `cd server && mvn -B verify` | 94 个测试全部通过（新增 15 个），模块边界检查通过（新增 `knowledge`、`testintel` 两个模块） |
| 本机脚本测试 | `python3 -m unittest discover -s integrations -p 'test_*.py'` | 11 个测试通过。新增：OpenCode / Pi 插件的安装和卸载（用户自己的文件不删）；用 Node 实际加载生成的两个插件，模拟一次完整会话，检查上下文进了系统提示、发给服务端的事件顺序正确 |
| 前端测试 + 构建 | `cd web && npm test && npm run build` | 17 个测试通过，生产构建成功 |
| Docker 配置 | `docker compose config -q` | 通过（这个环境没有 Docker 守护进程，没有实际起容器） |
| 运行验证 | 打包后的 jar + 演示数据 + 本机 PostgreSQL | 查找和测试建议接口返回上面的结果；开启 `FI_INGEST_AUTH=required` 和 webhook 密钥后，签名正确的 GitHub 请求返回 200，签名错误和不带凭据都返回 401；日志没有错误 |
| 界面联调 | `FI_SMOKE_URL=http://localhost:8080 npm run smoke` | 2 个测试通过。新增：在真实服务上问"谁负责 TradeLedgerService"看到李娜；在变更列表里打开额度改动的测试建议，看到 `LimitServiceTest` 和可复制的 `mvn -pl limit test` 命令 |
| 登录 | `LoginTest`（mock-oauth2-server 模拟身份系统） | 未登录时接口 401、页面和会话信息可访问；登录后按邮箱对应到张伟，只能改自己的通知；没有提交记录的人能登录但"我的 Feature"为空、改通知 403；GitHub 签名对、错、缺失三种情况 |

真实浏览器截图仍然做不了（这个环境禁用了浏览器下载，远程浏览器访问不到本机服务），界面验证用的是 jsdom 加真实服务端数据。登录流程只在自动化测试里对模拟身份系统跑过，还没有接过真实的公司身份系统。

## 3. 没有做的和已知限制

- **查找是规则匹配，不是大模型问答**。能识别常见问法和类名、文件名、Feature 编号、模块名；问得很绕或者用业务术语但代码里没有对应名称时会找不到，页面会提示换个问法。接入私有部署的大模型可以作为后续选项，需要你决定用哪个模型、数据能不能出内网。
- **测试影响分析按名称和历史推断，没有用覆盖率数据**。一个测试实际覆盖了被改的类但名字不对应、也很少一起修改时会漏掉；同模块的测试会多给一些。命令目前只生成 Maven 的，Gradle、npm、pytest 的测试能识别出来但不生成命令。
- 权限只到"登录人只能改自己的通知"；查看仍然对所有登录的人开放，还没有按项目或角色限制谁能看什么。
- 没有登录的情况下，创建项目、登记仓库这类管理操作仍然靠接口调用，没有管理页面。
- 服务端不保存 Git 凭据，私有远程仓库需要在服务器上挂载一个只读镜像（部署手册里有说明）。
- OpenCode 和 Pi 的插件按它们目前公开的插件接口编写（OpenCode 1.19、Pi 当前版本）；接口还在变化，升级后如果上下文没出现，重新运行一次安装即可。Pi 只在你信任这个项目后才加载项目里的扩展。
- 外部通知渠道（邮件、企业微信、钉钉、Slack）和每日汇总还没有做。

## 4. 下一步建议

- 外部通知渠道和每日汇总；
- 按项目和角色的查看权限，以及一个简单的管理页面（登记仓库、管理令牌）；
- 测试影响分析接入 JaCoCo 等覆盖率数据，支持 Gradle；
- 查找可选接入私有部署的大模型（需要你决定模型和数据边界）。
