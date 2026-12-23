import { describe, expect, it, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import App from './App';
import { localInstallCommand } from './components/LocalInstallCard';
import type { AiSession, ChangeNotification, ChangeView, FeatureDetail, FeatureMap } from './types';

const zhang = { id: 1, name: '张伟', email: 'zhang.wei@demo.local' };
const zhao = { id: 7, name: '赵磊', email: 'zhao.lei@demo.local' };
const huang = { id: 8, name: '黄丽', email: 'huang.li@demo.local' };

const map: FeatureMap = {
  project: { key: 'fintrade', name: '金融交易系统（演示）', description: null },
  stats: { repositories: 3, activeBranches: 12, features: 2, draftFeatures: 1, modules: 10, people: 3, unconfirmedOwners: 4 },
  domains: [
    {
      id: 1,
      name: '交易业务',
      features: [
        {
          key: 'FT-001',
          name: '互换交易',
          description: null,
          status: 'ACTIVE',
          confirmation: 'CONFIRMED',
          owner: { person: zhang, source: 'COMMIT_HISTORY', confirmation: 'INFERRED' },
          branches: [{ repository: 'platform', name: 'feature/FT-001-swap-limit-check', kind: 'FEATURE', exclusiveCommits: 2, deleted: false }],
          modules: ['platform/limit'],
          dependsOn: [],
          dependedBy: [],
        },
      ],
    },
    {
      id: null,
      name: '未归类',
      features: [
        {
          key: 'FT-009',
          name: 'swift mt300 format',
          description: null,
          status: 'DRAFT',
          confirmation: 'INFERRED',
          owner: null,
          branches: [],
          modules: [],
          dependsOn: [],
          dependedBy: [],
        },
      ],
    },
  ],
  modules: [
    {
      id: 10,
      repository: 'platform',
      path: 'limit',
      name: 'limit',
      maintainer: {
        ownershipId: 55,
        person: zhao,
        score: 0.62,
        source: 'COMMIT_HISTORY',
        confirmation: 'INFERRED',
        evidence: { commits: 7, linesChanged: 40 },
      },
      codeowners: [{ ownershipId: 56, person: huang, score: 1, source: 'CODEOWNERS', confirmation: 'INFERRED', evidence: {} }],
      recentModifier: null,
      reviewer: null,
      contributors: [],
      rejected: [],
      features: ['FT-001'],
    },
  ],
  people: [zhang, zhao, huang],
};

const detail: FeatureDetail = {
  feature: {
    id: 1,
    key: 'FT-001',
    name: '互换交易',
    description: '利率互换',
    domainId: 1,
    domainName: '交易业务',
    status: 'ACTIVE',
    ownerPersonId: 1,
    ownerSource: 'COMMIT_HISTORY',
    ownerConfirmation: 'INFERRED',
    requirementVersion: null,
    designVersion: null,
    source: 'DEMO_SEED',
    confirmation: 'CONFIRMED',
    updatedAt: '2026-12-01T00:00:00Z',
    version: 1,
  },
  branches: [
    {
      id: 3,
      repositoryName: 'platform',
      branchName: 'feature/FT-001-swap-limit-check',
      kind: 'FEATURE',
      deleted: false,
      exclusiveCommits: 2,
      lastCommitAt: null,
      source: 'BRANCH_NAME',
      confirmation: 'INFERRED',
    },
  ],
  modules: [],
  dependsOn: [],
  dependedBy: [{ id: 9, featureKey: 'FT-004', featureName: '借贷展期', description: null, source: 'MANUAL', confirmation: 'CONFIRMED' }],
  baselines: [],
};

const session: AiSession = {
  id: 31,
  tool: 'claude-code',
  repository: 'platform',
  branch: 'feature/FT-001-swap-limit-check',
  stage: 'PERSONAL',
  featureKey: 'FT-001',
  featureName: '互换交易',
  personId: 1,
  personName: '张伟',
  model: 'claude-test',
  startedAt: '2026-12-14T09:00:00Z',
  lastEventAt: '2026-12-14T09:30:00Z',
  endedAt: null,
  endReason: null,
  fileEdits: 3,
  files: ['limit/src/LimitCheck.java', 'limit/src/SwapRule.java'],
  modules: ['limit'],
};

const change: ChangeView = {
  eventId: 40,
  kind: 'MERGE',
  status: 'ACTIVE',
  repository: 'platform',
  branch: 'develop',
  sha: 'a034cab9d1e2f3a4b5c6d7e8f9a0b1c2d3e4f5a6',
  title: "Merge branch 'feature/FT-005-rule-engine-dsl' into develop",
  sourceBranch: 'feature/FT-005-rule-engine-dsl',
  author: { id: 6, name: '杨敏', email: 'yang.min@demo.local' },
  committedAt: '2026-12-13T08:00:00Z',
  featureKey: 'FT-005',
  featureName: '规则引擎',
  modules: ['rule-engine'],
  files: 1,
  linesAdded: 12,
  linesDeleted: 0,
  ci: { state: 'FAILURE', checks: [{ name: 'build', state: 'FAILURE', url: null, updatedAt: '2026-12-13T08:10:00Z' }] },
  duplicateOfEventId: null,
  revertsEventId: null,
  notifications: { PENDING: 1 },
};

const notification: ChangeNotification = {
  id: 7,
  status: 'PENDING',
  note: null,
  recipient: { id: 1, name: '张伟', email: 'zhang.wei@demo.local' },
  reasons: [
    {
      kind: 'DEPENDS_ON_CHANGED_FEATURE',
      featureKey: 'FT-001',
      featureName: '互换交易',
      modules: ['rule-engine'],
      files: ['rule-engine/src/main/java/RuleEngine.java'],
      branch: null,
      confirmation: 'CONFIRMED',
      detail: 'FT-001 互换交易 依赖 FT-005 规则引擎',
    },
  ],
  change,
  requirement: null,
  createdAt: '2026-12-13T08:01:00Z',
  updatedAt: '2026-12-13T08:01:00Z',
  version: 3,
};

const requirementNotification: ChangeNotification = {
  ...notification,
  id: 8,
  reasons: [
    {
      kind: 'DEPENDS_ON_CHANGED_REQUIREMENT',
      featureKey: 'FT-001',
      featureName: '互换交易',
      modules: [],
      files: [],
      branch: null,
      confirmation: 'CONFIRMED',
      detail: '你的 FT-001 依赖 FT-005，它的需求变了',
    },
  ],
  change: null,
  requirement: {
    id: 3,
    projectId: 1,
    featureId: 5,
    featureKey: 'FT-005',
    featureName: '规则引擎',
    summary: '规则支持按币种生效',
    reason: '监管要求',
    requestedBy: '产品 王芳',
    requirementVersion: 'v2',
    recordedByPersonId: 2,
    recordedByName: '李娜',
    source: 'HARNESS',
    tool: 'mcp',
    status: 'ACTIVE',
    retractNote: null,
    createdAt: '2026-12-15T08:00:00Z',
    version: 0,
  },
};

const timeline = {
  featureKey: 'FT-001',
  featureName: '互换交易',
  stage: {
    code: 'IN_DEVELOPMENT',
    label: '开发中',
    detail: '1 个分支上有 3 个提交还没合入',
    blockers: '等规则引擎的新接口',
    openImpacts: 1,
    lastActivityAt: '2026-12-15T09:00:00Z',
  },
  events: [
    { at: '2026-12-15T09:00:00Z', kind: 'PROGRESS', title: '估值接口完成', detail: '下一步：补对账', person: '张伟', status: 'BLOCKED', ref: '11' },
    { at: '2026-12-14T09:00:00Z', kind: 'REQUIREMENT', title: '增加提前终止', detail: '原因：客户要求', person: '张伟', status: 'ACTIVE', ref: '4' },
    { at: '2026-12-13T09:00:00Z', kind: 'COMMIT', title: 'FT-001 swap pricing', detail: 'platform · abc1234', person: '张伟', status: null, ref: 'abc1234' },
  ],
};

type Handler = (url: string, init?: RequestInit) => unknown;

function mockFetch(handler: Handler) {
  const calls: { url: string; method: string; headers?: Record<string, string>; body?: string }[] = [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      calls.push({
        url,
        method: init?.method ?? 'GET',
        headers: init?.headers as Record<string, string> | undefined,
        body: typeof init?.body === 'string' ? init.body : undefined,
      });
      let body = handler(url, init);
      if (body === undefined && url === '/api/v1/session') body = { login: 'OFF', user: null, loginUrl: null, logoutUrl: null };
      if (body === undefined) return new Response('{"detail":"not found"}', { status: 404 });
      return new Response(JSON.stringify(body), { status: 200 });
    }),
  );
  return calls;
}

function defaultHandler(url: string, init?: RequestInit): unknown {
  if (url === '/api/v1/projects') return [{ id: 1, key: 'fintrade', name: '金融交易系统（演示）', description: null }];
  if (url === '/api/v1/projects/fintrade/map') return map;
  if (url === '/api/v1/projects/fintrade/features/FT-001') return detail;
  if (url === '/api/v1/projects/fintrade/features/FT-001/timeline') return timeline;
  if (url === '/api/v1/projects/fintrade/feature-stages') return { 'FT-001': timeline.stage };
  if (url === '/api/v1/projects/fintrade/features/FT-001/requirement-changes' && init?.method === 'POST') return {};
  if (url === '/api/v1/projects/fintrade/features?owner=1') return [detail.feature];
  if (url === '/api/v1/projects/fintrade/repositories')
    return [{ id: 1, name: 'platform', integrationBranches: ['develop'], lastScannedAt: '2026-12-14T10:00:00Z' }];
  if (url === '/api/v1/projects/fintrade/harness/sessions?feature=FT-001') return [session];
  if (url === '/api/v1/projects/fintrade/harness/sessions?person=1') return [];
  if (url.startsWith('/api/v1/ownership/')) return {};
  if (url === '/api/v1/projects/fintrade/notifications?recipient=1') return [notification];
  if (url === '/api/v1/projects/fintrade/notifications') return [notification];
  if (url.startsWith('/api/v1/projects/fintrade/changes')) return [change];
  if (url === '/api/v1/projects/fintrade/lookup/examples') return ['谁负责 LimitService', '最近谁改了 limit'];
  if (url === '/api/v1/notifications/7' && init?.method === 'PATCH') {
    const body = JSON.parse(String(init.body));
    return { ...notification, status: body.status, note: body.note ?? null, version: 4 };
  }
  return undefined;
}

async function openMap() {
  await userEvent.click(await screen.findByRole('tab', { name: '项目功能地图' }));
}

const positionAnswer = {
  query: '岗位管理',
  intent: 'OWNER',
  answer: 'platform:org 主要由 赵磊 维护（12 次提交）。',
  targets: [{ kind: 'MODULE', label: 'platform:org', featureKey: null, repository: 'platform', path: 'org', modules: ['platform:org'] }],
  owners: [
    { target: 'platform:org', module: 'platform:org', personId: 7, name: '赵磊', email: 'zhao.lei@demo.local', role: 'MAINTAINER', score: 0.62, confirmation: 'INFERRED', evidence: { commits: 12, linesChanged: 80 } },
  ],
  recentChanges: [],
  dependents: [],
  hints: ['「岗位管理」出现在 platform:org 的 3 个文件和 2 条提交说明里。'],
  contacts: [
    { personId: 7, name: '赵磊', role: 'MAINTAINER', reason: 'platform:org 的主要维护人（12 次提交）', email: 'zhao.lei@demo.local', chatName: '企业微信', chatHandle: 'zhaolei', chatUrl: 'https://work.example/chat?u=zhaolei' },
    { personId: 4, name: '刘洋', role: 'FEATURE_OWNER', reason: '负责 Feature HR-42 岗位管理：岗位列表接口', email: 'liu.yang@demo.local', chatName: '企业微信', chatHandle: null, chatUrl: null },
  ],
  features: [{ key: 'HR-42', name: '岗位管理：岗位列表接口', description: null, status: 'DRAFT', ownerName: '刘洋' }],
};

beforeEach(() => {
  localStorage.clear();
  vi.unstubAllGlobals();
});

describe('App', () => {
  it('offers to generate the demo project when there are no projects', async () => {
    const calls = mockFetch((url) => (url === '/api/v1/projects' ? [] : url === '/api/v1/demo/bootstrap' ? {} : undefined));
    render(<App />);
    await userEvent.click(await screen.findByRole('button', { name: '生成演示项目' }));
    await waitFor(() => expect(calls.some((c) => c.url === '/api/v1/demo/bootstrap' && c.method === 'POST')).toBe(true));
  });

  it('adds repositories found on this computer, shows what failed and offers the AI tool command', async () => {
    let created = false;
    const calls = mockFetch((url, init) => {
      if (url === '/api/v1/session')
        return { login: 'OFF', user: null, loginUrl: null, logoutUrl: null, local: true, demo: false };
      if (url === '/api/v1/projects' && init?.method === 'POST') {
        created = true;
        return { id: 1, key: 'mine', name: '我的项目', description: null };
      }
      if (url === '/api/v1/projects') return created ? [{ id: 1, key: 'mine', name: '我的项目', description: null }] : [];
      if (url.startsWith('/api/v1/local/repositories'))
        return [
          { name: 'pay', path: 'E:\\own\\pay', integrationBranches: ['develop'], registeredIn: null },
          { name: 'broken', path: 'E:\\own\\broken', integrationBranches: ['main'], registeredIn: null },
          { name: 'web', path: 'E:\\own\\web', integrationBranches: ['main'], registeredIn: null },
        ];
      if (url === '/api/v1/projects/mine/repositories' && init?.method === 'POST')
        return JSON.parse(String(init.body)).name === 'broken' ? undefined : {};
      if (url === '/api/v1/projects/mine/repositories')
        return [
          { id: 1, name: 'pay', location: 'E:\\own\\pay', integrationBranches: ['main', 'develop'], lastScannedAt: null, lastScanError: '磁盘读不了' },
        ];
      if (url === '/api/v1/projects/mine/scan') return [{ repositoryId: 1, repositoryName: 'pay', newCommits: 12, error: null }];
      if (url === '/api/v1/projects/mine/map') return { ...map, project: { key: 'mine', name: '我的项目', description: null } };
      return undefined;
    });
    render(<App />);
    await userEvent.type(await screen.findByLabelText('代码所在的文件夹'), 'E:\\own');
    expect(screen.queryByRole('button', { name: '生成演示项目' })).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: '查找仓库' }));
    await userEvent.click(await screen.findByRole('checkbox', { name: /pay/ }));
    await userEvent.click(screen.getByRole('checkbox', { name: /broken/ }));
    const branches = screen.getByLabelText('pay 的集成分支');
    await userEvent.clear(branches);
    await userEvent.type(branches, 'main，develop');
    await userEvent.click(screen.getByRole('button', { name: '添加并扫描（2 个）' }));

    expect(await screen.findByText('已扫描 1 个仓库，新读到 12 次提交。')).toBeInTheDocument();
    expect(screen.getByText('broken：not found')).toBeInTheDocument();
    expect(await screen.findByText('最近一次扫描失败：磁盘读不了')).toBeInTheDocument();
    const posted = calls.filter((c) => c.url === '/api/v1/projects/mine/repositories' && c.method === 'POST');
    expect(posted.map((c) => JSON.parse(c.body!))[0]).toEqual({
      name: 'pay',
      location: 'E:\\own\\pay',
      integrationBranches: ['main', 'develop'],
    });
    expect(posted).toHaveLength(2);
    expect(screen.getByLabelText('安装命令')).toHaveTextContent('--repo "E:\\own\\pay"');
  });

  it('writes the install command for the shell in use', () => {
    const paths = ['E:\\own\\a', 'E:\\own\\b c'];
    expect(localInstallCommand('http://localhost:8080', 'codex', paths, true)).toBe(
      'curl.exe -fsS http://localhost:8080/api/v1/harness/fi-hook.py -o "$HOME\\fi-hook.py"\n' +
        'py "$HOME\\fi-hook.py" install --tool codex --url http://localhost:8080 --repo "E:\\own\\a" --repo "E:\\own\\b c"',
    );
    expect(localInstallCommand('http://x', 'pi', ['/w/a'], false)).toContain('python3 /tmp/fi-hook.py install --tool pi');
  });

  it('shows the feature map grouped by domain with personal work highlighted', async () => {
    mockFetch(defaultHandler);
    render(<App />);
    await openMap();
    const trading = await screen.findByRole('region', { name: '业务域 交易业务' });
    expect(within(trading).getByText('互换交易')).toBeInTheDocument();
    expect(within(trading).getByText('1 个分支在个人开发中（2 个提交未合入）')).toBeInTheDocument();
    const unclassified = screen.getByRole('region', { name: '业务域 未归类' });
    expect(within(unclassified).getByText('草稿')).toBeInTheDocument();
    expect(within(unclassified).getByText('系统推断')).toBeInTheDocument();
  });

  it('shows where every feature stands with what needs attention first', async () => {
    const overview = {
      stageCounts: { IN_DEVELOPMENT: 1, NOT_STARTED: 1 },
      staleDays: 7,
      features: [
        {
          key: 'FT-001', name: '互换交易', domainName: '交易业务', ownerName: '张伟',
          stage: { ...timeline.stage, code: 'IN_DEVELOPMENT', label: '开发中', blockers: '等风控接口' },
          latestProgress: { summary: '估值完成', nextSteps: '补测试', personName: '张伟', at: '2026-12-15T08:00:00Z' },
          activeRequirementChanges: 1,
          latestRequirement: { summary: '保证金改为日终计算', recordedByName: '张伟', at: '2026-12-14T08:00:00Z' },
          attention: ['有卡点：等风控接口'],
        },
        {
          key: 'FT-006', name: '报表', domainName: null, ownerName: null,
          stage: { ...timeline.stage, code: 'NOT_STARTED', label: '未开始', blockers: null },
          latestProgress: null, activeRequirementChanges: 0, latestRequirement: null, attention: [],
        },
      ],
    };
    mockFetch((url, init) => (url === '/api/v1/projects/fintrade/overview' ? overview : defaultHandler(url, init)));
    render(<App />);
    await userEvent.click(await screen.findByRole('tab', { name: '项目进展' }));
    const table = await screen.findByRole('table', { name: '功能进展' });
    expect(within(table).getByText('有卡点：等风控接口')).toBeInTheDocument();
    expect(within(table).getByText('下一步：补测试')).toBeInTheDocument();
    expect(within(table).getByText('保证金改为日终计算')).toBeInTheDocument();

    await userEvent.click(screen.getByRole('button', { name: '需要关注 1' }));
    expect(within(table).queryByText('报表')).not.toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: '未开始 1' }));
    expect(within(table).getByText('报表')).toBeInTheDocument();
    expect(within(table).queryByText('互换交易')).not.toBeInTheDocument();
  });

  it('opens feature details with branch stage and dependents', async () => {
    mockFetch(defaultHandler);
    render(<App />);
    await openMap();
    await userEvent.click(await screen.findByRole('button', { name: 'FT-001 互换交易' }));
    const panel = await screen.findByRole('region', { name: 'FT-001 详情' });
    expect(within(panel).getByText('个人开发中 · 2 个提交未合入')).toBeInTheDocument();
    expect(within(panel).getByText(/FT-004/)).toBeInTheDocument();
  });

  it('lets a user reject an inferred maintainer', async () => {
    const calls = mockFetch(defaultHandler);
    render(<App />);
    await openMap();
    await screen.findByText('赵磊');
    await userEvent.click(screen.getByRole('button', { name: '不是 TA' }));
    await waitFor(() => expect(calls.some((c) => c.url === '/api/v1/ownership/55/reject' && c.method === 'POST')).toBe(true));
  });

  it('shows my features after I pick myself and remembers the choice', async () => {
    mockFetch(defaultHandler);
    render(<App />);
    await userEvent.click(await screen.findByRole('tab', { name: '我的 Feature' }));
    expect(screen.getByText(/选好你自己以后/)).toBeInTheDocument();
    await userEvent.selectOptions(screen.getByRole('combobox', { name: '选择你自己' }), '1');
    const list = await screen.findByRole('list', { name: '我负责的 Feature' });
    expect(within(list).getByText('互换交易')).toBeInTheDocument();
    expect(localStorage.getItem('fi.me')).toBe('1');
  });

  it('shows the modules I maintain, with inferred ones marked', async () => {
    mockFetch((url, init) => (url === '/api/v1/projects/fintrade/features?owner=7' ? [] : defaultHandler(url, init)));
    render(<App />);
    await userEvent.click(await screen.findByRole('tab', { name: '我的 Feature' }));
    await userEvent.selectOptions(screen.getByRole('combobox', { name: '选择你自己' }), '7');
    const section = await screen.findByRole('region', { name: '我维护的模块' });
    expect(within(section).getByText('limit')).toBeInTheDocument();
    expect(within(section).getByText('主要维护人')).toBeInTheDocument();
    expect(within(section).getByText('推断')).toBeInTheDocument();
    expect(within(section).getByText(/涉及 FT-001/)).toBeInTheDocument();
  });

  it('does not show other people\'s AI sessions on a feature', async () => {
    const calls = mockFetch(defaultHandler);
    render(<App />);
    await openMap();
    await userEvent.click(await screen.findByRole('button', { name: 'FT-001 互换交易' }));
    await screen.findByRole('region', { name: 'FT-001 详情' });
    expect(screen.queryByRole('list', { name: '最近的 AI 会话' })).not.toBeInTheDocument();
    expect(calls.some((c) => c.url.includes('/harness/sessions?feature='))).toBe(false);
  });

  it('offers the hook install command on my features when I have no AI sessions yet', async () => {
    mockFetch(defaultHandler);
    render(<App />);
    await userEvent.click(await screen.findByRole('tab', { name: '我的 Feature' }));
    await userEvent.selectOptions(screen.getByRole('combobox', { name: '选择你自己' }), '1');
    const mine = await screen.findByRole('region', { name: '我最近的 AI 会话' });
    expect(await within(mine).findByText(/还没有记录到你的 AI 会话/)).toBeInTheDocument();
    expect(within(mine).getByLabelText('Claude Code 安装命令').textContent).toContain('install --tool claude-code --url http://localhost');
    expect(within(mine).getByText(/\/who 岗位管理/)).toBeInTheDocument();
  });

  it('lists my pending change notifications with the reasons and CI state', async () => {
    mockFetch(defaultHandler);
    localStorage.setItem('fi.me', '1');
    render(<App />);
    await userEvent.click(await screen.findByRole('tab', { name: '变更通知中心' }));
    const list = await screen.findByRole('list', { name: '变更通知' });
    const card = within(list).getByRole('listitem', { name: /通知 Merge branch/ });
    expect(within(card).getByText('你的 Feature 依赖它')).toBeInTheDocument();
    expect(within(card).getByText('CI 失败')).toBeInTheDocument();
    expect(within(card).getByText('FT-001 互换交易 依赖 FT-005 规则引擎')).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: '待处理 1' })).toBeInTheDocument();
    const changes = screen.getByRole('region', { name: '最近合入集成分支的变更' });
    expect(within(changes).getAllByText(/develop/).length).toBeGreaterThan(0);
    expect(within(changes).getByText('1 人，1 条未处理')).toBeInTheDocument();
  });

  it('shows where a feature stands and lets anyone record a requirement change', async () => {
    const calls = mockFetch(defaultHandler);
    render(<App />);
    await openMap();
    const card = await screen.findByRole('button', { name: 'FT-001 互换交易' });
    expect(await within(card).findByText('开发中')).toBeInTheDocument();
    expect(within(card).getByText('有卡点')).toBeInTheDocument();
    await userEvent.click(card);
    const panel = await screen.findByRole('region', { name: 'FT-001 详情' });
    const progress = await within(panel).findByLabelText('进展');
    expect(within(progress).getByText('估值接口完成')).toBeInTheDocument();
    expect(within(progress).getByText('卡点：等规则引擎的新接口')).toBeInTheDocument();
    expect(within(progress).getByText('增加提前终止')).toBeInTheDocument();

    await userEvent.click(within(progress).getByRole('button', { name: '需求变更' }));
    expect(within(progress).queryByText('估值接口完成')).not.toBeInTheDocument();

    await userEvent.click(within(progress).getByRole('button', { name: '记录需求变更' }));
    await userEvent.type(within(progress).getByRole('textbox', { name: /需求改了什么/ }), '支持部分提前终止');
    await userEvent.type(within(progress).getByRole('textbox', { name: '原因' }), '客户要求');
    await userEvent.click(within(progress).getByRole('button', { name: '保存' }));
    await waitFor(() =>
      expect(calls.some((c) => c.url === '/api/v1/projects/fintrade/features/FT-001/requirement-changes' && c.method === 'POST')).toBe(true),
    );
    const post = calls.find((c) => c.url.endsWith('/requirement-changes') && c.method === 'POST')!;
    expect(JSON.parse(post.body ?? '{}')).toEqual({ summary: '支持部分提前终止', reason: '客户要求' });
  });

  it('shows requirement-change notifications next to merged changes', async () => {
    mockFetch((url, init) =>
      url === '/api/v1/projects/fintrade/notifications?recipient=1' || url === '/api/v1/projects/fintrade/notifications'
        ? [requirementNotification, notification]
        : defaultHandler(url, init),
    );
    localStorage.setItem('fi.me', '1');
    render(<App />);
    await userEvent.click(await screen.findByRole('tab', { name: '变更通知中心' }));
    const list = await screen.findByRole('list', { name: '变更通知' });
    const card = within(list).getByRole('listitem', { name: /FT-005 需求变更：规则支持按币种生效/ });
    expect(within(card).getByText('需求变更')).toBeInTheDocument();
    expect(within(card).getByText(/提出人 产品 王芳/)).toBeInTheDocument();
    expect(within(card).queryByRole('button', { name: '建议跑的测试' })).not.toBeInTheDocument();
    expect(within(list).getByRole('listitem', { name: /通知 Merge branch/ })).toBeInTheDocument();
  });

  it('needs a reason to ignore a notification and sends the version it was based on', async () => {
    const calls = mockFetch(defaultHandler);
    localStorage.setItem('fi.me', '1');
    render(<App />);
    await userEvent.click(await screen.findByRole('tab', { name: '变更通知中心' }));
    await screen.findByRole('list', { name: '变更通知' });
    await userEvent.click(screen.getByRole('button', { name: '忽略' }));
    const confirm = screen.getByRole('button', { name: '确认忽略' });
    expect(confirm).toBeDisabled();
    await userEvent.type(screen.getByRole('textbox', { name: /忽略原因/ }), '互换不使用新的 DSL');
    await userEvent.click(confirm);
    await waitFor(() => expect(calls.some((c) => c.url === '/api/v1/notifications/7' && c.method === 'PATCH')).toBe(true));
    const patch = calls.find((c) => c.method === 'PATCH')!;
    expect(patch.headers?.['If-Match']).toBe('3');
    expect(JSON.parse(patch.body ?? '{}')).toEqual({ status: 'IGNORED', note: '互换不使用新的 DSL', actorPersonId: 1 });
    expect(await screen.findByRole('tab', { name: '已忽略 1' })).toBeInTheDocument();
  });

  it('asks people to sign in when the server uses company login', async () => {
    const calls = mockFetch((url) =>
      url === '/api/v1/session'
        ? { login: 'OIDC', user: null, loginUrl: '/oauth2/authorization/oidc', logoutUrl: '/logout' }
        : undefined,
    );
    render(<App />);
    const link = await screen.findByRole('link', { name: '用公司账号登录' });
    expect(link).toHaveAttribute('href', '/oauth2/authorization/oidc');
    // Nothing else is requested before signing in.
    expect(calls.map((c) => c.url)).toEqual(['/api/v1/session']);
  });

  it('says why the last company login failed instead of an error page', async () => {
    window.history.pushState({}, '', '/?login_error=invalid_client');
    mockFetch((url) =>
      url === '/api/v1/session'
        ? { login: 'OIDC', user: null, loginUrl: '/oauth2/authorization/oidc', logoutUrl: '/logout' }
        : undefined,
    );
    render(<App />);
    expect(await screen.findByText(/系统的登录配置不对/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: '用公司账号登录' })).toBeInTheDocument();
    window.history.pushState({}, '', '/');
  });

  it('uses the signed-in person instead of a picker and sends the CSRF token on changes', async () => {
    document.cookie = 'XSRF-TOKEN=csrf-123';
    const calls = mockFetch((url, init) => {
      if (url === '/api/v1/session')
        return {
          login: 'OIDC',
          user: { subject: 's1', name: '张伟', email: 'zhang.wei@demo.local' },
          loginUrl: '/oauth2/authorization/oidc',
          logoutUrl: '/logout',
        };
      if (url === '/api/v1/projects/fintrade/me')
        return { id: 1, projectId: 1, displayName: '张伟', primaryEmail: 'zhang.wei@demo.local', emails: [] };
      return defaultHandler(url, init);
    });
    render(<App />);
    expect(await screen.findByText('退出')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('tab', { name: '我的 Feature' }));
    expect(await screen.findByRole('list', { name: '我负责的 Feature' })).toBeInTheDocument();
    expect(screen.queryByRole('combobox', { name: '选择你自己' })).not.toBeInTheDocument();

    await userEvent.click(screen.getByRole('tab', { name: '变更通知中心' }));
    await screen.findByRole('list', { name: '变更通知' });
    await userEvent.click(screen.getByRole('button', { name: '开始处理' }));
    await waitFor(() => expect(calls.some((c) => c.method === 'PATCH')).toBe(true));
    expect(calls.find((c) => c.method === 'PATCH')!.headers?.['X-XSRF-TOKEN']).toBe('csrf-123');
    expect(calls.filter((c) => c.method === 'GET').every((c) => c.headers?.['X-XSRF-TOKEN'] === undefined)).toBe(true);
    document.cookie = 'XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT';
  });

  it('lets a signed-in person make their own token for their AI tools', async () => {
    const calls = mockFetch((url, init) => {
      if (url === '/api/v1/session')
        return {
          login: 'OIDC',
          user: { subject: 's1', name: '张伟', email: 'zhang.wei@demo.local' },
          loginUrl: '/oauth2/authorization/oidc',
          logoutUrl: '/logout',
        };
      if (url === '/api/v1/projects/fintrade/me')
        return { id: 1, projectId: 1, displayName: '张伟', primaryEmail: 'zhang.wei@demo.local', emails: [] };
      if (url === '/api/v1/me/tokens' && init?.method === 'POST')
        return { info: { id: 9, name: 'AI 工具', ownerEmail: 'zhang.wei@demo.local', createdAt: '2026-12-16T00:00:00Z' }, token: 'fi_personal123' };
      return defaultHandler(url, init);
    });
    render(<App />);
    await userEvent.click(await screen.findByRole('tab', { name: '我的 Feature' }));
    await userEvent.click(await screen.findByRole('button', { name: '生成我的个人令牌' }));
    await waitFor(() => expect(screen.getByLabelText('Claude Code 安装命令').textContent).toContain('FI_TOKEN=fi_personal123'));
    expect(calls.some((c) => c.url === '/api/v1/me/tokens' && c.method === 'POST')).toBe(true);
    expect(screen.getByText(/令牌只显示这一次/)).toBeInTheDocument();
  });

  it('shows others\' notifications to a signed-in person without letting them handle them', async () => {
    mockFetch((url, init) => {
      if (url === '/api/v1/session')
        return { login: 'OIDC', user: { subject: 's2', name: '新同事', email: 'new@demo.local' }, loginUrl: '/x', logoutUrl: '/logout' };
      if (url === '/api/v1/projects/fintrade/me') return undefined; // no commits with this email yet
      return defaultHandler(url, init);
    });
    render(<App />);
    await userEvent.click(await screen.findByRole('tab', { name: '变更通知中心' }));
    await screen.findByRole('list', { name: '变更通知' });
    expect(screen.getByText(/还没有出现在这个项目的提交里/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: '开始处理' })).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: '查看记录' })).toBeInTheDocument();
  });

  it('opens on one search box and answers who to message about a business name', async () => {
    const calls = mockFetch((url, init) => {
      if (url === '/api/v1/projects/fintrade/lookup' && init?.method === 'POST') return positionAnswer;
      return defaultHandler(url, init);
    });
    render(<App />);
    expect(await screen.findByRole('tab', { name: '找负责人' })).toHaveAttribute('aria-selected', 'true');
    const box = await screen.findByRole('search');
    await userEvent.type(within(box).getByRole('textbox', { name: '要查找的功能、名称或报错' }), '岗位管理');
    await userEvent.click(within(box).getByRole('button', { name: '查找' }));

    const result = await screen.findByLabelText('查找结果');
    const primary = within(result).getByLabelText('找 TA：赵磊');
    expect(within(primary).getByText(/platform:org 的主要维护人/)).toBeInTheDocument();
    expect(within(primary).getByText('zhaolei')).toBeInTheDocument();
    expect(within(primary).getByRole('link', { name: '在企业微信里私信' })).toHaveAttribute(
      'href',
      'https://work.example/chat?u=zhaolei',
    );
    expect(within(primary).getByRole('link', { name: 'zhao.lei@demo.local' })).toHaveAttribute('href', 'mailto:zhao.lei@demo.local');
    const backup = within(result).getByLabelText('TA 不在时找：刘洋');
    expect(within(backup).getByText('还没填企业微信账号')).toBeInTheDocument();
    expect(within(backup).queryByRole('link', { name: /私信/ })).not.toBeInTheDocument();
    expect(within(result).getByText('岗位管理：岗位列表接口')).toBeInTheDocument();
    expect(within(result).getByText(/出现在 platform:org/)).toBeInTheDocument();
    expect(within(result).getByText('为什么是 TA？查看全部依据')).toBeInTheDocument();

    const post = calls.find((c) => c.url === '/api/v1/projects/fintrade/lookup')!;
    expect(post.method).toBe('POST');
    expect(JSON.parse(post.body ?? '{}')).toEqual({ q: '岗位管理' });
  });

  it('lets anyone teach a business word the search did not know, then searches again', async () => {
    let taught = false;
    const empty = { ...positionAnswer, query: '汇率报价谁负责？', answer: null, targets: [], contacts: [], features: [], hints: ['没有找到「汇率报价」。'] };
    const calls = mockFetch((url, init) => {
      if (url === '/api/v1/projects/fintrade/lookup') return taught ? { ...positionAnswer, query: '汇率报价谁负责？' } : empty;
      if (url === '/api/v1/projects/fintrade/glossary' && init?.method === 'POST') {
        taught = true;
        const body = JSON.parse(String(init.body));
        return { id: 3, term: body.term, kind: 'MODULE', target: 'platform:fx-quote', targetName: 'fx-quote', moduleId: 9, featureId: null, createdByName: null, createdAt: '2026-12-16T08:00:00Z' };
      }
      if (url === '/api/v1/projects/fintrade/glossary') return [];
      return defaultHandler(url, init);
    });
    render(<App />);
    const box = await screen.findByRole('search');
    await userEvent.type(within(box).getByRole('textbox', { name: '要查找的功能、名称或报错' }), '汇率报价谁负责？{Enter}');
    const result = await screen.findByLabelText('查找结果');
    await userEvent.click(within(result).getByRole('button', { name: '把它加入业务词表' }));

    const panel = await screen.findByLabelText('业务词表');
    expect(within(panel).getByRole('textbox', { name: '业务叫法' })).toHaveValue('汇率报价');
    await userEvent.type(within(panel).getByRole('textbox', { name: '对应的模块或 Feature' }), 'fx-quote');
    await userEvent.click(within(panel).getByRole('button', { name: '加入词表' }));

    expect(await within(panel).findByText('汇率报价')).toBeInTheDocument();
    const post = calls.find((c) => c.url === '/api/v1/projects/fintrade/glossary' && c.method === 'POST')!;
    expect(JSON.parse(post.body ?? '{}')).toEqual({ term: '汇率报价', target: 'fx-quote' });
    expect(await screen.findByLabelText('找 TA：赵磊')).toBeInTheDocument();
  });

  it('never turns a configured chat link into script', async () => {
    mockFetch((url, init) => {
      if (url === '/api/v1/projects/fintrade/lookup')
        return { ...positionAnswer, contacts: [{ ...positionAnswer.contacts[0], chatUrl: 'javascript:alert(1)' }] };
      return defaultHandler(url, init);
    });
    render(<App />);
    const box = await screen.findByRole('search');
    await userEvent.type(within(box).getByRole('textbox', { name: '要查找的功能、名称或报错' }), '岗位管理{Enter}');
    const result = await screen.findByLabelText('查找结果');
    expect(within(result).queryByRole('link', { name: /私信/ })).not.toBeInTheDocument();
    expect(within(result).getByText('zhaolei')).toBeInTheDocument();
  });

  it('offers example questions taken from the project itself', async () => {
    const calls = mockFetch(defaultHandler);
    render(<App />);
    const box = await screen.findByRole('search');
    const section = box.closest('section')!;
    await userEvent.click(await within(section).findByRole('button', { name: '最近谁改了 limit' }));
    await waitFor(() =>
      expect(calls.some((c) => c.url === '/api/v1/projects/fintrade/lookup' && c.body === JSON.stringify({ q: '最近谁改了 limit' }))).toBe(true),
    );
    expect(within(section).queryByRole('button', { name: '谁依赖 FT-006' })).not.toBeInTheDocument();
  });

  it('lets me set my own work-chat handle so colleagues can message me', async () => {
    const calls = mockFetch((url, init) => {
      if (url === '/api/v1/contact') return { chatName: '企业微信' };
      if (url === '/api/v1/projects/fintrade/people')
        return [{ id: 1, projectId: 1, displayName: '张伟', primaryEmail: 'zhang.wei@demo.local', emails: [], chatHandle: 'old' }];
      if (url === '/api/v1/projects/fintrade/people/1/contact' && init?.method === 'PUT')
        return { id: 1, projectId: 1, displayName: '张伟', primaryEmail: 'zhang.wei@demo.local', emails: [], chatHandle: 'zhangwei' };
      return defaultHandler(url, init);
    });
    localStorage.setItem('fi.me', '1');
    render(<App />);
    await userEvent.click(await screen.findByRole('tab', { name: '我的 Feature' }));
    const card = await screen.findByRole('region', { name: '让同事找得到你' });
    const input = await within(card).findByRole('textbox', { name: /我的企业微信账号/ });
    await waitFor(() => expect(input).toHaveValue('old'));
    await userEvent.clear(input);
    await userEvent.type(input, 'zhangwei');
    await userEvent.click(within(card).getByRole('button', { name: '保存' }));
    expect(await within(card).findByText('已保存')).toBeInTheDocument();
    const put = calls.find((c) => c.method === 'PUT')!;
    expect(JSON.parse(put.body ?? '{}')).toEqual({ chatHandle: 'zhangwei' });
  });

  it('suggests which tests to run for a change, with a command to run them', async () => {
    mockFetch((url, init) => {
      if (url === `/api/v1/changes/${change.eventId}/tests`)
        return {
          eventId: change.eventId,
          repository: 'platform',
          sha: change.sha,
          title: change.title,
          tests: [
            { repository: 'platform', path: 'limit/src/test/java/LimitServiceTest.java', module: 'platform:limit', name: 'LimitServiceTest', score: 100, reasons: [{ kind: 'CHANGED_IN_THIS_CHANGE', detail: '这次变更改了这个测试' }] },
            { repository: 'trade-core', path: 'lending/src/test/java/LendingServiceTest.java', module: 'trade-core:lending', name: 'LendingServiceTest', score: 30, reasons: [{ kind: 'DEPENDENT_FEATURE', detail: 'FT-004 拆借 依赖 FT-008 额度' }] },
          ],
          commands: [{ repository: 'platform', module: 'platform:limit', command: 'mvn -pl limit test -Dtest=LimitServiceTest -Dsurefire.failIfNoSpecifiedTests=false' }],
          notes: [],
        };
      return defaultHandler(url, init);
    });
    localStorage.setItem('fi.me', '1');
    render(<App />);
    await userEvent.click(await screen.findByRole('tab', { name: '变更通知中心' }));
    const list = await screen.findByRole('list', { name: '变更通知' });
    const card = within(list).getByRole('listitem', { name: /通知 Merge branch/ });
    await userEvent.click(within(card).getByRole('button', { name: '建议跑的测试' }));
    const plan = await within(card).findByLabelText('建议跑的测试');
    expect(within(plan).getByText('LimitServiceTest')).toBeInTheDocument();
    expect(within(plan).getByText('本次改了它')).toBeInTheDocument();
    expect(within(plan).getByText('下游 Feature')).toBeInTheDocument();
    expect(within(plan).getByLabelText('运行 platform:limit 的测试')).toHaveTextContent('mvn -pl limit test -Dtest=LimitServiceTest');
  });
});
