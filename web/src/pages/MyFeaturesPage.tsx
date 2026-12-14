import { useEffect, useState } from 'react';
import { api } from '../api';
import type { Feature, FeatureMap, Viewer } from '../types';
import { FeatureDetailPanel } from '../components/FeatureDetailPanel';
import { StatusBadge } from '../components/Badges';
import { AiSessions, HarnessInstallCard } from '../components/AiSessions';

const STORAGE_KEY = 'fi.me';

interface Props {
  map: FeatureMap;
  viewer: Viewer;
  onChanged: () => void;
}

export function MyFeaturesPage({ map, viewer, onChanged }: Props) {
  const [picked, setMe] = useState<number | null>(() => {
    const saved = Number(localStorage.getItem(STORAGE_KEY));
    return map.people.some((p) => p.id === saved) ? saved : null;
  });
  const me = viewer.signedIn ? viewer.personId : picked;
  const [features, setFeatures] = useState<Feature[] | null>(null);
  const [open, setOpen] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (me == null) return;
    if (!viewer.signedIn) localStorage.setItem(STORAGE_KEY, String(me));
    setFeatures(null);
    api
      .features(map.project.key, me)
      .then((list) => {
        setFeatures(list);
        setOpen(list[0]?.key ?? null);
      })
      .catch((e: Error) => setError(e.message));
  }, [me, map.project.key, viewer.signedIn]);

  return (
    <div>
      {viewer.signedIn ? (
        <p className="picker">
          我是：<strong>{viewer.name}</strong>
          {viewer.email && <span className="muted">（{viewer.email}）</span>}
        </p>
      ) : (
      <label className="picker">
        我是：
        <select
          value={me ?? ''}
          onChange={(e) => setMe(e.target.value ? Number(e.target.value) : null)}
          aria-label="选择你自己"
        >
          <option value="">请选择</option>
          {map.people.map((p) => (
            <option key={p.id} value={p.id}>
              {p.name}（{p.email}）
            </option>
          ))}
        </select>
      </label>
      )}
      <p className="muted">
        {viewer.signedIn
          ? '这里只显示你负责的 Feature；你在个人分支上的改动不会通知其他人。'
          : '服务没有开启登录，先在这里选你自己。我的 Feature 里只显示你负责的 Feature；你在个人分支上的改动不会通知其他人。'}
      </p>
      {error && <p className="error">{error}</p>}

      {me == null ? (
        <div className="empty">
          {viewer.signedIn
            ? `你的登录邮箱 ${viewer.email ?? ''} 还没有出现在这个项目的提交里。用这个邮箱提交代码后，这里会显示你负责的 Feature。`
            : '选好你自己以后，这里会显示你负责的 Feature、它们的分支、影响的模块和依赖关系。'}
        </div>
      ) : features == null ? (
        <p className="muted">加载中…</p>
      ) : features.length === 0 ? (
        <div className="empty">你目前没有负责的 Feature。可以在项目功能地图里认领，或者把分支按 feature/FT-123-说明 的方式命名，系统会自动发现。</div>
      ) : (
        <div className="my-layout">
          <ul className="my-list" aria-label="我负责的 Feature">
            {features.map((f) => (
              <li key={f.key}>
                <button className={`card ${open === f.key ? 'selected' : ''}`} onClick={() => setOpen(f.key)}>
                  <strong>{f.key}</strong> {f.name} <StatusBadge status={f.status} />
                  {f.domainName && <div className="muted">{f.domainName}</div>}
                </button>
              </li>
            ))}
          </ul>
          {open && (
            <FeatureDetailPanel
              key={open}
              project={map.project.key}
              featureKey={open}
              people={map.people}
              onChanged={onChanged}
            />
          )}
        </div>
      )}

      {me != null && (
        <section className="my-ai" aria-label="我最近的 AI 会话">
          <h3>我最近的 AI 会话</h3>
          <AiSessions
            project={map.project.key}
            personId={me}
            emptyText="还没有记录到你的 AI 会话。按下面的命令接入以后，新开的会话会出现在这里。"
          />
          <HarnessInstallCard />
        </section>
      )}
    </div>
  );
}
