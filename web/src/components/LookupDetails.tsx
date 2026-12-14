import type { LookupResult } from '../types';
import { confirmationLabel, dependentRelationLabel, evidenceLines, lookupRoleLabel, shortTime } from '../labels';

/** All the evidence behind a lookup: owners with their reasons, recent changes and dependencies. */
export function LookupDetails({ result }: { result: LookupResult }) {
  const first = result.targets[0]?.label;
  const owners = result.owners.filter((o) => o.target === first);
  const recent = result.recentChanges.filter((r) => r.target === first);
  const dependents = result.dependents.filter((d) => d.target === first);
  return (
    <div className="lookup-result" aria-label="全部依据">
      {result.answer && <p className="answer">{result.answer}</p>}
      {result.targets.length > 1 && (
        <p className="muted">
          其他匹配：
          {result.targets.slice(1).map((t) => (
            <code key={t.label}>{t.label}</code>
          ))}
        </p>
      )}
      <div className="lookup-columns">
        {owners.length > 0 && (
          <div>
            <h3>负责人和依据</h3>
            <ul aria-label="负责人">
              {owners.map((o, i) => (
                <li key={i}>
                  <span className="badge">{lookupRoleLabel[o.role] ?? o.role}</span> <strong>{o.name}</strong>
                  {o.module && <span className="muted"> · {o.module}</span>}
                  {o.confirmation && <span className="muted"> · {confirmationLabel[o.confirmation]}</span>}
                  <ul className="evidence">
                    {evidenceLines(o.evidence).map((line) => (
                      <li key={line}>{line}</li>
                    ))}
                  </ul>
                </li>
              ))}
            </ul>
          </div>
        )}
        {recent.length > 0 && (
          <div>
            <h3>最近修改</h3>
            <ul aria-label="最近修改">
              {recent.map((r) => (
                <li key={r.sha + r.path}>
                  {shortTime(r.committedAt)} <strong>{r.authorName}</strong> {r.title}{' '}
                  <code>{r.sha.slice(0, 7)}</code>
                </li>
              ))}
            </ul>
          </div>
        )}
        {dependents.length > 0 && (
          <div>
            <h3>依赖关系</h3>
            <ul aria-label="依赖关系">
              {dependents.map((d, i) => (
                <li key={i}>
                  <span className="badge">{dependentRelationLabel[d.relation]}</span> {d.featureKey} {d.featureName}
                  {d.ownerName && <span className="muted"> · 负责人 {d.ownerName}</span>}
                  {d.via && <span className="muted"> · {d.via}</span>}
                </li>
              ))}
            </ul>
          </div>
        )}
      </div>
    </div>
  );
}
