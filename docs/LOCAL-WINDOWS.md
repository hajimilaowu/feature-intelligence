# 在自己的 Windows 电脑上试用

适合一个人先用起来：服务跑在本机 Docker 里，只监听 127.0.0.1，不用登录、不用令牌，直接扫描 `E:\own` 下自己的仓库。
团队部署（公司账号登录、个人令牌）见 [DEPLOY.md](DEPLOY.md)。

## 0. 准备

- [Docker Desktop](https://www.docker.com/products/docker-desktop/)（WSL 2 后端），在设置 → Resources → File sharing 里允许 `E:` 盘。
- Python 3（AI 工具的 hook 脚本只用标准库）。PowerShell 里 `py --version` 或 `python --version` 能输出版本即可。
- Git，以及要接入的 AI 工具（Claude Code、Codex、OpenCode 或 Pi）。

下面的命令都在 **PowerShell** 里运行。

## 1. 克隆并启动

```powershell
cd E:\own
git clone https://github.com/hajimilaowu/feature-intelligence.git
cd feature-intelligence
copy docker-compose.local.example.yml docker-compose.override.yml
# 如果仓库不在 E:\own，打开 docker-compose.override.yml 改最后一行左边的路径
docker compose up -d --build
docker compose logs -f app     # 看到 "Started FeatureIntelligenceApplication" 后按 Ctrl+C
```

第一次构建要下载依赖，几分钟。打开 <http://localhost:8080>，此时还没有项目。

> 想先看演示数据：不复制 override 文件，直接 `docker compose up -d --build`，看完 `docker compose down -v` 清掉再按上面来。

## 2. 接入自己的仓库

`E:\own` 在容器里是 `/repos`，所以 `E:\own\my-service` 注册成 `/repos/my-service`。
`integrationBranches` 写你的集成分支：只有 main 就写 `["main"]`，有 develop 就写 `["develop","main"]`。

```powershell
$FI = "http://localhost:8080"
Invoke-RestMethod -Method Post "$FI/api/v1/projects" -ContentType "application/json" `
  -Body '{"key":"mine","name":"My projects"}'
Invoke-RestMethod -Method Post "$FI/api/v1/projects/mine/repositories" -ContentType "application/json" `
  -Body '{"name":"feature-intelligence","location":"/repos/feature-intelligence","integrationBranches":["main"]}'
Invoke-RestMethod -Method Post "$FI/api/v1/projects/mine/scan"
```

刷新网页就能看到功能地图和模块负责人。之后每 2 分钟自动重扫一次。服务读的是你本地仓库里的分支和 `origin/*`，
远程上别人的提交在本地 `git fetch` 之后就能看到。

**Feature 怎么来的：** 分支名或提交说明里带工单号就会自动建成 Feature，例如分支 `feature/FI-101-glossary`、
提交说明 `FI-101 业务词表接口`。工单前缀默认是 `FI`，在 override 文件里的 `FI_FEATURE_KEY_PREFIXES` 改成你自己的（多个用逗号分隔）。

## 3. 接入 AI 工具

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

## 4. 重点试这些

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

- **注册仓库报 `Not a git repository`：** 路径写成了 Windows 路径，或者 Docker Desktop 没有共享 E 盘。用 `/repos/<文件夹名>`，
  并用 `docker compose exec app ls /repos` 确认能看到。
- **`fi-hook.py context` 说找不到仓库：** 本机模式下服务按文件夹名认仓库，注册时的 `name` 要和本地文件夹名一致
  （上面例子都是 `feature-intelligence`）。
- **中文乱码：** 用 PowerShell 7（`pwsh`），或者先运行 `chcp 65001`。
- **升级：** `git pull` 后 `docker compose up -d --build`，数据库迁移自动执行，数据保留。`docker compose down -v` 会删掉所有数据。
