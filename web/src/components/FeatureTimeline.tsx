import { useCallback, useEffect, useState } from 'react';
import { api } from '../api';
import type { FeatureTimeline as Timeline, TimelineEvent } from '../types';
import { notificationStatusLabel, shortTime, timelineKindLabel } from '../labels';

interface Props {
  project: string;
  featureKey: string;
}

const KINDS = ['ALL', 'PROGRESS', 'REQUIREMENT', 'MERGE', 'IMPACT', 'COMMIT'] as const;

/**
 * Where a feature stands and how it got there: progress the developers' AI tools wrote down, requirement changes,
 * merges, upstream changes that affected it, and commits. Nothing here is typed in by hand except requirement changes.
 */
export function FeatureTimeline({ project, featureKey }: Props) {
  const [timeline, setTimeline] = useState<Timeline | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [kind, setKind] = useState<(typeof KINDS)[number]>('ALL');
  const [form, setForm] = useState<{ summary: string; reason: string; requestedBy: string; version: string } | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(() => {
    api
      .timeline(project, featureKey)
      .then((t) => {
        setTimeline(t);
        setError(null);
      })
      .catch((e: Error) => setError(e.message));
  }, [project, featureKey]);

  useEffect(load, [load]);

  const save = () => {
    if (!form || !form.summary.trim()) return;
    setBusy(true);
    api
      .recordRequirementChange(project, featureKey, {
        summary: form.summary.trim(),
        reason: form.reason.trim() || undefined,
        requestedBy: form.requestedBy.trim() || undefined,
        requirementVersion: form.version.trim() || undefined,
      })
      .then(() => {
        setForm(null);
        load();
      })
      .catch((e: Error) => setError(e.message))
      .finally(() => setBusy(false));
  };

  const retract = (e: TimelineEvent) => {
    const note = window.prompt('撤回原因（其他人能看到）');
    if (!note || !note.trim()) return;
    api
      .retractRequirementChange(Number(e.ref), note.trim())
      .then(load)
      .catch((err: Error) => setError(err.message));
  };

  if (!timeline) return error ? <p className="error">{error}</p> : <p className="muted">加载进展…</p>;
  const s = timeline.stage;
  const events = timeline.events.filter((e) => kind === 'ALL' || e.kind === kind);

  return (
    <div className="timeline" aria-label="进展">
      <p>
        <span className={`badge stage-${s.code.toLowerCase()}`}>{s.label}</span>{' '}
        {s.detail && <span className="muted">{s.detail}</span>}
        {s.lastActivityAt && <span className="muted"> · 最近动态 {shortTime(s.lastActivityAt)}</span>}
      </p>
      {s.blockers && <p className="hint">卡点：{s.blockers}</p>}
      {s.openImpacts > 0 && <p className="hint">有 {s.openImpacts} 条上游变更影响还没处理完</p>}
      {error && <p className="error">{error}</p>}

      <div className="actions">
        {KINDS.map((k) => (
          <button key={k} className={k === kind ? '' : 'secondary'} onClick={() => setKind(k)}>
            {k === 'ALL' ? '全部' : timelineKindLabel[k]}
          </button>
        ))}
        {!form && (
          <button className="link" onClick={() => setForm({ summary: '', reason: '', requestedBy: '', version: '' })}>
            记录需求变更
          </button>
        )}
      </div>

      {form && (
        <div className="note-form" aria-label="记录需求变更">
          <label>
            需求改了什么（必填）
            <textarea rows={2} maxLength={2000} value={form.summary} onChange={(e) => setForm({ ...form, summary: e.target.value })} />
          </label>
          <label>
            原因
            <input maxLength={2000} value={form.reason} onChange={(e) => setForm({ ...form, reason: e.target.value })} />
          </label>
          <label>
            谁提出的
            <input maxLength={200} value={form.requestedBy} onChange={(e) => setForm({ ...form, requestedBy: e.target.value })} />
          </label>
          <label>
            新的需求版本
            <input maxLength={64} value={form.version} onChange={(e) => setForm({ ...form, version: e.target.value })} />
          </label>
          <p className="muted">保存后，依赖这个 Feature 的负责人会收到通知。</p>
          <button onClick={save} disabled={busy || !form.summary.trim()}>
            保存
          </button>
          <button className="secondary" onClick={() => setForm(null)} disabled={busy}>
            取消
          </button>
        </div>
      )}

      {events.length === 0 ? (
        <p className="muted">
          还没有记录。开发者在 AI 编程工具里工作时，AI 会用 <code>record_progress</code> 写进度，这里会自动出现。
        </p>
      ) : (
        <ol className="events">
          {events.map((e) => (
            <li key={`${e.kind}-${e.ref}`} className={`event event-${e.kind.toLowerCase()}`}>
              <div>
                <span className="muted">{shortTime(e.at)}</span> <span className="badge">{timelineKindLabel[e.kind]}</span>{' '}
                <span className={e.status === 'RETRACTED' || e.status === 'REVERTED' ? 'struck' : ''}>{e.title}</span>
                {e.person && <span className="muted"> · {e.person}</span>}
                {e.kind === 'IMPACT' && e.status && (
                  <span className="muted"> · {notificationStatusLabel[e.status as keyof typeof notificationStatusLabel] ?? e.status}</span>
                )}
                {e.status === 'RETRACTED' && <span className="muted">（已撤回）</span>}
                {e.status === 'REVERTED' && <span className="muted">（已回滚）</span>}
                {e.kind === 'REQUIREMENT' && e.status === 'ACTIVE' && (
                  <button className="link" onClick={() => retract(e)}>
                    撤回
                  </button>
                )}
              </div>
              {e.detail && <div className="muted detail">{e.detail}</div>}
            </li>
          ))}
        </ol>
      )}
    </div>
  );
}
