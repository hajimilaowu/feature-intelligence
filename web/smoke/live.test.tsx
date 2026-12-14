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

    await userEvent.click(screen.getByRole('tab', { name: '变更通知中心' }));
    expect(await screen.findByText('还没有变更通知。')).toBeInTheDocument();
    expect(await screen.findByText('trade-core')).toBeInTheDocument();
  });
});
