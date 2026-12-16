import type { BranchKind, CiState, Confirmation, FeatureStatus, NotificationStatus, Source } from './types';

export const statusLabel: Record<FeatureStatus, string> = {
  DRAFT: '草稿',
  ACTIVE: '进行中',
  DONE: '已完成',
  ARCHIVED: '已归档',
};

export const confirmationLabel: Record<Confirmation, string> = {
  INFERRED: '系统推断',
  CONFIRMED: '已确认',
  REJECTED: '已否认',
};

export const sourceLabel: Record<Source, string> = {
  MANUAL: '人工维护',
  GIT: 'Git',
  BRANCH_NAME: '分支名',
  COMMIT_HISTORY: '提交历史',
  COMMIT_MESSAGE: '提交说明里的工单号',
  CODEOWNERS: 'CODEOWNERS',
  REVIEW_TRAILER: '评审记录',
  DEMO_SEED: '演示数据',
  HARNESS: 'AI 工具',
};

export const branchKindLabel: Record<BranchKind, string> = {
  MAIN: '主分支',
  INTEGRATION: '集成分支',
  FEATURE: '功能分支',
  RELEASE: '发布分支',
  OTHER: '其他分支',
};

/** Personal work (feature/other branches) is only visible to its owner; shared branches affect everyone. */
export function isPersonalBranch(kind: BranchKind): boolean {
  return kind === 'FEATURE' || kind === 'OTHER';
}

export function branchStage(kind: BranchKind, exclusiveCommits: number, deleted: boolean): string {
  if (deleted) return '分支已删除';
  if (!isPersonalBranch(kind)) return '共享分支';
  return exclusiveCommits > 0 ? `个人开发中 · ${exclusiveCommits} 个提交未合入` : '已全部合入集成分支';
}

export function percent(score: number): string {
  return `${Math.round(score * 100)}%`;
}

/** Human-readable lines for an ownership evidence map. */
export function evidenceLines(evidence: Record<string, unknown>): string[] {
  const lines: string[] = [];
  if (typeof evidence.commits === 'number') {
    lines.push(`${evidence.commits} 次提交，改动 ${evidence.linesChanged ?? 0} 行`);
  }
  if (typeof evidence.lastCommitAt === 'string') {
    lines.push(`最近提交 ${evidence.lastCommitAt.slice(0, 10)}`);
  }
  if (typeof evidence.reviews === 'number') {
    lines.push(`评审 ${evidence.reviews} 次`);
  }
  const co = evidence.codeowners as { file?: string; line?: number; pattern?: string } | undefined;
  if (co && typeof co === 'object') {
    lines.push(`${co.file} 第 ${co.line} 行：${co.pattern}`);
  }
  const components = evidence.components as Record<string, number> | undefined;
  if (components) {
    lines.push(
      `得分构成：贡献 ${percent(components.contribution ?? 0)} · CODEOWNERS ${percent(components.codeowners ?? 0)} · 评审 ${percent(components.review ?? 0)}`,
    );
  }
  return lines;
}

export const notificationStatusLabel: Record<NotificationStatus, string> = {
  PENDING: '待处理',
  IN_PROGRESS: '处理中',
  RESOLVED: '已解决',
  IGNORED: '已忽略',
};

export const ciLabel: Record<CiState, string> = {
  SUCCESS: 'CI 通过',
  FAILURE: 'CI 失败',
  PENDING: 'CI 运行中',
  UNKNOWN: '无 CI 结果',
};

export const reasonLabel: Record<string, string> = {
  OWNS_CHANGED_FEATURE: '你负责这个 Feature',
  DEPENDS_ON_CHANGED_FEATURE: '你的 Feature 依赖它',
  SHARES_MODULE: '你的 Feature 用到同一模块',
  MODULE_MAINTAINER: '你维护这个模块',
  BRANCH_OVERLAP: '你的分支改了同一模块',
  HANDLED_CHANGE_REVERTED: '你处理过的变更被回滚',
  YOUR_CHANGE_REVERTED: '你的合入被回滚',
  DEPENDS_ON_CHANGED_REQUIREMENT: '你的 Feature 依赖它',
  OWNS_FEATURE_REQUIREMENT_CHANGED: '你负责这个 Feature',
};

export const timelineKindLabel: Record<string, string> = {
  COMMIT: '提交',
  MERGE: '合入',
  PROGRESS: '进度',
  REQUIREMENT: '需求变更',
  IMPACT: '上游影响',
};

export function changeKindLabel(kind: string, status: string): string {
  if (kind === 'REVERT') return '回滚';
  if (kind === 'DUPLICATE') return '重复合入';
  return status === 'REVERTED' ? '合入（已回滚）' : '合入';
}

/** "2026-12-14 09:30" in the viewer's time zone. */
export function shortTime(iso: string): string {
  const d = new Date(iso);
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

export const lookupRoleLabel: Record<string, string> = {
  FEATURE_OWNER: 'Feature 负责人',
  TICKET_AUTHOR: '做过这个工单',
  CODE_AUTHOR: '写了这段代码',
  MAINTAINER: '维护人',
  CODEOWNER: 'CODEOWNERS',
  CONTRIBUTOR: '主要贡献者',
  RECENT_MODIFIER: '最近修改人',
};

export const dependentRelationLabel: Record<string, string> = {
  DEPENDS_ON_TARGET: '依赖它',
  USES_MODULE: '使用这个模块',
  TARGET_DEPENDS_ON: '它依赖',
};

export const testReasonLabel: Record<string, string> = {
  CHANGED_IN_THIS_CHANGE: '本次改了它',
  TESTS_CHANGED_CLASS: '同名测试',
  CO_CHANGED: '经常一起改',
  SAME_MODULE: '同一模块',
  DEPENDENT_FEATURE: '下游 Feature',
};
