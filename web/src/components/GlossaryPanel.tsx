import { useEffect, useState, type FormEvent } from 'react';
import { api } from '../api';
import type { GlossaryTerm } from '../types';

/**
 * The project's business vocabulary. Testers and product people say "汇率报价", the code says fx-quote; one person
 * teaches the word once and every later search, in the web page or inside an AI tool, finds the right owner.
 */
export function GlossaryPanel({
  project,
  suggestedTerm,
  onChanged,
}: {
  project: string;
  suggestedTerm?: string;
  onChanged?: () => void;
}) {
  const [terms, setTerms] = useState<GlossaryTerm[]>([]);
  const [term, setTerm] = useState(suggestedTerm ?? '');
  const [target, setTarget] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    let live = true;
    api
      .glossary(project)
      .then((xs) => live && setTerms(Array.isArray(xs) ? xs : []))
      .catch(() => live && setTerms([]));
    return () => {
      live = false;
    };
  }, [project]);

  useEffect(() => {
    if (suggestedTerm) setTerm(suggestedTerm);
  }, [suggestedTerm]);

  const add = (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    api
      .addGlossaryTerm(project, term.trim(), target.trim())
      .then((t) => {
        setTerms((xs) => [...xs, t].sort((a, b) => a.term.localeCompare(b.term)));
        setTerm('');
        setTarget('');
        onChanged?.();
      })
      .catch((err: Error) => setError(err.message))
      .finally(() => setBusy(false));
  };

  const remove = (id: number) => {
    setError(null);
    api
      .removeGlossaryTerm(project, id)
      .then(() => setTerms((xs) => xs.filter((x) => x.id !== id)))
      .catch((err: Error) => setError(err.message));
  };

  return (
    <div className="glossary" aria-label="业务词表">
      <p className="muted">
        把大家平时的叫法对应到代码模块或 Feature，例如「汇率报价」对应 fx-quote。以后在这里或在 AI 工具里搜这个词，都能直接找到负责人。
      </p>
      <form onSubmit={add} className="glossary-form">
        <input value={term} onChange={(e) => setTerm(e.target.value)} placeholder="业务叫法，例如 汇率报价" aria-label="业务叫法" maxLength={100} />
        <span aria-hidden="true">→</span>
        <input
          value={target}
          onChange={(e) => setTarget(e.target.value)}
          placeholder="模块名或 Feature 编号，例如 fx-quote 或 PAY-101"
          aria-label="对应的模块或 Feature"
        />
        <button type="submit" disabled={busy || term.trim().length < 2 || target.trim() === ''}>
          加入词表
        </button>
      </form>
      {error && <p className="error">{error}</p>}
      {terms.length > 0 && (
        <ul className="glossary-list">
          {terms.map((t) => (
            <li key={t.id}>
              <strong>{t.term}</strong> → {t.target}
              {t.targetName && t.kind === 'FEATURE' && <span className="muted"> {t.targetName}</span>}
              {t.createdByName && <span className="muted">（{t.createdByName} 添加）</span>}{' '}
              <button type="button" className="link" onClick={() => remove(t.id)} aria-label={`删除 ${t.term}`}>
                删除
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
