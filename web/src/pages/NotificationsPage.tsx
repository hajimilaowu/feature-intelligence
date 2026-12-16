import { useCallback, useEffect, useState } from 'react';
import { api, ApiError } from '../api';
import type {
  ChangeNotification,
  ChangeView,
  CiState,
  CodeRepository,
  FeatureMap,
  Viewer,
  NotificationStatus,
  NotificationTransition,
} from '../types';
import { changeKindLabel, ciLabel, notificationStatusLabel, reasonLabel, shortTime } from '../labels';
import { TestPlanPanel } from '../components/TestPlanPanel';

const STORAGE_KEY = 'fi.me';
const FILTERS: { id: NotificationStatus | 'ALL'; label: string }[] = [
  { id: 'PENDING', label: '待处理' },
  { id: 'IN_PROGRESS', label: '处理中' },
  { id: 'RESOLVED', label: '已解决' },
  { id: 'IGNORED', label: '已忽略' },
  { id: 'ALL', label: '全部' },
];

export function CiBadge({ state }: { state: CiState }) {
  return <span className={`badge ci-${state.toLowerCase()}`}>{ciLabel[state]}</span>;
}

function NotificationBadge({ status }: { status: NotificationStatus }) {
  return <span className={`badge note-${status.toLowerCase()}`}>{notificationStatusLabel[status]}</span>;
}

function ChangeLine({ change }: { change: ChangeView }) {
  return (
    <div className="muted change-line">
      <code>{change.repository}</code> · {change.branch} · <code>{change.sha.slice(0, 7)}</code>
      {change.author && <> · {change.author.name}</>} · {shortTime(change.committedAt)}
      {change.sourceBranch && <> · 来自 {change.sourceBranch}</>}
    </div>
  );
}

type Action = { to: NotificationStatus; label: string; note: 'none' | 'optional' | 'required'; primary?: boolean };

function actionsFor(status: NotificationStatus): Action[] {
  switch (status) {
    case 'PENDING':
      return [
        { to: 'IN_PROGRESS', label: '开始处理', note: 'none', primary: true },
        { to: 'RESOLVED', label: '已解决', note: 'optional' },
        { to: 'IGNORED', label: '忽略', note: 'required' },
      ];
    case 'IN_PROGRESS':
      return [
        { to: 'RESOLVED', label: '已解决', note: 'optional', primary: true },
        { to: 'IGNORED', label: '忽略', note: 'required' },
        { to: 'PENDING', label: '放回待处理', note: 'none' },
      ];
    default:
      return [{ to: 'PENDING', label: '重新打开', note: 'none' }];
  }
}

interface CardProps {
  notification: ChangeNotification;
  me: number | null;
  /** Signed in, only one's own notifications can be handled. */
  canAct: boolean;
  showRecipient: boolean;
  onMoved: (n: ChangeNotification) => void;
  onStale: () => void;
}

function NotificationCard({ notification: n, me, canAct, showRecipient, onMoved, onStale }: CardProps) {
  const [pending, setPending] = useState<Action | null>(null);
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [history, setHistory] = useState<NotificationTransition[] | null>(null);
  const [showTests, setShowTests] = useState(false);

  const move = (action: Action, text?: string) => {
    setBusy(true);
    setError(null);
    api
      .moveNotification(n.id, n.version, { status: action.to, note: text?.trim() || undefined, actorPersonId: me })
      .then((updated) => {
        setPending(null);
        setNote('');
        setHistory(null);
        onMoved(updated);
      })
      .catch((e: Error) => {
        if (e instanceof ApiError && e.status === 409) {
          setError('这条通知刚被别人改过，已经刷新，请再看一眼。');
          onStale();
        } else {
          setError(e.message);
        }
      })
      .finally(() => setBusy(false));
  };

  const click = (action: Action) => {
    if (action.note === 'none') move(action);
    else {
      setPending(action);
      setNote('');
    }
  };

  const toggleHistory = () => {
    if (history) setHistory(null);
    else api.notificationHistory(n.id).then(setHistory).catch((e: Error) => setError(e.message));
  };

  const c = n.change;
  const r = n.requirement;
  const title = c ? c.title : r ? `${r.featureKey} 需求变更：${r.summary}` : `通知 #${n.id}`;
  return (
    <li className={`notification status-${n.status.toLowerCase()}`} aria-label={`通知 ${title}`}>
      <div className="notification-head">
        <div>
          <NotificationBadge status={n.status} />{' '}
          {c ? (
            <>
              <span className="badge">{changeKindLabel(c.kind, c.status)}</span> <CiBadge state={c.ci.state} />{' '}
              <strong>{c.title}</strong>
              {c.featureKey && (
                <span className="muted">
                  {' '}
                  · {c.featureKey} {c.featureName}
                </span>
              )}
            </>
          ) : (
            r && (
              <>
                <span className="badge status-draft">需求变更</span>{' '}
                <strong className={r.status === 'RETRACTED' ? 'struck' : ''}>{r.summary}</strong>
                <span className="muted">
                  {' '}
                  · {r.featureKey} {r.featureName}
                </span>
                {r.status === 'RETRACTED' && <span className="muted">（已撤回：{r.retractNote}）</span>}
              </>
            )
          )}
        </div>
        {showRecipient && <div className="muted">发给 {n.recipient.name}</div>}
      </div>
      {c && <ChangeLine change={c} />}
      {r && (
        <div className="muted change-line">
          {r.recordedByName ?? '有人'} 记录于 {shortTime(r.createdAt)}
          {r.requestedBy && <> · 提出人 {r.requestedBy}</>}
          {r.reason && <> · 原因：{r.reason}</>}
          {r.requirementVersion && <> · 需求版本 {r.requirementVersion}</>}
        </div>
      )}
      <ul className="reasons" aria-label="为什么通知你">
        {n.reasons.map((r, i) => (
          <li key={i}>
            <span className="badge reason">{reasonLabel[r.kind] ?? r.kind}</span> {r.detail}
            {r.confirmation === 'INFERRED' && <span className="muted">（系统推断）</span>}
            {r.files.length > 0 && (
              <div className="muted files">
                涉及 {r.files.map((f) => (
                  <code key={f}>{f}</code>
                ))}
              </div>
            )}
          </li>
        ))}
      </ul>
      {n.note && (
        <p className="note">
          <span className="muted">处理说明：</span>
          {n.note}
        </p>
      )}
      {error && <p className="error">{error}</p>}
      {pending ? (
        <div className="note-form">
          <label>
            {pending.note === 'required' ? '忽略原因（必填，其他人能看到）' : '处理说明（可选）'}
            <textarea value={note} onChange={(e) => setNote(e.target.value)} rows={2} maxLength={2000} />
          </label>
          <button
            onClick={() => move(pending, note)}
            disabled={busy || (pending.note === 'required' && note.trim() === '')}
          >
            确认{pending.label}
          </button>
          <button className="secondary" onClick={() => setPending(null)} disabled={busy}>
            取消
          </button>
        </div>
      ) : (
        <div className="actions">
          {canAct && actionsFor(n.status).map((a) => (
            <button key={a.to} className={a.primary ? '' : 'secondary'} onClick={() => click(a)} disabled={busy}>
              {a.label}
            </button>
          ))}
          <button className="link" onClick={toggleHistory}>
            {history ? '收起记录' : '查看记录'}
          </button>
          {c && c.kind !== 'DUPLICATE' && (
            <button className="link" onClick={() => setShowTests(!showTests)}>
              {showTests ? '收起测试建议' : '建议跑的测试'}
            </button>
          )}
        </div>
      )}
      {showTests && c && <TestPlanPanel eventId={c.eventId} />}
      {history && (
        <ol className="history" aria-label="处理记录">
          {history.map((t, i) => (
            <li key={i}>
              {shortTime(t.at)} {t.actor === 'SYSTEM' ? '系统' : (t.actorPerson?.name ?? '有人')}
              {t.actor === 'AI' && '（在 AI 编程工具里）'}
              {t.from ? ` 把状态从「${notificationStatusLabel[t.from]}」改为「${notificationStatusLabel[t.to]}」` : ' 创建了通知'}
              {t.note && <span className="muted">：{t.note}</span>}
            </li>
          ))}
        </ol>
      )}
    </li>
  );
}

function RecentChanges({ changes, repos }: { changes: ChangeView[]; repos: CodeRepository[] }) {
  const [openTests, setOpenTests] = useState<number | null>(null);
  return (
    <section aria-label="最近合入集成分支的变更">
      <h2 className="section-title">最近合入集成分支的变更</h2>
      <p className="muted">
        只有合入集成分支（
        {repos.map((r, i) => (
          <span key={r.id}>
            {i > 0 && '；'}
            <code>{r.name}</code>：{r.integrationBranches.join('、')}
          </span>
        ))}
        ）的变更才会做影响分析。个人分支上的提交、实验都不会通知别人。
      </p>
      {changes.length === 0 ? (
        <div className="empty">还没有新的合入。第一次扫描只记录基线，之后合入集成分支的变更会出现在这里。</div>
      ) : (
        <div className="table-wrap">
          <table>
            <thead>
              <tr>
                <th>时间</th>
                <th>变更</th>
                <th>Feature</th>
                <th>模块</th>
                <th>CI</th>
                <th>通知</th>
              </tr>
            </thead>
            <tbody>
              {changes.map((c) => {
                const counts = c.notifications;
                const open = (counts.PENDING ?? 0) + (counts.IN_PROGRESS ?? 0);
                const total = Object.values(counts).reduce((a, b) => a + (b ?? 0), 0);
                return (
                  <tr key={c.eventId}>
                    <td className="nowrap">{shortTime(c.committedAt)}</td>
                    <td>
                      <span className="badge">{changeKindLabel(c.kind, c.status)}</span> {c.title}
                      <ChangeLine change={c} />
                      {c.kind !== 'DUPLICATE' && (
                        <button className="link" onClick={() => setOpenTests(openTests === c.eventId ? null : c.eventId)}>
                          {openTests === c.eventId ? '收起测试建议' : '建议跑的测试'}
                        </button>
                      )}
                      {openTests === c.eventId && <TestPlanPanel eventId={c.eventId} />}
                    </td>
                    <td>{c.featureKey ? `${c.featureKey} ${c.featureName ?? ''}` : <span className="muted">未识别</span>}</td>
                    <td>{c.modules.length ? c.modules.join('、') : <span className="muted">无</span>}</td>
                    <td>
                      <CiBadge state={c.ci.state} />
                    </td>
                    <td className="nowrap">
                      {c.kind === 'DUPLICATE' ? (
                        <span className="muted">内容已分析过，不重复通知</span>
                      ) : total === 0 ? (
                        <span className="muted">无需通知</span>
                      ) : (
                        `${total} 人，${open} 条未处理`
                      )}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}

export function NotificationsPage({ map, viewer }: { map: FeatureMap; viewer: Viewer }) {
  const project = map.project.key;
  const [me, setMe] = useState<number | null>(() => {
    if (viewer.signedIn) return viewer.personId;
    const saved = Number(localStorage.getItem(STORAGE_KEY));
    return map.people.some((p) => p.id === saved) ? saved : null;
  });
  const [filter, setFilter] = useState<NotificationStatus | 'ALL'>('PENDING');
  const [notifications, setNotifications] = useState<ChangeNotification[] | null>(null);
  const [changes, setChanges] = useState<ChangeView[]>([]);
  const [repos, setRepos] = useState<CodeRepository[]>([]);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(() => {
    api
      .notifications(project, { recipient: me ?? undefined })
      .then((list) => {
        setNotifications(list);
        setError(null);
      })
      .catch((e: Error) => setError(e.message));
    api.changes(project).then(setChanges).catch(() => setChanges([]));
  }, [project, me]);

  useEffect(load, [load]);
  useEffect(() => {
    api.repositories(project).then(setRepos).catch(() => setRepos([]));
  }, [project]);

  const pick = (value: string) => {
    const id = value ? Number(value) : null;
    setMe(id);
    if (viewer.signedIn) return;
    if (id) localStorage.setItem(STORAGE_KEY, String(id));
    else localStorage.removeItem(STORAGE_KEY);
  };

  const replace = (updated: ChangeNotification) => {
    setNotifications((list) => list?.map((n) => (n.id === updated.id ? updated : n)) ?? null);
    api.changes(project).then(setChanges).catch(() => undefined);
  };

  const count = (status: NotificationStatus | 'ALL') =>
    notifications?.filter((n) => status === 'ALL' || n.status === status).length ?? 0;
  const shown = notifications?.filter((n) => filter === 'ALL' || n.status === filter) ?? null;

  return (
    <div>
      <label className="picker">
        {viewer.signedIn ? '查看：' : '我是：'}
        <select
          value={me ?? ''}
          onChange={(e) => pick(e.target.value)}
          aria-label={viewer.signedIn ? '查看谁的通知' : '选择你自己'}
        >
          <option value="">所有人（查看项目里的全部通知）</option>
          {map.people.map((p) => (
            <option key={p.id} value={p.id}>
              {p.id === viewer.personId ? `我（${p.name}）` : `${p.name}（${p.email}）`}
            </option>
          ))}
        </select>
      </label>
      {viewer.signedIn && (
        <p className="muted">
          {viewer.personId == null
            ? `你的登录邮箱 ${viewer.email ?? ''} 还没有出现在这个项目的提交里，可以查看通知，但不会有发给你的通知。`
            : '可以查看别人的通知，但只能处理发给你自己的。'}
        </p>
      )}
      <p className="muted">
        有人把代码合入集成分支时，系统按依赖关系、共享模块、模块维护人和正在开发的分支找出受影响的人，作者本人不会收到。
        回滚会自动关闭还没处理的通知。
      </p>

      <div className="filters" role="tablist" aria-label="按状态筛选">
        {FILTERS.map((f) => (
          <button
            key={f.id}
            role="tab"
            aria-selected={filter === f.id}
            className={filter === f.id ? 'filter active' : 'filter'}
            onClick={() => setFilter(f.id)}
          >
            {f.label} {count(f.id)}
          </button>
        ))}
      </div>
      {error && <p className="error">{error}</p>}
      {shown == null ? (
        !error && <p className="muted">加载中…</p>
      ) : shown.length === 0 ? (
        <div className="empty">
          {filter === 'PENDING' ? '没有待处理的通知。' : `没有「${FILTERS.find((f) => f.id === filter)?.label}」的通知。`}
        </div>
      ) : (
        <ul className="notifications" aria-label="变更通知">
          {shown.map((n) => (
            <NotificationCard
              key={n.id}
              notification={n}
              me={me}
              canAct={!viewer.signedIn || n.recipient.id === viewer.personId}
              showRecipient={me == null}
              onMoved={replace}
              onStale={load}
            />
          ))}
        </ul>
      )}

      <RecentChanges changes={changes} repos={repos} />
    </div>
  );
}
