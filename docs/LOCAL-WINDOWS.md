# 在自己的 Windows 电脑上试用

适合一个人先用起来：一个 jar 文件，只要装 Java，直接扫描 `E:\own` 下自己的仓库。
团队部署（公司账号登录、个人令牌）见 [DEPLOY.md](DEPLOY.md)。

## 1. 安装 Java 21 并下载

只需要 Java 21，不用 Docker，也不用装数据库（PostgreSQL 已经打包在 jar 里）。在 PowerShell 里：

```powershell
winget install EclipseAdoptium.Temurin.21.JDK     # 装好后重新打开 PowerShell，java -version 应显示 21
```

到仓库的 [Releases](https://github.com/hajimilaowu/feature-intelligence/releases/tag/local-latest) 下载
`feature-intelligence-local.jar`（每次 main 更新都会自动重新打包），放到 `E:\own`。

## 2. 启动

```powershell
cd E:\own
java -jar feature-intelligence-local.jar --local
```

看到 `Started FeatureIntelligenceApplication` 后打开 <http://localhost:8080>。这个窗口别关，关掉服务就停了，按 Ctrl+C 停止。
数据存在 `C:\Users\<你>\.feature-intelligence`，重启后还在。本机模式只监听 127.0.0.1，不用登录，也不用令牌。

## 3. 接入自己的仓库

另开一个 PowerShell 窗口，把 `E:\own` 下的仓库注册进来（路径用正斜杠，`name` 写文件夹名）。
`integrationBranches` 写你的集成分支：只有 main 就写 `["main"]`，有 develop 就写 `["develop","main"]`。

```powershell
$FI = "http://localhost:8080"
Invoke-RestMethod -Method Post "$FI/api/v1/projects" -ContentType "application/json" `
  -Body '{"key":"mine","name":"My projects"}'
Invoke-RestMethod -Method Post "$FI/api/v1/projects/mine/repositories" -ContentType "application/json" `
  -Body '{"name":"feature-intelligence","location":"E:/own/feature-intelligence","integrationBranches":["main"]}'
Invoke-RestMethod -Method Post "$FI/api/v1/projects/mine/scan"
```

刷新网页就能看到功能地图和模块负责人，之后每 2 分钟自动重扫。服务读的是本地仓库里的分支和 `origin/*`，
远程上的新提交在本地 `git fetch` 之后就能看到。

**Feature 怎么来的：** 分支名带工单号就会自动建成 Feature，例如 `feature/FI-101-glossary`。
想让提交说明里的工单号（`FI-101 业务词表接口`）也算，启动前先设置 `$env:FI_FEATURE_KEY_PREFIXES="FI"`（多个用逗号分隔）。

## 4. 接入 AI 工具

在**每个要用的仓库目录里**装一次：

```powershell
cd E:\own\feature-intelligence
curl.exe -fsS http://localhost:8080/api/v1/harness/fi-hook.py -o $HOME\fi-hook.py
py $HOME\fi-hook.py install --tool claude-code --url http://localhost:8080
# 也可以 --tool codex | opencode | pi；没有 py 就用 python
py $HOME\fi-hook.py context     # 看看新会话会拿到什么上下文，确认能连上
```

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

- **注册仓库报 `Not a git repository`：** 路径要指向仓库根目录（里面有 `.git` 的那一层），例如 `E:/own/feature-intelligence`。
- **启动时报 PostgreSQL 起不来：** 多半是上次没退干净，或者已经开着一个。关掉所有 `java` 窗口再启动；还不行就把报错发出来。
  Windows 版 PostgreSQL 需要 Microsoft Visual C++ 运行库，一般电脑都有，没有的话装一下 `winget install Microsoft.VCRedist.2015+.x64`。
- **`fi-hook.py context` 说找不到仓库：** 本机模式下服务按文件夹名认仓库，注册时的 `name` 要和本地文件夹名一致
  （上面例子都是 `feature-intelligence`）。
- **中文乱码：** 用 PowerShell 7（`pwsh`），或者先运行 `chcp 65001`。
- **升级：** 重新下载 jar 覆盖后启动，数据库迁移自动执行，数据保留。想从头来就删掉 `C:\Users\<你>\.feature-intelligence`。
- **已经有 Docker：** 也可以 `git clone` 后把 `docker-compose.local.example.yml` 复制成 `docker-compose.override.yml`，
  再 `docker compose up -d --build`，仓库路径写 `/repos/<文件夹名>`。
