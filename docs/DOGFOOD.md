# 自用试跑记录（2026-12-14）

用一个虚构的 `payments` 仓库（Maven 模块 settlement、fx-quote、fees，CODEOWNERS 写 @alice @bob @carol），
不带演示数据从 main 部署，按一个普通开发者的路径走了一遍：注册项目和仓库、从分支名识别 Feature、
安装 hook、在个人分支上模拟 AI 会话、合入 develop、处理通知、回滚、查找负责人、推荐测试、OIDC 登录。

## 修复的问题

| 问题 | 修复 |
|------|------|
| 在 Feature 或作者还不被系统认识时开始的 AI 会话（新分支、第一次提交前），永远挂不到 Feature 和人上，"我的 Feature"里看不到这些会话 | 会话记录提交者邮箱（`V4__session_user_email.sql`）；每次扫描后 `HarnessService.linkUnresolvedSessions` 按分支名和邮箱补关联 |
| 回滚只通知处理过通知的人，被回滚的那次合入的作者不知道自己的改动被撤了 | 新原因 `YOUR_CHANGE_REVERTED`，通知原作者（作者自己回滚时不发） |
| 查找框的示例和"没找到"提示写死了演示项目的名字（TradeLedgerService、FT-006），在真实项目里点了也查不到 | 新接口 `GET /api/v1/projects/{key}/lookup/examples`，从项目自己的类、模块和 Feature 生成示例；提示也用它 |
| "最近谁改了 settlement" 先匹配到名字里含 settlement 的 Feature，回答的是别的模块的改动 | 各类对象先比完全匹配（Feature 编号或全名、模块名、类名），再比部分匹配 |
| "PAY-103 是谁做的" 被当成概览问题 | 补上"谁做的、谁写的、谁开发、谁在做"等说法 |
| 分支没推送时，上下文提示让人以为马上会有草稿 | 改成"推送到远程后，下次扫描会自动建草稿，这次会话也会关联上" |

## 没修、值得后面做

- 根目录 pom.xml 会生成一个 "(root)" 模块，在地图和查找里是噪音。
- 只维护模块、不负责任何 Feature 的人（例如只做评审的 Bob），"我的 Feature"页是空的；可以加一块"我维护的模块"。
- 没有业务词表："汇率报价谁负责" 查不到 fx-quote。
- 非演示项目里所有 Feature 都在"未归类"领域，需要手工归类。
- OIDC 登录失败时显示的是原始 500 页面。
- 这个修复之前记录的会话没有存邮箱，只能按分支补上 Feature，补不上人。

## 没能验证的

- 真正的 Claude Code 会话：容器里的 Claude Code 没有登录，所以用 Claude Code 格式的 hook 事件（SessionStart、PostToolUse、Stop）直接喂给安装好的 hook 脚本。
- 真实浏览器：环境里没有可用的浏览器能访问 localhost，界面是用 jsdom 对着真实服务跑的。

## 第二轮：找负责人（2026-12-14）

在同一个 `payments` 仓库的 develop 上加了 Dave 的「PAY-201 对账管理：对账单列表接口」和 Bob 的「fix: PAY-215 汇率报价四舍五入」，
用升级后的服务（V5 迁移）重新扫描，然后按开发和测试两种身份找人：

| 问法 | 结果 |
|------|------|
| 网站搜「对账管理页面报错了」 | 找 Dave（写了「对账管理」相关的代码），备选 Alice（settlement 维护人） |
| `/who PAY-215`、「汇率报价是谁做的」 | 找 Bob（从提交说明自动建成的 Feature PAY-215 的负责人） |
| `GET /api/reconciliations/42 返回 500` | 指到 ReconciliationController.java 第 7 行，找 Dave |
| 粘贴 FxQuoteService 的报错堆栈 | 指到第一处项目代码，找 Bob |
| MCP `find_owner` | 返回同样的文字，Dave 的飞书账号来自安装时的 `--chat` |

试跑中发现并修复：

| 问题 | 修复 |
|------|------|
| 「我在点结算按钮的时候报错了」去掉问题词后剩下「点结算」，查不到 | 问题描述里名字前的「点、点击、打开、进入、使用」去掉 |
| 业务词、接口和报错查到的都是模块维护人，而不是真正写了那段代码的人 | 新角色"写了这段代码"排在维护人前面；只改过一两次的人不算 |
| 非 Docker 环境默认 POSIX 区域设置下，`FI_CHAT_NAME=企业微信` 变成乱码 | 部署文档写明用 `LANG=C.UTF-8` 运行 |

没修：会话上下文里建议分支名的例子写死了 `FT-123`，在别的工单前缀的项目里不贴切。
同一秒内的两次提交都带同一个工单号时，Feature 名字可能取自后一条提交说明（真实仓库里很少见）。
