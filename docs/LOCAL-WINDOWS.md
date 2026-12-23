# 在自己的 Windows 电脑上试用

适合一个人先用起来：一个 jar 文件，只要装 Java，直接扫描 `D:\code` 下自己的仓库。
团队部署（公司账号登录、个人令牌）见 [DEPLOY.md](DEPLOY.md)。

## 1. 安装 Java 21 并下载

只需要 Java 21，不用 Docker，也不用装数据库（PostgreSQL 已经打包在 jar 里）。在 PowerShell 里：

```powershell
winget install EclipseAdoptium.Temurin.21.JDK     # 装好后重新打开 PowerShell，java -version 应显示 21
```

到仓库的 [Releases](https://github.com/hajimilaowu/feature-intelligence/releases/tag/local-latest) 下载
`feature-intelligence-local.jar`（每次 main 更新都会自动重新打包），放到 `D:\code`。

## 2. 启动

```powershell
cd D:\code
java -jar feature-intelligence-local.jar --local
```

看到 `Started FeatureIntelligenceApplication` 后打开 <http://localhost:8080>。这个窗口别关，关掉服务就停了，按 Ctrl+C 停止。
数据存在 `C:\Users\<你>\.feature-intelligence`，重启后还在。本机模式只监听 127.0.0.1，不用登录，也不用令牌。

## 3. 接入自己的仓库

第一次打开网页会直接进入接入页面（以后在「仓库」页）：

1. 填放代码的文件夹，例如 `D:\code`，点「查找仓库」。
2. 勾选要接入的仓库。集成分支会自动猜好（有 develop 用 develop，否则用 main），不对就改。
3. 点「添加并扫描」。

扫描完切到「项目功能地图」，就能看到功能、模块和负责人。之后每 2 分钟自动重扫。

**不用手动 pull。** 每次扫描前会用你电脑上的 git 去远程取一次最新提交，同事合入的改动会自动发现。取回来的内容放在单独的位置
（`refs/feature-intelligence/`），不改你的分支、工作目录和 `origin/*`。需要登录才能访问的远程，用的是你平时 git 已经保存的登录信息，
没有保存就跳过，不会弹窗。想关掉的话，启动前设置 `$env:FI_GIT_AUTO_FETCH="false"`。

**Feature 怎么来的：** 分支名带工单号就会自动建成 Feature，例如 `feature/FI-101-glossary`。
想让提交说明里的工单号（`FI-101 业务词表接口`）也算，启动前先设置 `$env:FI_FEATURE_KEY_PREFIXES="FI"`（多个用逗号分隔）。

## 4. 接入 AI 工具

需要 Python 3（没有的话先运行 `winget install Python.Python.3.13`，再重新打开 PowerShell）。

「仓库」页下方会生成两行命令，已经带上你接入的所有仓库。选好用的工具（Claude Code、Codex、OpenCode 或 Pi），
复制到 PowerShell 里运行一次，所有仓库就都接好了。新增仓库后再运行一次。

想看看新会话会拿到什么内容，在仓库目录里运行 `py $HOME\fi-hook.py context`。

本机模式不用令牌。以后把服务部署给团队、开了公司账号登录，就在网页「我的 Feature」页点「生成我的个人令牌」，
页面给出的安装命令里已经带上令牌；用个人令牌记录的进度和影响处理都算在你本人名下。

## 5. 重点试这些

| 试什么 | 怎么试 |
|--------|--------|
| 找负责人 | 网页首页搜类名、模块名、接口路径，或粘贴一段报错；AI 里输入 `/who 某个类` |
| 业务词表 | 搜一个代码里没有的叫法（比如"变更通知"），点"把它加入业务词表"对应到模块，再搜一次 |
| AI 记进度 | 在 `feature/FI-101-xxx` 分支上开 AI 会话干点活，结束前让它"记一下进度"；新会话开头会接着上次的进度 |
| 需求变更 | 让 AI "记一笔需求变更：……"，或在网页 Feature 详情里记录；依赖它的 Feature 负责人会收到通知 |
| 变更影响 | 用另一个 git 邮箱在别的分支改同一个模块并合进集成分支，等一次扫描，看「变更通知中心」和下一次 AI 会话开头的提醒；在 AI 里 `/impacts` 处理 |
| 项目进展 | 「项目进展」页：每个 Feature 的阶段、最新进度、卡点和需要关注的事 |
| 时间线和阶段 | 功能地图上点 Feature，看合入、进度、需求变更串成的时间线；合进 main 后阶段变成"已发布" |

一个人试用时，影响通知需要"别人"的改动：可以临时 `git -c user.email=other@example.com -c user.name=Other commit ...` 模拟同事。

## 常见问题

- **查找仓库时少了某个仓库：** 只往下找三层文件夹，直接填更里面的那层再找一次。
- **仓库显示「最近一次扫描失败」：** 后面会写原因，常见的是文件夹被移走或改名了。一个仓库失败不影响其他仓库。
- **启动时报 PostgreSQL 起不来：** 多半是上次没退干净，或者已经开着一个。关掉所有 `java` 窗口再启动；还不行就把报错发出来。
  Windows 版 PostgreSQL 需要 Microsoft Visual C++ 运行库，一般电脑都有，没有的话装一下 `winget install Microsoft.VCRedist.2015+.x64`。
- **`fi-hook.py context` 说找不到仓库：** 说明当前文件夹还没有接入，到网页「仓库」页添加。
- **中文乱码：** 先重新运行一次「仓库」页的安装命令，更新到 0.8.0 以上的脚本。PowerShell 窗口里显示乱码时，用 PowerShell 7（`pwsh`），
  或者先运行 `chcp 65001`。
- **升级：** 重新下载 jar 覆盖后启动，数据库迁移自动执行，数据保留。想从头来就删掉 `C:\Users\<你>\.feature-intelligence`。
- **已经有 Docker：** 也可以 `git clone` 后把 `docker-compose.local.example.yml` 复制成 `docker-compose.override.yml`，
  再 `docker compose up -d --build`，仓库路径写 `/repos/<文件夹名>`。
