# 在 AI 编程工具里跟进上游变更

日期：2026-12-16

别人合入集成分支（如 `develop`）的改动影响到你时，第三阶段已经会生成通知，但只放在网页的"变更通知中心"，
要靠人记得去看。这次把通知送到开发者本来就在用的地方：AI 编程会话和团队聊天群，并且可以在 AI 工具里直接处理完。

## 开发者看到什么

**1. 打开 AI 会话时，AI 先告诉你。** 会话开始注入的上下文里多了一段"需要你跟进的上游变更"，最多列 5 条
（待处理的排在前面），每条写明改了什么、谁改的、为什么和你有关（依据：你的 Feature 依赖它、你的分支改了同一模块、
你维护这个模块……以及涉及的文件）。AI 被要求先用一两句话提醒你，问你要不要先处理；不会自己改通知状态。

```
### 需要你跟进的上游变更（2 条未处理）

- #12 [待处理] 「FT-002 rounding」合入 `svc:develop`（3f2a9c1），作者 carol，属于 FT-002
  - 你的分支改了同一模块（FT-011）：模块 cashflow，你的分支 `feature/FT-011-cashflow-netting`，文件 `cashflow/src/A.java`
```

**2. 随时问。** Claude Code、OpenCode 里输入 `/impacts`（Codex 是 `/prompts:impacts`），或者直接说
"上游有什么变更影响我"。AI 调用 `list_impacts` 工具列出全部，并结合当前分支的代码判断是否真的受影响。

**3. 在 AI 里处理完。** 你决定后，AI 调用 `update_impact` 把通知标成处理中、已解决或已忽略：

- 已解决：必须写一句怎么适配的（例如"netting 改用新的取整方法"）；
- 已忽略：必须写原因；
- 处理记录里显示为"某某（在 AI 编程工具里）"，和在网页上点的区分开。

不用 AI 也行，终端里：

```bash
python3 ~/.feature-intelligence/fi-hook.py impacts
python3 ~/.feature-intelligence/fi-hook.py impacts --set 12 resolved --note "netting 改用新的取整方法"
```

**4. 聊天群推送（可选）。** 配置一个飞书、企业微信、钉钉或 Slack 群机器人，每条新通知都会推到群里，
写明给谁（带上 TA 安装插件时留的工作软件账号）、改了什么、为什么相关。

## 怎么开启

- AI 会话提醒和 `/impacts`：升级服务端后，每个开发者在仓库里重新运行一次 `install`（拿到 0.6.0 的脚本和新命令）。
  旧脚本仍能用，只是没有 `/impacts` 命令；会话开始的提醒由服务端生成，旧脚本也能收到。
- 群机器人推送，在 `.env` 里加：

| 环境变量 | 说明 |
| --- | --- |
| `FI_NOTIFY_WEBHOOK_URL` | 群机器人的 webhook 地址。不填就不推送 |
| `FI_NOTIFY_WEBHOOK_TYPE` | `feishu`、`wecom`、`dingtalk`、`slack` 或 `generic`。不填按地址自动判断 |
| `FI_NOTIFY_WEBHOOK_SECRET` | 飞书、钉钉机器人开了"签名校验"时填它的密钥 |
| `FI_PUBLIC_URL` | 大家打开网页用的地址，消息里会带上 `…/?tab=notifications` 链接 |

`generic` 发送 `{"text": "...", "source": "feature-intelligence"}`，可以接公司自己的消息网关。推送在通知入库之后、
在后台发出，失败只写日志，不影响通知本身。

## 身份和边界

- AI 工具里的"我"，是本机 `git config user.email` 对应的项目成员，和 AI 会话记录用的是同一个身份。
  只能查看和处理发给这个人的通知；邮箱不在项目提交里会提示原因。
- 这些接口和 hook 一样需要 API 令牌（`/api/v1/harness/impacts`、`/api/v1/harness/impacts/{id}`）。
- **个人令牌：** 开启登录后，每个人在网页「我的 Feature」里点「生成我的个人令牌」，用它安装插件。
  用个人令牌发来的请求一律代表令牌的主人，客户端报的 git 邮箱不再起作用，别人冒用不了。
  管理员也可以发个人令牌：`POST /api/v1/admin/tokens {"name": "...", "ownerEmail": "..."}`。
- `FI_PERSONAL_TOKENS=required` 时，处理通知、写进度和需求变更必须用个人令牌；共享令牌只能记录 AI 会话（不关联到人）。
  默认 `optional`，兼容已经装好的共享令牌。
- 仍然不读取、不上传提示词、AI 回复和对话记录。

## 代码位置

| 内容 | 位置 |
| --- | --- |
| 会话上下文里的提醒、`impacts` / `updateImpact` | `harness/HarnessService`、`harness/ContextRenderer` |
| 接口 | `harness/HarnessController`：`POST /api/v1/harness/impacts`、`POST /api/v1/harness/impacts/{id}` |
| 通知文字（会话、工具、推送共用） | `impact/ImpactText` |
| AI 处理通知（记为 `AI`，已解决必须写说明） | `impact/NotificationService.transitionFromAgent` |
| 群机器人推送 | `impact/ChatPushService`、`impact/NotifyProperties` |
| MCP 工具 `list_impacts`、`update_impact`，`impacts` 命令，`/impacts` 命令文件 | `integrations/fi-hook.py` |
| 测试 | `ImpactFollowUpTest`、`ChatPushServiceTest`、`DemoApiTest`、`integrations/test_fi_hook.py` |
