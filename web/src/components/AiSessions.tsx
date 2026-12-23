import { useEffect, useState } from 'react';
import { api } from '../api';
import type { AiSession } from '../types';

export const toolLabel: Record<string, string> = {
  'claude-code': 'Claude Code',
  codex: 'Codex',
  opencode: 'OpenCode',
  pi: 'Pi',
};

export function formatTime(iso: string): string {
  return new Date(iso).toLocaleString('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' });
}

interface Props {
  project: string;
  featureKey?: string;
  personId?: number;
  /** Shown when there are no sessions yet. */
  emptyText: string;
}

export function AiSessions({ project, featureKey, personId, emptyText }: Props) {
  const [sessions, setSessions] = useState<AiSession[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    setSessions(null);
    api
      .aiSessions(project, { feature: featureKey, person: personId })
      .then(setSessions)
      .catch((e: Error) => setError(e.message));
  }, [project, featureKey, personId]);

  if (error) return <p className="error">AI 会话加载失败：{error}</p>;
  if (!sessions) return <p className="muted">加载中…</p>;
  if (sessions.length === 0) return <p className="muted">{emptyText}</p>;
  return (
    <ul className="plain sessions" aria-label="最近的 AI 会话">
      {sessions.map((s) => (
        <li key={s.id}>
          <strong>{toolLabel[s.tool] ?? s.tool}</strong>{' '}
          <span className="muted">{formatTime(s.startedAt)}</span>
          {s.endedAt == null && <> <span className="badge">进行中</span></>}
          {' · '}
          {s.personName ?? '未识别的开发者'}
          {s.featureKey && !featureKey && (
            <>
              {' · '}
              {s.featureKey} {s.featureName}
            </>
          )}
          <div className="muted">
            <code>
              {s.repository}:{s.branch}
            </code>{' '}
            <span className={s.stage === 'PERSONAL' ? 'stage-personal' : 'stage-shared'}>
              {s.stage === 'PERSONAL' ? '个人分支' : '共享分支'}
            </span>
            {' · '}
            {s.fileEdits > 0 ? `改了 ${s.files.length} 个文件` : '还没有改文件'}
            {s.modules.length > 0 && <>（模块 {s.modules.map((m) => (m === '.' ? '仓库根目录' : m)).join('、')}）</>}
          </div>
        </li>
      ))}
    </ul>
  );
}

/** One-time setup a developer runs in their own clone. Signed-in people make their own personal token here. */
export function HarnessInstallCard({ signedIn = false }: { signedIn?: boolean }) {
  const origin = typeof window === 'undefined' ? 'http://localhost:8080' : window.location.origin;
  const [token, setToken] = useState<string | null>(null);
  const [tokenError, setTokenError] = useState<string | null>(null);
  const makeToken = () =>
    api
      .createMyToken()
      .then((t) => {
        setToken(t.token);
        setTokenError(null);
      })
      .catch((e: Error) => setTokenError(e.message));
  const download = `curl -fsS ${origin}/api/v1/harness/fi-hook.py -o /tmp/fi-hook.py`;
  return (
    <div className="install-card">
      <h4>在 AI 编码工具里直接查负责人</h4>
      <p className="muted">
        在你自己的仓库目录里运行一次。之后在 Claude Code、Codex、OpenCode 里输入 <code>/who 岗位管理</code>，或者直接问"这个报错是谁负责的"，AI
        会调用 find_owner 工具告诉你该找谁；终端里也可以用 <code>python3 ~/.feature-intelligence/fi-hook.py who 岗位管理</code>。新开的会话还会先知道当前分支对应哪个
        Feature。只上传分支和改动的文件路径，不上传提示词和对话内容。
      </p>
      <pre aria-label="Claude Code 安装命令">
        {download}
        {'\n'}FI_TOKEN={token ?? (signedIn ? '<你的个人令牌>' : '<管理员给你的令牌>')} python3 /tmp/fi-hook.py install --tool claude-code --url {origin} --chat
        &lt;你的工作软件账号&gt;
      </pre>
      {signedIn && !token && (
        <p>
          <button onClick={makeToken}>生成我的个人令牌</button>{' '}
          <span className="muted">AI 工具用它代表你处理通知、记录进度，别人拿不到你的身份。</span>
        </p>
      )}
      {token && <p className="hint">令牌只显示这一次，已经填进上面的命令里，请现在复制。</p>}
      {tokenError && <p className="error">{tokenError}</p>}
      <p className="muted">
        令牌只保存在本仓库的 <code>.git/feature-intelligence.json</code> 里，只有你自己能读，不会被提交。本地演示环境不需要令牌。
      </p>
      <p className="muted">
        用其他工具时把 <code>claude-code</code> 换成 <code>codex</code>、<code>opencode</code> 或 <code>pi</code>。Codex 需要在里面运行一次{' '}
        <code>/hooks</code> 信任这个仓库的配置；Pi 需要信任这个项目后才会加载插件；OpenCode 重启后生效。
      </p>
    </div>
  );
}
