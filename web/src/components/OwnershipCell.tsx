import { useState } from 'react';
import type { OwnershipRef } from '../types';
import { evidenceLines, percent } from '../labels';
import { ConfirmationBadge } from './Badges';

interface Props {
  ownership: OwnershipRef | null;
  showScore?: boolean;
  onConfirm?: (id: number) => void;
  onReject?: (id: number) => void;
}

export function OwnershipCell({ ownership, showScore, onConfirm, onReject }: Props) {
  const [open, setOpen] = useState(false);
  if (!ownership) return <span className="muted">—</span>;
  const lines = evidenceLines(ownership.evidence);
  return (
    <div className="ownership">
      <button className="link" onClick={() => setOpen(!open)} title="查看证据">
        {ownership.person.name}
      </button>
      {showScore && <span className="muted"> {percent(ownership.score)}</span>}{' '}
      <ConfirmationBadge confirmation={ownership.confirmation} />
      {ownership.confirmation === 'INFERRED' && onConfirm && onReject && (
        <span className="actions">
          <button onClick={() => onConfirm(ownership.ownershipId)}>确认</button>
          <button className="secondary" onClick={() => onReject(ownership.ownershipId)}>
            不是 TA
          </button>
        </span>
      )}
      {open && lines.length > 0 && (
        <ul className="evidence" aria-label="证据">
          {lines.map((l) => (
            <li key={l}>{l}</li>
          ))}
        </ul>
      )}
    </div>
  );
}
