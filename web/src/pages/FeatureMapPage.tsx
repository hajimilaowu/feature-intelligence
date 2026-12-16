import { useEffect, useState } from 'react';
import { api } from '../api';
import type { FeatureMap, FeatureStage } from '../types';
import { isPersonalBranch } from '../labels';
import { ConfirmationBadge, StatusBadge } from '../components/Badges';
import { FeatureDetailPanel } from '../components/FeatureDetailPanel';
import { OwnershipCell } from '../components/OwnershipCell';

interface Props {
  map: FeatureMap;
  onChanged: () => void;
}

export function FeatureMapPage({ map, onChanged }: Props) {
  const [selected, setSelected] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [stages, setStages] = useState<Record<string, FeatureStage>>({});
  const s = map.stats;

  useEffect(() => {
    api
      .featureStages(map.project.key)
      .then(setStages)
      .catch(() => setStages({}));
  }, [map]);

  const act = (fn: () => Promise<unknown>) =>
    fn()
      .then(() => {
        setError(null);
        onChanged();
      })
      .catch((e: Error) => setError(e.message));

  return (
    <div>
      <div className="stats" aria-label="项目概况">
        <Stat label="代码仓库" value={s.repositories} />
        <Stat label="活跃分支" value={s.activeBranches} />
        <Stat label="Feature" value={s.features} />
        <Stat label="待确认的 Feature" value={s.draftFeatures} />
        <Stat label="模块" value={s.modules} />
        <Stat label="待确认的负责人" value={s.unconfirmedOwners} />
      </div>
      {error && <p className="error">{error}</p>}

      <div className={selected ? 'with-panel' : ''}>
        <div className="domains">
          {map.domains.map((d) => (
            <section key={d.name} className="domain" aria-label={`业务域 ${d.name}`}>
              <h2>
                {d.name} <span className="muted">{d.features.length}</span>
              </h2>
              {d.features.map((f) => {
                const personal = f.branches.filter((b) => isPersonalBranch(b.kind) && !b.deleted && b.exclusiveCommits > 0);
                return (
                  <button
                    key={f.key}
                    className={`card ${selected === f.key ? 'selected' : ''}`}
                    onClick={() => setSelected(f.key)}
                    aria-label={`${f.key} ${f.name}`}
                  >
                    <div className="card-title">
                      <strong>{f.key}</strong> {f.name}
                    </div>
                    <div className="card-meta">
                      <StatusBadge status={f.status} />
                      {stages[f.key] && (
                        <span className={`badge stage-${stages[f.key].code.toLowerCase()}`}>{stages[f.key].label}</span>
                      )}
                      {stages[f.key]?.blockers && <span className="badge status-draft">有卡点</span>}
                      {f.confirmation !== 'CONFIRMED' && <ConfirmationBadge confirmation={f.confirmation} />}
                      {f.domainHint && (
                        <span className="badge conf-inferred" title={f.domainHint}>
                          业务域推断
                        </span>
                      )}
                    </div>
                    <div className="card-line">
                      负责人：{f.owner ? f.owner.person.name : <span className="muted">未指定</span>}
                      {f.owner?.confirmation === 'INFERRED' && <span className="muted">（推断）</span>}
                    </div>
                    {f.modules.length > 0 && <div className="card-line muted">模块：{f.modules.join('、')}</div>}
                    {personal.length > 0 && (
                      <div className="card-line stage-personal">
                        {personal.length} 个分支在个人开发中（{personal.reduce((n, b) => n + b.exclusiveCommits, 0)} 个提交未合入）
                      </div>
                    )}
                    {f.dependsOn.length > 0 && <div className="card-line muted">依赖：{f.dependsOn.join('、')}</div>}
                  </button>
                );
              })}
            </section>
          ))}
        </div>
        {selected && (
          <FeatureDetailPanel
            key={selected}
            project={map.project.key}
            featureKey={selected}
            people={map.people}
            onClose={() => setSelected(null)}
            onChanged={onChanged}
          />
        )}
      </div>

      <h2 className="section-title">模块与负责人</h2>
      <p className="muted">
        维护人由提交历史、CODEOWNERS 和评审记录综合推断。点名字可以看证据；推断不对时点「不是 TA」，下次扫描不会再推荐此人。
      </p>
      <div className="table-wrap">
        <table>
          <thead>
            <tr>
              <th>模块</th>
              <th>维护人</th>
              <th>CODEOWNERS</th>
              <th>最近修改</th>
              <th>主要评审</th>
              <th>关联 Feature</th>
            </tr>
          </thead>
          <tbody>
            {map.modules.map((m) => (
              <tr key={m.id}>
                <td>
                  <code>
                    {m.repository}/{m.path}
                  </code>
                </td>
                <td>
                  <OwnershipCell
                    ownership={m.maintainer}
                    showScore
                    onConfirm={(id) => act(() => api.confirmOwnership(id))}
                    onReject={(id) => act(() => api.rejectOwnership(id))}
                  />
                </td>
                <td>
                  {m.codeowners.length === 0 ? (
                    <span className="muted">—</span>
                  ) : (
                    m.codeowners.map((c) => <OwnershipCell key={c.ownershipId} ownership={c} />)
                  )}
                </td>
                <td>
                  <OwnershipCell ownership={m.recentModifier} />
                </td>
                <td>
                  <OwnershipCell ownership={m.reviewer} />
                </td>
                <td>{m.features.length ? m.features.join('、') : <span className="muted">—</span>}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}

function Stat({ label, value }: { label: string; value: number }) {
  return (
    <div className="stat">
      <div className="stat-value">{value}</div>
      <div className="stat-label">{label}</div>
    </div>
  );
}
