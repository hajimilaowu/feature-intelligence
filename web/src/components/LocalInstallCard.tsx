import { useState } from 'react';
import { toolLabel } from './AiSessions';

const quote = (path: string) => `"${path}"`;

/** Commands that connect an AI tool in every repository of this computer at once, for the shell its owner uses. */
export function localInstallCommand(origin: string, tool: string, paths: string[], windows: boolean): string {
  const repos = paths.map((p) => `--repo ${quote(p)}`).join(' ');
  return windows
    ? `curl.exe -fsS ${origin}/api/v1/harness/fi-hook.py -o "$HOME\\fi-hook.py"\n` +
        `py "$HOME\\fi-hook.py" install --tool ${tool} --url ${origin} ${repos}`
    : `curl -fsS ${origin}/api/v1/harness/fi-hook.py -o /tmp/fi-hook.py\n` +
        `python3 /tmp/fi-hook.py install --tool ${tool} --url ${origin} ${repos}`;
}

export function LocalInstallCard({ paths }: { paths: string[] }) {
  const [tool, setTool] = useState('claude-code');
  const windows = navigator.userAgent.includes('Windows');
  return (
    <section className="install-card" aria-label="接入 AI 工具">
      <h3>接入 AI 工具</h3>
      <p className="muted">
        {windows ? '在 PowerShell 里' : '在终端里'}运行一次，上面的仓库会一起接好。之后新开的 AI
        会话会先告诉你别人的哪些改动影响到你，也会帮你记录进度和需求变更。只读取分支名和改动的文件路径，不读取对话内容。
      </p>
      <label>
        我用的工具{' '}
        <select value={tool} onChange={(e) => setTool(e.target.value)}>
          {['claude-code', 'codex', 'opencode', 'pi'].map((t) => (
            <option key={t} value={t}>
              {toolLabel[t] ?? t}
            </option>
          ))}
        </select>
      </label>
      <pre aria-label="安装命令">{localInstallCommand(window.location.origin, tool, paths, windows)}</pre>
      {windows && (
        <p className="muted">
          提示找不到 <code>py</code> 时，先运行 <code>winget install Python.Python.3.13</code>，再重新打开 PowerShell。
        </p>
      )}
    </section>
  );
}
