import { useCallback, useEffect, useState } from 'react';
import { api } from '../api';
import type { FeatureDetail, PersonRef } from '../types';
import { branchKindLabel, branchStage } from '../labels';
import { ConfirmationBadge, StatusBadge } from './Badges';
import { AiSessions } from './AiSessions';

interface Props {
  project: string;
  featureKey: string;
  people: PersonRef[];
  onClose?: () => void;
  onChanged?: () => void;
}

export function FeatureDetailPanel({ project, featureKey, people, onClose, onChanged }: Props) {
  const [detail, setDetail] = useState<FeatureDetail | null>(null);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(() => {
    api
      .feature(project, featureKey)
      .then((d) => {
        setDetail(d);
        setError(null);
      })
      .catch((e: Error) => setError(e.message));
  }, [project, featureKey]);

  useEffect(load, [load]);

  const act = (fn: () => Promise<unknown>) =>
    fn()
      .then(() => {
        load();
        onChanged?.();
      })
      .catch((e: Error) => setError(e.message));

  if (error) return <div className="panel error">加载失败：{error}</div>;
  if (!detail) return <div className="panel muted">加载中…</div>;

  const f = detail.feature;
  const owner = people.find((p) => p.id === f.ownerPersonId);
  return (
    <section className="panel" aria-label={`${f.key} 详情`}>
      <header className="panel-head">
        <div>
          <h3>
            {f.key} {f.name}
          </h3>
          <StatusBadge status={f.status} /> <ConfirmationBadge confirmation={f.confirmation} source={f.source} />
        </div>
        {onClose && (
          <button className="secondary" onClick={onClose} aria-label="关闭详情">
            关闭
          </button>
        )}
      </header>
      {f.description && <p>{f.description}</p>}
      {f.confirmation === 'INFERRED' && (
        <p className="hint">
          这个 Feature 是从分支名自动发现的。
          <button onClick={() => act(() => api.confirmFeature(project, f.key))}>确认为正式 Feature</button>
        </p>
      )}

      <h4>负责人</h4>
      {owner ? (
        <p>
          {owner.name} <span className="muted">{owner.email}</span>{' '}
          {f.ownerConfirmation && <ConfirmationBadge confirmation={f.ownerConfirmation} source={f.ownerSource} />}
          {f.ownerConfirmation === 'INFERRED' && (
            <button onClick={() => act(() => api.confirmFeatureOwner(project, f.key))}>确认负责人</button>
          )}
        </p>
      ) : (
        <p className="muted">暂无负责人</p>
      )}

      <h4>关联分支</h4>
      {detail.branches.length === 0 ? (
        <p className="muted">暂无关联分支</p>
      ) : (
        <ul className="plain">
          {detail.branches.map((b) => (
            <li key={b.id}>
              <code>
                {b.repositoryName}:{b.branchName}
              </code>{' '}
              <span className="muted">{branchKindLabel[b.kind]}</span> ·{' '}
              <span className={b.exclusiveCommits > 0 && !b.deleted ? 'stage-personal' : 'stage-shared'}>
                {branchStage(b.kind, b.exclusiveCommits, b.deleted)}
              </span>{' '}
              <ConfirmationBadge confirmation={b.confirmation} source={b.source} />
            </li>
          ))}
        </ul>
      )}

      <h4>影响的模块</h4>
      {detail.modules.length === 0 ? (
        <p className="muted">暂无关联模块</p>
      ) : (
        <ul className="plain">
          {detail.modules.map((m) => (
            <li key={m.id}>
              <code>
                {m.repositoryName}/{m.path}
              </code>{' '}
              <ConfirmationBadge confirmation={m.confirmation} source={m.source} />
              {typeof m.evidence.commits === 'number' && (
                <span className="muted"> · 分支上 {String(m.evidence.commits)} 个提交涉及</span>
              )}
            </li>
          ))}
        </ul>
      )}

      <div className="two-col">
        <div>
          <h4>依赖</h4>
          {detail.dependsOn.length === 0 ? (
            <p className="muted">无</p>
          ) : (
            <ul className="plain">
              {detail.dependsOn.map((d) => (
                <li key={d.id}>
                  {d.featureKey} {d.featureName}
                  {d.description && <span className="muted"> · {d.description}</span>}
                </li>
              ))}
            </ul>
          )}
        </div>
        <div>
          <h4>被依赖</h4>
          {detail.dependedBy.length === 0 ? (
            <p className="muted">无</p>
          ) : (
            <ul className="plain">
              {detail.dependedBy.map((d) => (
                <li key={d.id}>
                  {d.featureKey} {d.featureName}
                </li>
              ))}
            </ul>
          )}
        </div>
      </div>

      <h4>最近的 AI 会话</h4>
      <AiSessions
        project={project}
        featureKey={f.key}
        emptyText="还没有人在这个 Feature 的分支上用接入的 AI 工具工作过。"
      />
    </section>
  );
}
