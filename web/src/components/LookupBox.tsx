import { useEffect, useState, type FormEvent } from 'react';
import { api } from '../api';
import type { LookupResult } from '../types';
import { confirmationLabel, dependentRelationLabel, evidenceLines, lookupRoleLabel, shortTime } from '../labels';

/** Ask who owns, who changed or what depends on a feature, module, file or class; every answer shows its evidence. */
export function LookupBox({ project }: { project: string }) {
  const [q, setQ] = useState('');
  const [result, setResult] = useState<LookupResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  // Examples come from this project's own features, modules and classes, so each one gives an answer here.
  const [examples, setExamples] = useState<string[]>([]);

  useEffect(() => {
    let live = true;
    setExamples([]);
    api
      .lookupExamples(project)
      .then((xs) => live && setExamples(Array.isArray(xs) ? xs : []))
      .catch(() => live && setExamples([]));
    return () => {
      live = false;
    };
  }, [project]);

  const ask = (question: string) => {
    const text = question.trim();
    if (!text) return;
    setQ(text);
    setBusy(true);
    setError(null);
    api
      .lookup(project, text)
      .then(setResult)
      .catch((e: Error) => setError(e.message))
      .finally(() => setBusy(false));
  };

  const submit = (e: FormEvent) => {
    e.preventDefault();
    ask(q);
  };

  return (
    <section className="lookup" aria-label="找负责人和知识">
      <form onSubmit={submit} className="lookup-form" role="search">
        <input
          value={q}
          onChange={(e) => setQ(e.target.value)}
          placeholder="问一句：谁负责某个类？最近谁改了某个模块？谁依赖某个 Feature？"
          aria-label="问一个问题"
          maxLength={200}
        />
        <button type="submit" disabled={busy || q.trim() === ''}>
          {busy ? '查找中…' : '查找'}
        </button>
        {result && (
          <button type="button" className="secondary" onClick={() => setResult(null)}>
            收起
          </button>
        )}
      </form>
      {!result && examples.length > 0 && (
        <p className="muted examples">
          例如：
          {examples.map((x) => (
            <button key={x} type="button" className="link" onClick={() => ask(x)}>
              {x}
            </button>
          ))}
        </p>
      )}
      {error && <p className="error">{error}</p>}
      {result && <LookupAnswer result={result} />}
    </section>
  );
}

function LookupAnswer({ result }: { result: LookupResult }) {
  const first = result.targets[0]?.label;
  const owners = result.owners.filter((o) => o.target === first);
  const recent = result.recentChanges.filter((r) => r.target === first);
  const dependents = result.dependents.filter((d) => d.target === first);
  return (
    <div className="lookup-result" aria-label="查找结果">
      {result.answer && <p className="answer">{result.answer}</p>}
      {result.hints.map((h) => (
        <p key={h} className="muted">
          {h}
        </p>
      ))}
      {result.targets.length > 1 && (
        <p className="muted">
          其他匹配：
          {result.targets.slice(1).map((t) => (
            <code key={t.label}>{t.label}</code>
          ))}
        </p>
      )}
      <div className="lookup-columns">
        {owners.length > 0 && (
          <div>
            <h3>负责人和依据</h3>
            <ul aria-label="负责人">
              {owners.map((o, i) => (
                <li key={i}>
                  <span className="badge">{lookupRoleLabel[o.role] ?? o.role}</span> <strong>{o.name}</strong>
                  {o.module && <span className="muted"> · {o.module}</span>}
                  {o.confirmation && <span className="muted"> · {confirmationLabel[o.confirmation]}</span>}
                  <ul className="evidence">
                    {evidenceLines(o.evidence).map((line) => (
                      <li key={line}>{line}</li>
                    ))}
                  </ul>
                </li>
              ))}
            </ul>
          </div>
        )}
        {recent.length > 0 && (
          <div>
            <h3>最近修改</h3>
            <ul aria-label="最近修改">
              {recent.map((r) => (
                <li key={r.sha + r.path}>
                  {shortTime(r.committedAt)} <strong>{r.authorName}</strong> {r.title}{' '}
                  <code>{r.sha.slice(0, 7)}</code>
                </li>
              ))}
            </ul>
          </div>
        )}
        {dependents.length > 0 && (
          <div>
            <h3>依赖关系</h3>
            <ul aria-label="依赖关系">
              {dependents.map((d, i) => (
                <li key={i}>
                  <span className="badge">{dependentRelationLabel[d.relation]}</span> {d.featureKey} {d.featureName}
                  {d.ownerName && <span className="muted"> · 负责人 {d.ownerName}</span>}
                  {d.via && <span className="muted"> · {d.via}</span>}
                </li>
              ))}
            </ul>
          </div>
        )}
      </div>
    </div>
  );
}
