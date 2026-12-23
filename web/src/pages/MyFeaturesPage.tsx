import { useEffect, useState, type FormEvent } from 'react';
import { api } from '../api';
import type { Feature, FeatureMap, ModuleCard, Viewer } from '../types';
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

      {me != null && <MyModules modules={map.modules} personId={me} />}

      {me != null && (
        <ChatHandleCard
          key={me}
          project={map.project.key}
          personId={me}
          onSaved={onChanged}
        />
      )}

      {me != null && (
        <section className="my-ai" aria-label="我最近的 AI 会话">
          <h3>我最近的 AI 会话</h3>
          {viewer.signedIn && <p className="muted">只有你自己能看到这里，别人看不到你的 AI 会话。</p>}
          <AiSessions
            project={map.project.key}
            personId={me}
            emptyText="还没有记录到你的 AI 会话。接入 AI 工具以后，新开的会话会出现在这里。"
          />
          {viewer.local ? (
            <p className="muted">在「仓库」页可以把本机仓库一次接入你的 AI 工具。</p>
          ) : (
            <HarnessInstallCard signedIn={viewer.signedIn} />
          )}
        </section>
      )}
    </div>
  );
}

/** Colleagues who look you up see this handle, so they can message you directly instead of asking around. */
function ChatHandleCard({
  project,
  personId,
  onSaved,
}: {
  project: string;
  personId: number;
  onSaved: () => void;
}) {
  const [chatName, setChatName] = useState('工作软件');
  const [value, setValue] = useState('');
  const [state, setState] = useState<'idle' | 'saving' | 'saved'>('idle');
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    api
      .contactSettings()
      .then((c) => setChatName(c.chatName))
      .catch(() => undefined);
    api
      .people(project)
      .then((list) => setValue(list.find((x) => x.id === personId)?.chatHandle ?? ''))
      .catch(() => undefined);
  }, [project, personId]);

  const save = (e: FormEvent) => {
    e.preventDefault();
    setState('saving');
    setError(null);
    api
      .setChatHandle(project, personId, value.trim())
      .then(() => {
        setState('saved');
        onSaved();
      })
      .catch((err: Error) => {
        setError(err.message);
        setState('idle');
      });
  };

  return (
    <section className="chat-handle" aria-label="让同事找得到你">
      <h3>让同事找得到你</h3>
      <p className="muted">别人查到你负责的功能时，会看到这个账号，直接私信你。</p>
      <form onSubmit={save} className="inline-form">
        <label>
          我的{chatName}账号{' '}
          <input value={value} onChange={(e) => setValue(e.target.value)} maxLength={200} placeholder="例如 zhangwei" />
        </label>
        <button type="submit" disabled={state === 'saving'}>
          {state === 'saving' ? '保存中…' : '保存'}
        </button>
        {state === 'saved' && <span className="muted">已保存</span>}
      </form>
      {error && <p className="error">{error}</p>}
    </section>
  );
}

type ModuleRole = '主要维护人' | 'CODEOWNERS' | '主要贡献者';

/** Modules where this person is who colleagues are sent to: as maintainer, in CODEOWNERS, or as a top contributor. */
export function myModules(modules: ModuleCard[], personId: number): { module: ModuleCard; role: ModuleRole; confirmed: boolean }[] {
  const result: { module: ModuleCard; role: ModuleRole; confirmed: boolean }[] = [];
  for (const m of modules) {
    if (m.maintainer?.person?.id === personId) {
      result.push({ module: m, role: '主要维护人', confirmed: m.maintainer.confirmation === 'CONFIRMED' });
    } else if (m.codeowners.some((o) => o.person?.id === personId)) {
      result.push({ module: m, role: 'CODEOWNERS', confirmed: true });
    } else if (m.contributors.some((o) => o.person?.id === personId)) {
      result.push({ module: m, role: '主要贡献者', confirmed: false });
    }
  }
  const order: ModuleRole[] = ['主要维护人', 'CODEOWNERS', '主要贡献者'];
  return result.sort((a, b) => order.indexOf(a.role) - order.indexOf(b.role) || a.module.name.localeCompare(b.module.name));
}

function MyModules({ modules, personId }: { modules: ModuleCard[]; personId: number }) {
  const mine = myModules(modules, personId);
  return (
    <section className="my-modules" aria-label="我维护的模块">
      <h3>我维护的模块</h3>
      {mine.length === 0 ? (
        <p className="muted">还没有模块把你列为维护人。提交得多了，或者在 CODEOWNERS 里写上你，这里就会出现。</p>
      ) : (
        <>
          <p className="muted">同事查这些模块时会找到你。标着"推断"的是根据提交记录算出来的，不对的话可以在项目功能地图里否认。</p>
          <ul>
            {mine.map(({ module: m, role, confirmed }) => (
              <li key={m.id}>
                <strong>{m.name}</strong> <span className="muted">{m.repository}:{m.path}</span>{' '}
                <span className="badge">{role}</span>
                {!confirmed && <span className="badge conf-inferred">推断</span>}
                {m.features.length > 0 && <span className="muted"> 涉及 {m.features.join('、')}</span>}
              </li>
            ))}
          </ul>
        </>
      )}
    </section>
  );
}
