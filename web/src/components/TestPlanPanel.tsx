import { useEffect, useState } from 'react';
import { api } from '../api';
import type { TestPlan } from '../types';
import { testReasonLabel } from '../labels';

/** Tests worth running for one integration change, with the reason for each. */
export function TestPlanPanel({ eventId }: { eventId: number }) {
  const [plan, setPlan] = useState<TestPlan | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    api
      .testPlan(eventId)
      .then(setPlan)
      .catch((e: Error) => setError(e.message));
  }, [eventId]);

  if (error) return <p className="error">{error}</p>;
  if (!plan) return <p className="muted">正在分析相关测试…</p>;
  return (
    <div className="test-plan" aria-label="建议跑的测试">
      {plan.tests.length > 0 && (
        <ol>
          {plan.tests.slice(0, 12).map((t) => (
            <li key={`${t.repository}:${t.path}`}>
              <strong>{t.name}</strong> <span className="muted">{t.module ?? t.repository}</span>{' '}
              {t.reasons.map((r) => (
                <span key={r.kind} className="badge reason" title={r.detail}>
                  {testReasonLabel[r.kind] ?? r.kind}
                </span>
              ))}
              <div className="muted files">{t.reasons[0]?.detail}</div>
            </li>
          ))}
        </ol>
      )}
      {plan.tests.length > 12 && <p className="muted">另有 {plan.tests.length - 12} 个相关性较低的测试。</p>}
      {plan.commands.length > 0 && (
        <>
          <div className="muted">在对应仓库里运行：</div>
          {plan.commands.map((c) => (
            <pre key={c.module} aria-label={`运行 ${c.module} 的测试`}>
              <span className="muted"># {c.repository}</span>
              {'\n'}
              {c.command}
            </pre>
          ))}
        </>
      )}
      {plan.notes.map((n) => (
        <p key={n} className="muted">
          {n}
        </p>
      ))}
    </div>
  );
}
