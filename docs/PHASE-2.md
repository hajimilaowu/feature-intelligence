# 第二阶段交付：AI Harness 自动接入

日期：2026-12-14 · 分支：`feat/phase-2-harness`

## 1. 交付内容

开发者在自己的仓库里运行一次安装命令，之后每次打开 Claude Code 或 Codex，AI 一开始就知道：

- 当前分支属于哪个 Feature，是个人分支还是共享分支；
- Feature 的负责人、涉及的模块和维护人；
- 当前 Feature 依赖谁、谁依赖它（改接口或业务规则前提醒开发者通知这些负责人）。

同时，平台记录每个 AI 会话改了哪些文件、落在哪些模块，在页面上按 Feature 和按人展示。

| 能力 | 说明 | 代码位置 |
| --- | --- | --- |
| 统一 Hook 协议 | `POST /api/v1/harness/hooks` 接收 SessionStart / PostToolUse / Stop / SessionEnd 四种事件，工具差异由本机脚本抹平 | `server/.../harness` |
| 仓库识别 | 按 remote 地址（https、ssh、scp 写法统一）→ 本机路径 → 目录名依次匹配；同名仓库在多个项目里时不猜，提示在配置里写项目 | `RepositoryLocator` |
| 上下文生成 | 复用第一阶段的分支上下文，生成中文 Markdown，最多 6000 字（Claude Code 上限是 10000） | `ContextRenderer` |
| 会话与开发事件 | `harness_session` 一个会话一行，恢复会话（resume）不会重复；`development_event` 记录开始、改文件、结束。改动的文件按模块归类 | `HarnessService`、`V2__harness.sql` |
| 隐私边界 | 只记录工具名、分支、模型名、文件的仓库相对路径。不读取、不上传提示词、AI 回复和对话记录；绝对路径和 `..` 路径在脚本和服务端两侧都会丢弃；不认识的邮箱不会自动建人 | `fi-hook.py`、`HarnessService.cleanPath` |
| 本机脚本 | `integrations/fi-hook.py`，只用 Python 3 标准库。`install` / `uninstall` / `context` / `hook` 四个命令；服务端不可达或出错时一律静默退出 0，绝不打断 AI 工具 | `integrations/` |
| 一键安装 | 脚本可直接从服务端下载：`GET /api/v1/harness/fi-hook.py`。安装时和已有的 hook 配置合并，可重复执行；配置文件加入 `.git/info/exclude`，不会被误提交 | `fi-hook.py install` |
| 预览 | `POST /api/v1/harness/context` 和 `fi-hook.py context`：不记录，只看新会话会拿到什么 | `HarnessService.preview` |
| 页面 | Feature 详情里新增"最近的 AI 会话"；我的 Feature 里新增"我最近的 AI 会话"和安装命令卡片 | `web/src/components/AiSessions.tsx` |

### 安装方法（开发者本机）

```bash
cd 你的仓库
curl -fsS http://<服务地址>/api/v1/harness/fi-hook.py -o /tmp/fi-hook.py
python3 /tmp/fi-hook.py install --tool claude-code --url http://<服务地址>
# Codex：把 claude-code 换成 codex，然后在 Codex 里运行 /hooks 信任这个仓库的配置
```

脚本会复制到 `~/.feature-intelligence/fi-hook.py`，服务地址写在 `.git/feature-intelligence.json`（不进版本库）。
Claude Code 的配置写在 `.claude/settings.local.json`，Codex 写在 `.codex/hooks.json`。卸载：`python3 ~/.feature-intelligence/fi-hook.py uninstall --tool claude-code`。

## 2. 各工具的接入状态

| 工具 | 状态 | 依据 |
| --- | --- | --- |
| Claude Code | **已接入并实测** | 用真实的 Claude Code 2.1（`claude --init-only`，不调用模型）在演示仓库的开发者克隆里启动：SessionStart hook 正常执行，返回的上下文被 Claude Code 解析并接受（调试日志："provided additionalContext (425 chars)"），SessionEnd 也正常执行。服务端记录到了这个会话，并正确识别为张伟、FT-002、个人分支 |
| Codex | **已接入，按官方文档和模拟数据验证** | 这里没有安装 Codex，没有用真实 Codex 跑过。hook 配置格式、apply_patch 的改动格式按官方文档实现，用模拟的 Codex 事件端到端验证通过（会话、两个文件、模块都记录正确）。建议你第一次在真实 Codex 上用时留意一下 `~/.feature-intelligence/hook.log` |
| OpenCode | 未接入 | OpenCode 用 JS/TS 插件而不是命令式 hook，接口还需要核实，放到后续 |
| Pi | 未接入 | Pi 的扩展接口还需要核实，放到后续 |

## 3. 验证结果

| 项目 | 命令 | 结果 |
| --- | --- | --- |
| 后端构建 + 测试 | `cd server && mvn -B verify` | 67 个测试全部通过（第一阶段 54 个 + 新增 13 个），模块边界检查通过 |
| 本机脚本测试 | `python3 -m unittest discover -s integrations -p 'test_*.py'` | 8 个测试通过：路径换算、Codex 补丁解析、安装合并与幂等、卸载保留用户自己的 hook、不上传提示词和对话路径、服务端挂掉时不影响工具 |
| 前端测试 + 构建 | `cd web && npm test && npm run build` | 11 个测试通过，生产构建成功 |
| 数据库升级 | 在第一阶段的数据库上启动新版本 | Flyway 从 v1 升级到 v2 成功 |
| 运行验证 | 打包后的 jar + 演示数据；从服务端下载脚本，在演示仓库的开发者克隆里安装 | 安装输出了 FT-002 的上下文；真实 Claude Code 启动时注入成功；模拟 Claude Code 和 Codex 的改文件事件都按模块记录 |
| 界面联调 | `FI_SMOKE_URL=http://localhost:8080 FI_SMOKE_EXPECT_SESSIONS=1 npm run smoke` | 通过：在真实服务上渲染三个页面，我的 Feature 里能看到 AI 会话和安装命令 |

真实浏览器截图仍然做不了（这个环境禁用了浏览器下载，远程浏览器访问不到本机服务），界面验证用的是 jsdom 加真实服务端数据。

## 4. 已知限制

- 第一版没有登录，hook 接口不鉴权。部署在内网可以接受；对外开放前需要加令牌（第三阶段和登录一起做）。
- 开发者靠 `git config user.email` 识别。邮箱不在项目人员里时，会话照样记录，但不会关联到人，也不会自动建人。
- Claude Code 的项目 hook 需要开发者信任过这个目录（第一次打开仓库时的提示）。Codex 需要运行一次 `/hooks` 信任配置。
- 一个仓库同时注册在多个项目里时，需要安装时带上 `--project`。
- 只统计 AI 工具直接改的文件；AI 通过命令行间接改的文件（比如运行格式化脚本）不计入。

## 5. 下一阶段

第三阶段：合入集成分支时的变更影响分析和通知（去重、CI 状态、Revert 重新评估、通知状态流转）。
