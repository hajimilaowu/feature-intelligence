# Feature Intelligence

**一句话问出"这个功能 / 这个 bug 该找谁"。** 在 AI 编程工具里输入 `/who`（Claude Code、Codex、OpenCode），
或者在网页的搜索框里搜，直接得到该私信的人、TA 不在时的备选，以及两人的工作软件账号。
数据全部来自团队的 Git 历史，不需要任何人维护负责人名单。

[English](README.md) · [一分钟试用](#一分钟试用) · [给团队部署](docs/DEPLOY.md) · [怎么找人的](docs/FIND-OWNER.md)

![在 Claude Code 里输入 /who，返回该找的人、备选和工作软件账号](docs/images/who-demo.svg)

测试、产品不用装任何东西，打开网页搜就行：

![网页搜索"额度管理页面报错了"，返回负责人、备选和联系方式（演示数据，人名虚构）](docs/images/find-owner.png)

## 为什么做这个

几十上百人的研发团队里，"这块是谁的"每天都有人问。`git blame` 只看得到最后改那一行的人，CODEOWNERS 没人更新，
测试发现 bug 只能在群里问，被转来转去。Feature Intelligence 直接从代码里回答：谁写的、谁维护这个模块、谁做的这个工单。
找到人以后，在公司已有的企业微信、飞书、钉钉或 Slack 里私信 TA 就行。

## 在你本来干活的地方问

| 谁 | 在哪问 | 例子 |
| --- | --- | --- |
| 开发 | Claude Code、Codex、OpenCode 里输入 `/who`，或者让 AI 调用 `find_owner` 工具 | `/who PAY-215` |
| 开发 | 任意终端：`fi-hook.py who`，报错堆栈可以用管道传进来 | `pbpaste \| python3 ~/.feature-intelligence/fi-hook.py who` |
| 测试、产品、客服 | 网站首页就是一个搜索框 | "对账管理页面报错了" |

能认的问法：Feature 编号或名字、界面上看到的业务名称、接口（`GET /api/positions/42 返回 500`）、Java / Kotlin / Python
报错堆栈、工单号、类名 / 文件名 / 模块名。每个结果都写明为什么是这个人（写了这段代码、做过这个工单、是这块的维护人），并附上依据。

## 不用维护

- 服务端每 10 分钟扫描一次 `develop` 等集成分支；Git webhook 一到会马上扫描，也可以手动触发重新扫描。
- 分支名和提交说明里的工单号（`feature/PAY-201-…`、`PAY-201 对账管理：对账单列表接口`）自动建成 Feature 草稿，
  涉及的模块和负责人从提交里推断。
- 推断出来的负责人都标成"推断"，有人确认或纠正后以人为准。
- AI 编程会话一开始就带上当前分支的 Feature、负责人和下游依赖。

## 它不是什么

- **不是工单或交接工具。** 它只告诉你该找谁，沟通还在你们原来的聊天软件里。
- **不是给管理者盯人的工具。** 开启登录后，每个人只能看到自己的 AI 会话。插件自动上报的是会话信息（编号、工具、模型）、
  git 邮箱和工作软件账号、仓库信息（地址、分支、提交号）和改过的文件路径；你主动查找的内容、让 AI 记录的进度和需求变更，也只发到你们自己的服务器。提示词、回复和对话记录不上报。
- **不是 SaaS。** 部署在你们自己的服务器上，除了拉取你们的 Git 仓库、对接身份认证，
  以及你主动配置的群机器人推送，不访问其他外部地址。

## 一分钟试用

**没有 Docker：** 装好 Java 21，下载 [feature-intelligence-local.jar](https://github.com/hajimilaowu/feature-intelligence/releases/tag/local-latest)
（约 160 MB，自带数据库），运行：

```bash
java "-Dspring.profiles.active=demo" -jar feature-intelligence-local.jar --local
```

数据存在用户目录的 `.feature-intelligence` 下，停掉服务后删掉这个文件夹就能重来；三个演示仓库生成在系统临时目录的 `feature-intelligence-demo` 下。

**有 Docker：** 第一次要下载依赖并构建，会多等几分钟。

```bash
git clone https://github.com/hajimilaowu/feature-intelligence.git
cd feature-intelligence
docker compose up --build
```

打开 <http://localhost:8080>，搜 `额度` 或者 `谁负责 AccountingService`。
演示数据是一个虚构的金融交易研发团队：3 个仓库、11 位虚构开发者，没有任何真实公司的代码。

想在自己电脑上接入自己的仓库试用（Windows）：见 [docs/LOCAL-WINDOWS.md](docs/LOCAL-WINDOWS.md)。

## 接入 AI 编程工具

在自己的代码目录里装一次（只需要 Python 3，不用装包）：

```bash
curl -fsS http://localhost:8080/api/v1/harness/fi-hook.py -o /tmp/fi-hook.py
FI_TOKEN=<管理员给的 token> python3 /tmp/fi-hook.py install --tool claude-code --url http://localhost:8080 --chat <你的工作软件账号>
# 也可以 --tool codex | opencode | pi
```

插件生成的文件都带标记，`uninstall` 只删自己生成的。详见 [docs/FIND-OWNER.md](docs/FIND-OWNER.md) 和
[docs/PHASE-2.md](docs/PHASE-2.md)。

## 顺带还有

- **变更影响：** 公共模块在集成分支上改了，依赖它的 Feature 负责人会收到通知并写明原因；每次合并的变更都列出建议回归的测试。
  打开 AI 会话时 AI 会先提醒你有哪些要跟进，`/impacts` 随时查看，处理完直接在 AI 里标记；也可以推送到飞书、企业微信、钉钉或 Slack 群（[说明](docs/IMPACT-FOLLOW-UP.md)）。

  ![变更通知中心：每条通知写明为什么和你有关（演示数据）](docs/images/impacts.png)

- **开发进度和需求变更：** AI 写下做完了什么、下一步和卡点，下次会话（换 AI 工具也一样）接着来；需求变了，确认后记一笔，依赖方自动收到通知（[说明](docs/PROGRESS-AND-REQUIREMENTS.md)）。

  ![项目进展：每个 Feature 的阶段、最新进度、需求变更和要关注的事（演示数据）](docs/images/progress.png)

- **功能时间线：** 每个 Feature 一条线串起进度、需求变更、合入、上游影响和提交；阶段（开发中、部分合入、已合入）自动推算，不用人更新。
- **功能地图：** 按业务域分组的 Feature、模块负责人和依赖关系。
- **登录和权限：** 支持 OIDC（Keycloak、Okta、Entra ID、Authentik、Dex、GitLab 等），API token 只存哈希，GitHub webhook 验签。

## 现状

0.1 版，还很早期。CI 跑大约 160 个服务端、前端和插件测试；找人功能在演示项目和一个示例支付仓库上试跑过（[记录](docs/DOGFOOD.md)），
还没有在真实公司里用过。
AI 工具插件是用模拟的 hook 事件测的，还没在真实的 Claude Code 会话里完整跑过；Windows 用户名是中文的情况也没测过。
如果你在自己团队的仓库上试了，开个 issue 说说哪里好用、哪里不对，对这个项目帮助最大。

技术栈：Java 21、Spring Boot 4 + Spring Modulith、PostgreSQL 16、JGit、React + Vite。一个应用容器加一个 PostgreSQL。

## 文档

[部署](docs/DEPLOY.md) · [找负责人](docs/FIND-OWNER.md) · [参考：配置、构建、API](docs/REFERENCE.md) ·
[架构](docs/ARCHITECTURE.md) · [PRD](docs/PRD.md) · [ADR](docs/adr) · [风险与 MVP](docs/RISKS-AND-MVP.md) ·
阶段 [1](docs/PHASE-1.md) · [2](docs/PHASE-2.md) · [3](docs/PHASE-3.md) · [4](docs/PHASE-4.md)

## 参与贡献

欢迎提 issue 和 PR，中英文都可以，见 [CONTRIBUTING.md](CONTRIBUTING.md)。安全问题请看 [SECURITY.md](SECURITY.md)。

## 许可证

[Apache License 2.0](LICENSE)
