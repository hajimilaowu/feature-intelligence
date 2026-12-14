import { useCallback, useEffect, useState } from 'react';
import { api, ApiError } from './api';
import type { FeatureMap, Project } from './types';
import { FeatureMapPage } from './pages/FeatureMapPage';
import { MyFeaturesPage } from './pages/MyFeaturesPage';
import { NotificationsPage } from './pages/NotificationsPage';

type Tab = 'map' | 'mine' | 'notifications';

const TABS: { id: Tab; label: string }[] = [
  { id: 'map', label: '项目功能地图' },
  { id: 'mine', label: '我的 Feature' },
  { id: 'notifications', label: '变更通知中心' },
];

export default function App() {
  const [tab, setTab] = useState<Tab>('map');
  const [projects, setProjects] = useState<Project[] | null>(null);
  const [project, setProject] = useState<string | null>(null);
  const [map, setMap] = useState<FeatureMap | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const loadProjects = useCallback(() => {
    api
      .projects()
      .then((list) => {
        setProjects(list);
        setProject((current) => current ?? list[0]?.key ?? null);
      })
      .catch((e: Error) => setError(e.message));
  }, []);

  const loadMap = useCallback(() => {
    if (!project) return;
    api
      .featureMap(project)
      .then((m) => {
        setMap(m);
        setError(null);
      })
      .catch((e: Error) => setError(e.message));
  }, [project]);

  useEffect(loadProjects, [loadProjects]);
  useEffect(loadMap, [loadMap]);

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
      </header>

      <main>
        {error && <p className="error">{error}</p>}
        {projects && projects.length === 0 ? (
          <div className="empty">
            <strong>还没有项目。</strong>
            <p>可以先生成一个金融交易系统的演示项目（全部是模拟数据），看看功能地图长什么样。</p>
            <button onClick={bootstrap} disabled={busy}>
              {busy ? '正在生成…' : '生成演示项目'}
            </button>
          </div>
        ) : !map ? (
          !error && <p className="muted">加载中…</p>
        ) : tab === 'map' ? (
          <FeatureMapPage map={map} onChanged={loadMap} />
        ) : tab === 'mine' ? (
          <MyFeaturesPage map={map} onChanged={loadMap} />
        ) : (
          <NotificationsPage project={map.project.key} />
        )}
      </main>
    </div>
  );
}
