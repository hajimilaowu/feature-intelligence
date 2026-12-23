import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { api } from '../api';
import { LocalInstallCard } from '../components/LocalInstallCard';
import { formatTime } from '../components/AiSessions';
import type { CodeRepository, LocalRepository, ScanReport } from '../types';

const FOLDER_KEY = 'fi.localFolder';

const splitBranches = (text: string) =>
  text
    .split(/[,，\s]+/)
    .map((b) => b.trim())
    .filter(Boolean);

interface NewRepository {
  name: string;
  location: string;
  integrationBranches: string[];
}

/**
 * Which repositories the project reads, whether their last scan worked, and adding more. On someone's own computer
 * repositories are picked from a list; on a shared server they are added by clone address.
 */
export function RepositoriesPage({
  project,
  local,
  onAdded,
}: {
  /** null when there is no project yet; the first repositories then create one */
  project: string | null;
  local: boolean;
  onAdded: (project: string) => void;
}) {
  const [repositories, setRepositories] = useState<CodeRepository[]>([]);
  const [reports, setReports] = useState<ScanReport[] | null>(null);
  const [errors, setErrors] = useState<string[]>([]);
  const [busy, setBusy] = useState<string | null>(null);

  const load = useCallback((key: string) => {
    return api.repositories(key).then(setRepositories);
  }, []);

  useEffect(() => {
    if (project) load(project).catch((e: Error) => setErrors([e.message]));
  }, [project, load]);

  const scan = async (key: string) => {
    setBusy('正在扫描，提交多的仓库第一次要等一会儿…');
    setReports(await api.scanProject(key));
    await load(key);
  };

  const run = async (work: () => Promise<void>) => {
    setErrors([]);
    setReports(null);
    try {
      await work();
    } catch (e) {
      setErrors((old) => [...old, (e as Error).message]);
    } finally {
      setBusy(null);
    }
  };

  const rescan = () =>
    project &&
    run(async () => {
      await scan(project);
      onAdded(project);
    });

  const add = (chosen: NewRepository[]) =>
    run(async () => {
      setBusy('正在添加…');
      const key = project ?? (await api.createProject('mine', '我的项目')).key;
      let added = 0;
      for (const r of chosen) {
        try {
          await api.registerRepository(key, r);
          added++;
        } catch (e) {
          setErrors((old) => [...old, `${r.name}：${(e as Error).message}`]);
        }
      }
      if (added > 0) await scan(key);
      onAdded(key);
    });

  const scanned = reports?.filter((r) => !r.error) ?? [];
  return (
    <div className="repositories">
      {errors.map((e) => (
        <p key={e} className="error">
          {e}
        </p>
      ))}
      {busy && <p role="status">{busy}</p>}
      {scanned.length > 0 && (
        <p role="status" className="hint">
          已扫描 {scanned.length} 个仓库，新读到 {scanned.reduce((n, r) => n + r.newCommits, 0)} 次提交。
        </p>
      )}

      {repositories.length > 0 && (
        <section aria-label="已接入的仓库">
          <div className="panel-head">
            <h3>已接入的仓库</h3>
            <button onClick={rescan} disabled={busy != null}>
              立即扫描
            </button>
          </div>
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>仓库</th>
                  <th>集成分支</th>
                  <th>上次扫描</th>
                </tr>
              </thead>
              <tbody>
                {repositories.map((r) => (
                  <RepositoryRow
                    key={r.id}
                    repository={r}
                    onSaved={(saved) => setRepositories((all) => all.map((x) => (x.id === saved.id ? saved : x)))}
                  />
                ))}
              </tbody>
            </table>
          </div>
        </section>
      )}

      {local ? (
        <LocalPicker key={repositories.length} busy={busy != null} onAdd={add} />
      ) : (
        <RemoteForm busy={busy != null} onAdd={add} />
      )}

      {local && repositories.length > 0 && <LocalInstallCard paths={repositories.map((r) => r.location)} />}
    </div>
  );
}

function RepositoryRow({ repository: r, onSaved }: { repository: CodeRepository; onSaved: (r: CodeRepository) => void }) {
  const [editing, setEditing] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const save = (e: FormEvent) => {
    e.preventDefault();
    api
      .updateIntegrationBranches(r.id, splitBranches(editing ?? ''))
      .then((saved) => {
        onSaved(saved);
        setEditing(null);
        setError(null);
      })
      .catch((err: Error) => setError(err.message));
  };
  return (
    <tr>
      <td>
        <strong>{r.name}</strong>
        <div className="muted">
          <code>{r.location}</code>
        </div>
      </td>
      <td>
        {editing == null ? (
          <>
            {r.integrationBranches.join('、')}{' '}
            <button className="link" onClick={() => setEditing(r.integrationBranches.join(', '))} aria-label={`修改 ${r.name} 的集成分支`}>
              修改
            </button>
          </>
        ) : (
          <form onSubmit={save} className="inline-form">
            <input value={editing} onChange={(e) => setEditing(e.target.value)} aria-label={`${r.name} 的集成分支`} />
            <button type="submit" disabled={splitBranches(editing).length === 0}>
              保存
            </button>
          </form>
        )}
        {error && <p className="error">{error}</p>}
      </td>
      <td>
        {r.lastScannedAt ? formatTime(r.lastScannedAt) : '还没扫描过'}
        {r.lastScanError && <p className="error">最近一次扫描失败：{r.lastScanError}</p>}
      </td>
    </tr>
  );
}

function LocalPicker({ busy, onAdd }: { busy: boolean; onAdd: (chosen: NewRepository[]) => void }) {
  const [folder, setFolder] = useState(() => localStorage.getItem(FOLDER_KEY) ?? '');
  const [found, setFound] = useState<LocalRepository[] | null>(null);
  const [chosen, setChosen] = useState<Set<string>>(new Set());
  const [branches, setBranches] = useState<Record<string, string>>({});
  const [error, setError] = useState<string | null>(null);
  const [searching, setSearching] = useState(false);

  const search = (e: FormEvent) => {
    e.preventDefault();
    setSearching(true);
    setError(null);
    api
      .findLocalRepositories(folder.trim())
      .then((list) => {
        localStorage.setItem(FOLDER_KEY, folder.trim());
        setFound(list);
        setChosen(new Set());
        setBranches(Object.fromEntries(list.map((r) => [r.path, r.integrationBranches.join(', ')])));
      })
      .catch((err: Error) => setError(err.message))
      .finally(() => setSearching(false));
  };

  const toggle = (path: string) =>
    setChosen((old) => {
      const next = new Set(old);
      if (!next.delete(path)) next.add(path);
      return next;
    });

  const fresh = found?.filter((r) => !r.registeredIn) ?? [];
  const picked = fresh.filter((r) => chosen.has(r.path));
  return (
    <section className="install-card" aria-label="添加本机仓库">
      <h3>添加本机仓库</h3>
      <p className="muted">填你放代码的文件夹，会列出里面的 Git 仓库。只读取提交记录，不改你的代码和分支。</p>
      <form onSubmit={search} className="inline-form">
        <input
          value={folder}
          onChange={(e) => setFolder(e.target.value)}
          placeholder="例如 E:\own"
          aria-label="代码所在的文件夹"
        />
        <button type="submit" disabled={searching || busy || folder.trim() === ''}>
          {searching ? '正在查找…' : '查找仓库'}
        </button>
      </form>
      {error && <p className="error">{error}</p>}
      {found && found.length === 0 && <p className="muted">这个文件夹里没有找到 Git 仓库。</p>}
      {found && found.length > 0 && (
        <>
          <ul className="plain repository-choices">
            {found.map((r) => (
              <li key={r.path}>
                <label>
                  <input
                    type="checkbox"
                    checked={r.registeredIn != null || chosen.has(r.path)}
                    disabled={r.registeredIn != null || busy}
                    onChange={() => toggle(r.path)}
                  />{' '}
                  <strong>{r.name}</strong> <span className="muted">{r.path}</span>
                </label>
                {r.registeredIn ? (
                  <span className="badge">已接入</span>
                ) : (
                  <label className="muted">
                    集成分支{' '}
                    <input
                      value={branches[r.path] ?? ''}
                      onChange={(e) => setBranches((b) => ({ ...b, [r.path]: e.target.value }))}
                      aria-label={`${r.name} 的集成分支`}
                    />
                  </label>
                )}
              </li>
            ))}
          </ul>
          <p className="muted">集成分支是大家合入代码的分支，别人合入到这里的改动才会通知你。</p>
          <button
            disabled={busy || picked.length === 0}
            onClick={() =>
              onAdd(
                picked.map((r) => ({
                  name: r.name,
                  location: r.path,
                  integrationBranches: splitBranches(branches[r.path] ?? ''),
                })),
              )
            }
          >
            添加并扫描{picked.length > 0 ? `（${picked.length} 个）` : ''}
          </button>
        </>
      )}
    </section>
  );
}

function RemoteForm({ busy, onAdd }: { busy: boolean; onAdd: (chosen: NewRepository[]) => void }) {
  const [location, setLocation] = useState('');
  const [branches, setBranches] = useState('develop');
  const name = location.trim().replace(/\/+$/, '').replace(/\.git$/, '').split(/[/:\\]/).pop() ?? '';
  const submit = (e: FormEvent) => {
    e.preventDefault();
    onAdd([{ name, location: location.trim(), integrationBranches: splitBranches(branches) }]);
  };
  return (
    <section className="install-card" aria-label="添加仓库">
      <h3>添加仓库</h3>
      <p className="muted">填克隆地址。服务器要有读取权限，私有仓库的配置见部署文档。</p>
      <form onSubmit={submit} className="inline-form">
        <input
          value={location}
          onChange={(e) => setLocation(e.target.value)}
          placeholder="https://git.example.com/team/service.git"
          aria-label="克隆地址"
        />
        <label className="muted">
          集成分支 <input value={branches} onChange={(e) => setBranches(e.target.value)} aria-label="集成分支" />
        </label>
        <button type="submit" disabled={busy || name === ''}>
          添加并扫描
        </button>
      </form>
    </section>
  );
}
