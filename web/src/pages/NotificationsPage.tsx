import { useEffect, useState } from 'react';
import { api } from '../api';
import type { CodeRepository } from '../types';

export function NotificationsPage({ project }: { project: string }) {
  const [repos, setRepos] = useState<CodeRepository[]>([]);

  useEffect(() => {
    api.repositories(project).then(setRepos).catch(() => setRepos([]));
  }, [project]);

  return (
    <div>
      <div className="empty">
        <strong>还没有变更通知。</strong>
        <p>
          变更影响分析在第三阶段上线。上线后，只有代码合入下面的集成分支时才会做项目级影响分析，并按依赖关系通知相关 Feature 的负责人。
          个人分支上的提交、实验和回滚都不会打扰其他人。
        </p>
      </div>
      <h2 className="section-title">当前配置的集成分支</h2>
      <ul className="plain">
        {repos.map((r) => (
          <li key={r.id}>
            <code>{r.name}</code>：{r.integrationBranches.join('、')}
            {r.lastScannedAt && <span className="muted"> · 最近扫描 {r.lastScannedAt.slice(0, 16).replace('T', ' ')}</span>}
          </li>
        ))}
      </ul>
      <h2 className="section-title">通知状态</h2>
      <ul className="states">
        <li>
          <span className="badge">待处理</span> 新收到、还没人看
        </li>
        <li>
          <span className="badge">处理中</span> 负责人已认领
        </li>
        <li>
          <span className="badge conf-confirmed">已解决</span> 已确认没有问题或已修复
        </li>
        <li>
          <span className="badge conf-rejected">已忽略</span> 需要填写忽略原因
        </li>
      </ul>
    </div>
  );
}
