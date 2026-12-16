# 开发进度、需求变更和功能时间线

日期：2026-12-16

目标：每个人的 AI 记下自己的开发进度和需求变更，别人的改动影响也记在同一条线上，谁都能一眼看清一个功能进展到哪了，
不用在群里问，也没有人需要填表。

## 1. AI 记录开发进度

AI 会话开始时的上下文里写明：完成一段有意义的工作后（或开发者准备结束时），用 `record_progress` 写一条简短进度。

| 字段 | 内容 |
| --- | --- |
| summary（必填） | 做完了什么，一到三句 |
| next_steps | 下一步 |
| blockers | 卡在哪里、在等谁 |
| decisions | 做了哪些关键决定 |

- 进度挂在当前分支的 Feature 和本人（git 邮箱）上。分支还没被系统认识时先按分支和邮箱记下，下一次扫描自动补关联。
- 下一次会话（换一个 AI 工具也一样）开始时，上下文里会带上最近 3 条进度，AI 接着上次继续。
- 只存 AI 写的摘要，不存提示词、回复和对话原文。
- 终端：`fi-hook.py progress "对账单列表接口完成" --next "补分页" --blockers "等 fx-quote 的新字段"`

## 2. 需求变更记录

- 开发者在 AI 里说"需求变了"，AI 先和开发者确认措辞，再用 `record_requirement_change` 记录：改了什么、原因、谁提的、新的需求版本。
  默认记到当前分支的 Feature，也可以指定 `feature_key`。
- 产品、测试也可以在网页上记录：功能地图里点开 Feature →「进展」→「记录需求变更」。
- 填了需求版本时，Feature 的需求版本自动更新。
- 记录后通知：依赖这个 Feature 的其他 Feature 负责人，以及这个 Feature 的负责人（如果不是本人记录的）。
  通知和合入变更的通知走同一套流程（待处理、处理中、已解决、已忽略），会话开始时同样会提醒，`/impacts` 同样能查看和处理。
- 记错了可以撤回（记录人或 Feature 负责人，必须写原因），记录保留，显示为已撤回。
- 会话上下文会带上最近 3 条有效的需求变更，AI 写代码时以它们为准。

## 3. 功能时间线和阶段

网页上点开任意 Feature，「进展」里按时间倒序列出：

| 类型 | 来源 |
| --- | --- |
| 进度 | AI 写的进度（带卡点、决定） |
| 需求变更 | AI 或网页记录的需求变更（含已撤回的） |
| 合入 | 合入集成分支的变更（含已回滚标记） |
| 上游影响 | 别人的变更影响到这个 Feature 的通知，以及处理状态 |
| 提交 | 提交说明里带 Feature 编号的提交，和分支上还没合入的提交 |

AI 会话本身不放进时间线：那是开发者自己的工作记录，不对别人展示。

阶段由系统推算，不用人维护：

| 阶段 | 条件 |
| --- | --- |
| 未开始 | 没有分支，或分支上还没有提交和进度 |
| 开发中 | 分支上有未合入的提交，或已经有进度记录 |
| 部分合入 | 已经合入过集成分支，但还有分支有未合入的提交 |
| 已合入集成分支 | 合入过，且所有分支都没有未合入的提交 |
| 已发布 | 在上一条的基础上，所有（未回滚的）合入都已经进了 main/master 或发布分支（`release/…`），每次扫描自动检查 |
| 已完成 / 已归档 | 负责人手动标记，优先于推算 |

最新一条进度里写了卡点时，地图卡片上显示「有卡点」；还有未处理的上游影响时也会提示。

## 接口

| 方法 | 地址 | 说明 |
| --- | --- | --- |
| POST | `/api/v1/harness/progress` | AI 工具写进度（API 令牌） |
| POST | `/api/v1/harness/requirement-changes` | AI 工具记录需求变更（API 令牌） |
| GET | `/api/v1/projects/{key}/features/{feature}/timeline` | 时间线和阶段 |
| GET | `/api/v1/projects/{key}/feature-stages` | 项目里每个 Feature 的阶段 |
| GET / POST | `/api/v1/projects/{key}/features/{feature}/requirement-changes` | 查看、网页记录需求变更 |
| POST | `/api/v1/requirement-changes/{id}/retract` | 撤回（写原因） |
| GET | `/api/v1/projects/{key}/features/{feature}/progress` | 进度列表 |

## 升级

数据库迁移 `V6__progress_requirements.sql` 自动执行。开发者重新运行一次 `fi-hook.py install` 拿到 0.7.0 的脚本，
AI 工具里就有 `record_progress` 和 `record_requirement_change` 两个工具。

## 还没做

- 进度和需求变更的全文搜索、按人汇总的周报。
- 通过 cherry-pick 进入 main 的改动不算已发布（只认能从 main 或发布分支走到的提交）。
