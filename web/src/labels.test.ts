import { describe, expect, it } from 'vitest';
import { branchStage, evidenceLines, isPersonalBranch } from './labels';

describe('labels', () => {
  it('treats feature and other branches as personal work', () => {
    expect(isPersonalBranch('FEATURE')).toBe(true);
    expect(isPersonalBranch('OTHER')).toBe(true);
    expect(isPersonalBranch('INTEGRATION')).toBe(false);
    expect(isPersonalBranch('MAIN')).toBe(false);
  });

  it('describes the branch stage', () => {
    expect(branchStage('FEATURE', 3, false)).toBe('个人开发中 · 3 个提交未合入');
    expect(branchStage('FEATURE', 0, false)).toBe('已全部合入集成分支');
    expect(branchStage('INTEGRATION', 0, false)).toBe('共享分支');
    expect(branchStage('FEATURE', 2, true)).toBe('分支已删除');
  });

  it('turns ownership evidence into readable lines', () => {
    const lines = evidenceLines({
      commits: 4,
      linesChanged: 60,
      lastCommitAt: '2026-11-07T12:53:04Z',
      reviews: 2,
      codeowners: { file: '.github/CODEOWNERS', line: 6, pattern: '/limit/' },
      components: { contribution: 1, codeowners: 0, review: 0.5 },
    });
    expect(lines).toEqual([
      '4 次提交，改动 60 行',
      '最近提交 2026-11-07',
      '评审 2 次',
      '.github/CODEOWNERS 第 6 行：/limit/',
      '得分构成：贡献 100% · CODEOWNERS 0% · 评审 50%',
    ]);
  });
});
