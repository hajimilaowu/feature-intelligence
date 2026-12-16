# 找负责人

Feature Intelligence 的核心用途：有人问"这个功能是谁的""这个 bug 该找谁"时，不用到处问，一搜就知道该私信谁。
它不做移交、不跟踪 bug、不发审批——那些交给公司已有的协作工具。找到人以后，直接在工作软件里私信。

## 谁怎么用

### 开发：在 AI 编码工具里直接问

装一次插件（网站"我的 Feature"页有完整命令）：

```bash
curl -fsS $FI/api/v1/harness/fi-hook.py -o /tmp/fi-hook.py
FI_TOKEN=<你的 API token> python3 /tmp/fi-hook.py install --tool claude-code --url $FI --chat <你的工作软件账号>
```

之后照常写代码。要找人时：

| 工具 | 怎么问 |
|------|--------|
| Claude Code | `/who 岗位管理`，或直接问 AI"这个报错该找谁"，它会调用 `find_owner` 工具（第一次会问你是否允许） |
| Codex | `/who 岗位管理`，或让它调用 `find_owner` |
| OpenCode | `/who 岗位管理`，或让它调用 `find_owner` |
| Pi、终端 | `python3 ~/.feature-intelligence/fi-hook.py who 岗位管理`；报错可以用管道传进来：`pbpaste \| python3 ~/.feature-intelligence/fi-hook.py who` |

`--chat` 会把你的工作软件账号报给服务端，别人查到你时能直接私信你。`--no-agent-tools` 只装会话记录，不加 `/who` 和 `find_owner`。
插件生成的文件都带标记，卸载时只删自己生成的，不动你自己的文件；Claude Code 的 `.mcp.json` 只在没被提交到仓库时才写，
否则会打印 `claude mcp add --scope local …` 让你自己加。

### 测试、产品和不写代码的同事：在网站上搜

打开网站首页就是一个搜索框。输入界面上看到的名字（"岗位管理"）、出错的页面（"岗位管理页面报错了"）、接口、报错内容或工单号，
结果会显示：

- **找 TA**：最该私信的人，以及为什么是他（写了这段代码、做过这个工单、是这块的维护人……）
- **TA 不在时找**：备选的人
- 每个人的工作软件账号（可复制）、私信链接（配置了 `FI_CHAT_URL_TEMPLATE` 时）和邮箱
- **这是什么功能**：相关 Feature 的名字、编号和说明
- 查找依据，以及展开后的全部依据

每个人可以在"我的 Feature"页的"让同事找得到你"里填自己的工作软件账号。

## 能认哪些问法

| 问法 | 怎么找 |
|------|--------|
| Feature 编号或名字："PAY-201""对账管理" | 匹配 Feature 的编号、名字和说明 |
| 界面上的业务名称："岗位管理页面报错了" | 去掉"页面、报错、我在点……的时候"这类词，在代码里的界面文字、注释和提交说明里找这几个字，出现最多的模块就是答案；最先联系写了这些代码和提交的人 |
| 接口："GET /api/positions/42 返回 500" | 在 Spring MVC 和 JAX-RS 的注解里找声明这个接口的文件，联系写这个文件的人 |
| 报错堆栈（Java、Kotlin、Python） | 跳过框架和库的调用，找报错经过的第一处项目代码，联系写这个文件的人；都不在项目里时会说明 |
| 工单号："PAY-215" | 分支名或提交说明里提到它的提交，联系做这些提交的人 |
| 类名、文件名、模块名 | 直接匹配，联系写这个文件的人，再是模块维护人 |
| 业务词表里的叫法："汇率报价谁负责" | 有人把「汇率报价」对应到 fx-quote 模块或某个 Feature 后，直接按那个目标找人 |

### 业务词表

代码里没有、但大家天天在说的叫法（"汇率报价""日终清算"），在网站搜不到时点"把它加入业务词表"，
把这个词对应到一个模块（`fx-quote` 或 `payments:fx-quote`）或 Feature 编号（`PAY-101`）。教一次以后，
网站、`/who` 和 AI 工具里的 `find_owner` 都能找到。词表在找负责人页面底部，谁都可以加和删，记录是谁加的。
接口：`GET·POST /api/v1/projects/{key}/glossary`（`{term, target}`）、`DELETE /api/v1/projects/{key}/glossary/{id}`。

只在某个文件里改过一两次的人（少于主要作者提交数的三分之一）不会排到前面，这种情况下备选人是模块维护人或 Feature 负责人。

## 不用手工维护

- 服务端按 `FI_SCAN_INTERVAL`（默认 10 分钟）定时扫描 develop 等集成分支；收到 Git webhook 时马上扫描，也可以调用 `POST /api/v1/projects/{key}/scan` 手动重扫。
- 分支名里的工单号（`feature/PAY-201-…`）和提交说明里的工单号（`PAY-201 对账管理：对账单列表接口`）都会自动建成 Feature 草稿，
  名字取自提交说明，涉及的模块和负责人从提交里推断。
- 能识别哪些工单前缀：配置 `FI_FEATURE_KEY_PREFIXES`（例如 `PAY,HR`），不配就用项目里已有 Feature 的前缀。
- 推断的结果都标成"推断"，有人确认或纠正后以人为准。

## 隐私

- 这不是给管理者看谁在干什么的工具。开启登录后，每个人只能看到自己的 AI 会话，Feature 详情里不再列出别人的会话。
- 每个人只能修改自己的工作软件账号。
- 查找只用 Git 里本来就公开给团队的信息：提交作者、文件、提交说明。

## 配置

见 [DEPLOY.md](DEPLOY.md)：`FI_CHAT_NAME`、`FI_CHAT_URL_TEMPLATE`、`FI_FEATURE_KEY_PREFIXES`。
