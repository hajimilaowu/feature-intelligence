import type { Confirmation, FeatureStatus, Source } from '../types';
import { confirmationLabel, sourceLabel, statusLabel } from '../labels';

export function StatusBadge({ status }: { status: FeatureStatus }) {
  return <span className={`badge status-${status.toLowerCase()}`}>{statusLabel[status]}</span>;
}

export function ConfirmationBadge({ confirmation, source }: { confirmation: Confirmation; source?: Source | null }) {
  const title = source ? `来源：${sourceLabel[source]}` : undefined;
  return (
    <span className={`badge conf-${confirmation.toLowerCase()}`} title={title}>
      {confirmationLabel[confirmation]}
      {source && confirmation === 'INFERRED' ? ` · ${sourceLabel[source]}` : ''}
    </span>
  );
}
