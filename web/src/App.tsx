import { useCallback, useEffect, useState } from 'react';
import { api, ApiError } from './api';
import type { FeatureMap, Project, SessionInfo, Viewer } from './types';
import { FeatureMapPage } from './pages/FeatureMapPage';
import { MyFeaturesPage } from './pages/MyFeaturesPage';
import { NotificationsPage } from './pages/NotificationsPage';
import { ProgressPage } from './pages/ProgressPage';
import { RepositoriesPage } from './pages/RepositoriesPage';
import { FindOwnerPage } from './pages/FindOwnerPage';

type Tab = 'find' | 'progress' | 'map' | 'mine' | 'notifications' | 'repositories';

const TABS: { id: Tab; label: string }[] = [
  { id: 'find', label: '找负责人' },
  { id: 'progress', label: '项目进展' },
  { id: 'map', label: '项目功能地图' },
  { id: 'mine', label: '我的 Feature' },
  { id: 'notifications', label: '变更通知中心' },
  { id: 'repositories', label: '仓库' },
];

const PROJECT_KEY = 'fi.project';

/** Links from chat-bot pushes open a tab directly, e.g. /?tab=notifications. */
function initialTab(): Tab {
  const requested = new URLSearchParams(window.location.search).get('tab');
  return TABS.some((t) => t.id === requested) ? (requested as Tab) : 'find';
}

/** Why the last company login failed, in words a person can act on; the server log has the details. */
export function loginErrorText(code: string): string {
  if (code === 'access_denied') return '登录被取消或公司账号没有权限使用这个系统，请联系管理员开通。';
  if (code === 'invalid_client' || code === 'unauthorized_client') return '登录失败：系统的登录配置不对（客户端 ID 或密钥），请联系管理员。';
  if (code === 'invalid_token_response' || code === 'invalid_id_token' || code === 'invalid_nonce')
    return '登录失败：没能从公司账号系统拿到有效的身份信息，可能是服务器时间不准或网络问题。请稍后再试，仍然不行请联系管理员。';
  if (code === 'authorization_request_not_found') return '登录页面停留太久已过期，请重新点登录。';
  return '登录没有成功，请重新点登录。如果反复出现，请联系管理员查看服务日志。';
}

export default function App() {
  const [tab, setTab] = useState<Tab>(initialTab);
  const [projects, setProjects] = useState<Project[] | null>(null);
  const [project, setProject] = useState<string | null>(null);
  const [switches, setSwitches] = useState(0);
  const [map, setMap] = useState<FeatureMap | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loginError] = useState(() => new URLSearchParams(window.location.search).get('login_error'));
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
        setProject((current) => {
          const wanted = current ?? localStorage.getItem(PROJECT_KEY);
          return list.find((x) => x.key === wanted)?.key ?? list[0]?.key ?? null;
        });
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
      setViewer({ signedIn: false, personId: null, local: session.local === true });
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
          <select value={project ?? ''} onChange={(e) => {
              localStorage.setItem(PROJECT_KEY, e.target.value);
              setProject(e.target.value);
              setSwitches((n) => n + 1);
            }} aria-label="选择项目">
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
            {loginError && <p className="error">{loginErrorText(loginError)}</p>}
            <p>用公司账号登录后，系统按你的邮箱找到你提交过的代码，"我的 Feature"和变更通知会直接显示你自己的内容。</p>
            <a className="button" href={session.loginUrl ?? '/oauth2/authorization/oidc'}>
              用公司账号登录
            </a>
          </div>
        ) : projects && (projects.length === 0 || tab === 'repositories') ? (
          <>
            {projects.length === 0 && (
              <div className="empty">
                <strong>先接入你的代码仓库。</strong>
                <p>接入后会从提交记录里找出功能、模块和负责人，不用手工填写。</p>
                {session?.demo !== false && (
                  <p>
                    只想先看看效果？{' '}
                    <button className="secondary" onClick={bootstrap} disabled={busy}>
                      {busy ? '正在生成…' : '生成演示项目'}
                    </button>
                  </p>
                )}
              </div>
            )}
            {/* Stays mounted while the first project appears, so its messages are not lost. */}
            <RepositoriesPage
              key={switches}
              project={project}
              local={session?.local === true}
              onAdded={() => {
                setTab('repositories');
                loadProjects();
                loadMap();
              }}
            />
          </>
        ) : !map || !viewer ? (
          !error && <p className="muted">加载中…</p>
        ) : (
          <>
            {tab === 'find' ? (
              <FindOwnerPage key={map.project.key} project={map.project.key} />
            ) : tab === 'progress' ? (
              <ProgressPage key={map.project.key} map={map} onChanged={loadMap} />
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
