import type { BranchKind, Confirmation, FeatureStatus, Source } from './types';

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
  CODEOWNERS: 'CODEOWNERS',
  REVIEW_TRAILER: '评审记录',
  DEMO_SEED: '演示数据',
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
