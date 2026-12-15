import { beforeAll, describe, expect, it, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import App from '../src/App';

const base = process.env.FI_SMOKE_URL;

beforeAll(() => {
  if (!base) throw new Error('Set FI_SMOKE_URL to the running server, e.g. http://localhost:8080');
  const realFetch = globalThis.fetch;
  vi.stubGlobal('fetch', (url: string, init?: RequestInit) => realFetch(base + url, init));
});

describe('live smoke test against the demo project', () => {
  it('renders the three pages with real data', async () => {
    render(<App />);
    await userEvent.click(await screen.findByRole('tab', { name: '项目功能地图' }, { timeout: 10000 }));
    const trading = await screen.findByRole('region', { name: '业务域 交易业务' }, { timeout: 10000 });
    expect(within(trading).getByRole('button', { name: /FT-001/ })).toBeInTheDocument();
    expect(screen.getByRole('region', { name: '业务域 未归类' })).toHaveTextContent('FT-009');
    expect(screen.getAllByText('赵磊').length).toBeGreaterThan(0);

    await userEvent.click(within(trading).getByRole('button', { name: /FT-001/ }));
    const panel = await screen.findByRole('region', { name: /FT-001 .*详情|FT-001 详情/ });
    expect(within(panel).getByText(/feature\/FT-001-swap-trade-v2/)).toBeInTheDocument();
    expect(within(panel).getAllByText(/个人开发中/).length).toBeGreaterThan(0);

    await userEvent.click(screen.getByRole('tab', { name: '我的 Feature' }));
    const picker = screen.getByRole('combobox', { name: '选择你自己' });
    const zhang = within(picker).getByRole('option', { name: /zhang\.wei@demo\.local/ }) as HTMLOptionElement;
    await userEvent.selectOptions(picker, zhang.value);
    expect(await screen.findByRole('list', { name: '我负责的 Feature' })).toBeInTheDocument();
    const myAi = screen.getByRole('region', { name: '我最近的 AI 会话' });
    expect(within(myAi).getByLabelText('Claude Code 安装命令')).toHaveTextContent('/api/v1/harness/fi-hook.py');
    if (process.env.FI_SMOKE_EXPECT_SESSIONS) {
      const sessions = await within(myAi).findByRole('list', { name: '最近的 AI 会话' });
      expect(within(sessions).getAllByText(/Claude Code|Codex/).length).toBeGreaterThan(0);
    }

    // Notification center, still as zhang.wei: the rule engine merge waits for him; the reverted limit change was
    // closed by the system. Claim it and put it back so the smoke test can run again.
    await userEvent.click(screen.getByRole('tab', { name: '变更通知中心' }));
    const pending = await screen.findByRole('list', { name: '变更通知' }, { timeout: 10000 });
    const merge = within(pending).getByRole('listitem', { name: /FT-005-rule-engine-dsl/ });
    expect(within(merge).getByText('你的 Feature 依赖它')).toBeInTheDocument();
    expect(within(merge).getByText('CI 通过')).toBeInTheDocument();
    await userEvent.click(within(merge).getByRole('button', { name: '开始处理' }));
    await userEvent.click(await screen.findByRole('tab', { name: /^处理中 [1-9]/ }));
    const claimed = within(await screen.findByRole('list', { name: '变更通知' })).getByRole('listitem', {
      name: /FT-005-rule-engine-dsl/,
    });
    await userEvent.click(within(claimed).getByRole('button', { name: '放回待处理' }));
    await userEvent.click(await screen.findByRole('tab', { name: /^已解决 / }));
    expect(await screen.findByText(/原变更已被回滚/)).toBeInTheDocument();

    const changes = screen.getByRole('region', { name: '最近合入集成分支的变更' });
    expect(await within(changes).findByText('合入（已回滚）')).toBeInTheDocument();
    expect(within(changes).getByText('CI 失败')).toBeInTheDocument();
    expect(within(changes).getAllByText('trade-core').length).toBeGreaterThan(0);
  });

  it('finds who to message from a tester\'s plain words, and from a class name', async () => {
    render(<App />);
    const box = await screen.findByRole('search', undefined, { timeout: 10000 });
    const input = within(box).getByRole('textbox', { name: '要查找的功能、名称或报错' });
    await userEvent.type(input, '额度管理页面报错了');
    await userEvent.click(within(box).getByRole('button', { name: '查找' }));
    let result = await screen.findByLabelText('查找结果', undefined, { timeout: 10000 });
    const owner = within(result).getByLabelText('找 TA：黄丽');
    expect(owner).toHaveTextContent('huang.li');
    expect(within(owner).getByRole('link', { name: 'huang.li@demo.local' })).toBeInTheDocument();
    if (process.env.FI_SMOKE_EXPECT_CHAT_URL) {
      expect(within(owner).getByRole('link', { name: /私信/ }).getAttribute('href')).toContain('huang.li');
    }
    expect(within(result).getByText('额度')).toBeInTheDocument();

    await userEvent.clear(input);
    await userEvent.type(input, '谁负责 TradeLedgerService');
    await userEvent.click(within(box).getByRole('button', { name: '查找' }));
    result = await screen.findByLabelText('查找结果', undefined, { timeout: 10000 });
    expect(await within(result).findByLabelText('找 TA：李娜', undefined, { timeout: 10000 })).toBeInTheDocument();

    await userEvent.click(screen.getByRole('tab', { name: '变更通知中心' }));
    const changes = await screen.findByRole('region', { name: '最近合入集成分支的变更' }, { timeout: 10000 });
    const row = (await within(changes).findAllByRole('row')).find((r) => {
      const text = r.textContent ?? '';
      return /Release limit on early termination/.test(text) && !/Revert/.test(text);
    });
    expect(row).toBeDefined();
    await userEvent.click(within(row!).getByRole('button', { name: '建议跑的测试' }));
    const plan = await screen.findByLabelText('建议跑的测试', undefined, { timeout: 10000 });
    expect(plan).toHaveTextContent('LimitServiceTest');
    expect(within(plan).getByLabelText('运行 platform:limit 的测试')).toHaveTextContent(/mvn -pl limit test -Dtest=\S*LimitServiceTest/);
  });
});
