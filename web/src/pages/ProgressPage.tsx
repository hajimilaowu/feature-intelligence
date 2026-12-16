import { useEffect, useState } from 'react';
import { api } from '../api';
import type { FeatureMap, ProjectOverview, StageCode } from '../types';
import { FeatureDetailPanel } from '../components/FeatureDetailPanel';
import { shortTime } from '../labels';

const STAGE_LABEL: Record<StageCode, string> = {
  NOT_STARTED: '未开始',
  IN_DEVELOPMENT: '开发中',
  PARTLY_INTEGRATED: '部分合入',
  INTEGRATED: '已合入',
  RELEASED: '已发布',
  DONE: '已完成',
  ARCHIVED: '已归档',
};

type Filter = 'all' | 'attention' | StageCode;

/**
 * Where every feature stands, without asking anyone: stages come from Git, progress and requirement changes from
 * what each person's AI recorded. What needs someone (blockers, stalled work, open impacts, no owner) comes first.
 */
export function ProgressPage({ map, onChanged }: { map: FeatureMap; onChanged: () => void }) {
  const [overview, setOverview] = useState<ProjectOverview | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [filter, setFilter] = useState<Filter>('all');
  const [selected, setSelected] = useState<string | null>(null);

  useEffect(() => {
    let live = true;
    api
      .overview(map.project.key)
      .then((o) => live && setOverview(o))
      .catch((e: Error) => live && setError(e.message));
    return () => {
      live = false;
    };
  }, [map.project.key]);

  if (error) return <p className="error">{error}</p>;
  if (!overview) return <p className="muted">加载中…</p>;

  const needing = overview.features.filter((r) => r.attention.length > 0).length;
  const rows = overview.features.filter((r) =>
    filter === 'all' ? true : filter === 'attention' ? r.attention.length > 0 : r.stage.code === filter,
  );

  return (
    <div className="progress-page">
      <p className="muted">
        阶段由 Git 自动算出，进度和需求变更来自每个人的 AI 记录。有卡点、{overview.staleDays} 天没有动静、有影响待处理或没有负责人的排在前面。
      </p>
      <div className="stage-filter" role="group" aria-label="按阶段筛选">
        <button type="button" className={filter === 'all' ? 'chip active' : 'chip'} onClick={() => setFilter('all')}>
          全部 {overview.features.length}
        </button>
        <button
          type="button"
          className={filter === 'attention' ? 'chip active' : 'chip'}
          onClick={() => setFilter('attention')}
          disabled={needing === 0}
        >
          需要关注 {needing}
        </button>
        {(Object.keys(overview.stageCounts) as StageCode[]).map((code) => (
          <button
            key={code}
            type="button"
            className={filter === code ? 'chip active' : 'chip'}
            onClick={() => setFilter(code)}
          >
            {STAGE_LABEL[code] ?? code} {overview.stageCounts[code]}
          </button>
        ))}
      </div>
      {rows.length === 0 ? (
        <div className="empty">这里没有 Feature。</div>
      ) : (
        <table className="overview-table" aria-label="功能进展">
          <thead>
            <tr>
              <th>Feature</th>
              <th>负责人</th>
              <th>阶段</th>
              <th>最新进度</th>
              <th>需求变更</th>
              <th>需要关注</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((r) => (
              <tr key={r.key} className={selected === r.key ? 'selected' : undefined}>
                <td>
                  <button type="button" className="link" onClick={() => setSelected(r.key)}>
                    <strong>{r.key}</strong> {r.name}
                  </button>
                  {r.domainName && <div className="muted">{r.domainName}</div>}
                </td>
                <td>{r.ownerName ?? <span className="muted">未指定</span>}</td>
                <td>
                  <span className={`badge stage-${r.stage.code.toLowerCase()}`}>{r.stage.label}</span>
                  {r.stage.detail && <div className="muted">{r.stage.detail}</div>}
                </td>
                <td>
                  {r.latestProgress ? (
                    <>
                      {r.latestProgress.summary}
                      {r.latestProgress.nextSteps && <div className="muted">下一步：{r.latestProgress.nextSteps}</div>}
                      <div className="muted">
                        {r.latestProgress.personName ?? ''} {shortTime(r.latestProgress.at)}
                      </div>
                    </>
                  ) : (
                    <span className="muted">还没有记录</span>
                  )}
                </td>
                <td>
                  {r.latestRequirement ? (
                    <>
                      {r.activeRequirementChanges > 1 && <span className="badge">{r.activeRequirementChanges} 条</span>}{' '}
                      {r.latestRequirement.summary}
                      <div className="muted">{shortTime(r.latestRequirement.at)}</div>
                    </>
                  ) : (
                    <span className="muted">无</span>
                  )}
                </td>
                <td>
                  {r.attention.length > 0 ? (
                    <ul className="attention">
                      {r.attention.map((a) => (
                        <li key={a}>{a}</li>
                      ))}
                    </ul>
                  ) : (
                    <span className="muted">—</span>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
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
  );
}
