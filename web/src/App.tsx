import { useCallback, useEffect, useState } from 'react';
import { api, ApiError } from './api';
import type { FeatureMap, Project, SessionInfo, Viewer } from './types';
import { FeatureMapPage } from './pages/FeatureMapPage';
import { MyFeaturesPage } from './pages/MyFeaturesPage';
import { NotificationsPage } from './pages/NotificationsPage';
import { FindOwnerPage } from './pages/FindOwnerPage';

type Tab = 'find' | 'map' | 'mine' | 'notifications';

const TABS: { id: Tab; label: string }[] = [
  { id: 'find', label: '找负责人' },
  { id: 'map', label: '项目功能地图' },
  { id: 'mine', label: '我的 Feature' },
  { id: 'notifications', label: '变更通知中心' },
];

/** Links from chat-bot pushes open a tab directly, e.g. /?tab=notifications. */
function initialTab(): Tab {
  const requested = new URLSearchParams(window.location.search).get('tab');
  return TABS.some((t) => t.id === requested) ? (requested as Tab) : 'find';
}

export default function App() {
  const [tab, setTab] = useState<Tab>(initialTab);
  const [projects, setProjects] = useState<Project[] | null>(null);
  const [project, setProject] = useState<string | null>(null);
  const [map, setMap] = useState<FeatureMap | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [session, setSession] = useState<SessionInfo | null>(null);
  const [viewer, setViewer] = useState<Viewer | null>(null);

  useEffect(() => {
    api
      .session()
      .then(setSession)
      .catch((e: Error) => setError(e.message));
  }, []);

  const signedOut = session?.login === 'OIDC' && !session.user;
  const ready = session != null && !signedOut;

  const loadProjects = useCallback(() => {
    if (!ready) return;
    api
      .projects()
      .then((list) => {
        setProjects(list);
        setProject((current) => current ?? list[0]?.key ?? null);
      })
      .catch((e: Error) => setError(e.message));
  }, [ready]);

  const loadMap = useCallback(() => {
    if (!project || !ready) return;
    api
      .featureMap(project)
      .then((m) => {
        setMap(m);
        setError(null);
      })
      .catch((e: Error) => setError(e.message));
  }, [project, ready]);

  useEffect(loadProjects, [loadProjects]);
  useEffect(loadMap, [loadMap]);

  useEffect(() => {
    if (!session || !project || signedOut) return;
    if (session.login === 'OFF' || !session.user) {
      setViewer({ signedIn: false, personId: null });
      return;
    }
    const user = session.user;
    api
      .me(project)
      .then((person) => setViewer({ signedIn: true, personId: person?.id ?? null, name: user.name, email: user.email }))
      .catch((e: Error) => setError(e.message));
  }, [session, project, signedOut]);

  const signOut = () => {
    api
      .logout()
      .then((r) => window.location.assign(r.redirect))
      .catch(() => window.location.assign('/'));
  };

  const bootstrap = () => {
    setBusy(true);
    api
      .bootstrapDemo()
      .then(loadProjects)
      .catch((e: Error) =>
        setError(e instanceof ApiError && e.status === 404 ? '服务端没有开启演示模式（FI_DEMO_ENABLED=true）。' : e.message),
      )
      .finally(() => setBusy(false));
  };

  return (
    <div className="app">
      <header className="top">
        <div className="brand">Feature Intelligence</div>
        <nav role="tablist">
          {TABS.map((t) => (
            <button
              key={t.id}
              role="tab"
              aria-selected={tab === t.id}
              className={tab === t.id ? 'tab active' : 'tab'}
              onClick={() => setTab(t.id)}
            >
              {t.label}
            </button>
          ))}
        </nav>
        {projects && projects.length > 1 && (
          <select value={project ?? ''} onChange={(e) => setProject(e.target.value)} aria-label="选择项目">
            {projects.map((p) => (
              <option key={p.key} value={p.key}>
                {p.name}
              </option>
            ))}
          </select>
        )}
        {map && <div className="project-name">{map.project.name}</div>}
        {session?.user && (
          <div className="user">
            <span title={session.user.email ?? undefined}>{session.user.name}</span>
            <button className="link" onClick={signOut}>
              退出
            </button>
          </div>
        )}
      </header>

      <main>
        {error && <p className="error">{error}</p>}
        {signedOut ? (
          <div className="empty sign-in">
            <strong>请先登录。</strong>
            <p>用公司账号登录后，系统按你的邮箱找到你提交过的代码，"我的 Feature"和变更通知会直接显示你自己的内容。</p>
            <a className="button" href={session.loginUrl ?? '/oauth2/authorization/oidc'}>
              用公司账号登录
            </a>
          </div>
        ) : projects && projects.length === 0 ? (
          <div className="empty">
            <strong>还没有项目。</strong>
            <p>可以先生成一个金融交易系统的演示项目（全部是模拟数据），看看功能地图长什么样。</p>
            <button onClick={bootstrap} disabled={busy}>
              {busy ? '正在生成…' : '生成演示项目'}
            </button>
          </div>
        ) : !map || !viewer ? (
          !error && <p className="muted">加载中…</p>
        ) : (
          <>
            {tab === 'find' ? (
              <FindOwnerPage key={map.project.key} project={map.project.key} />
            ) : tab === 'map' ? (
              <FeatureMapPage map={map} onChanged={loadMap} />
            ) : tab === 'mine' ? (
              <MyFeaturesPage map={map} viewer={viewer} onChanged={loadMap} />
            ) : (
              <NotificationsPage map={map} viewer={viewer} />
            )}
          </>
        )}
      </main>
    </div>
  );
}
