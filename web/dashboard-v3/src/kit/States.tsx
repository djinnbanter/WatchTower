import type { ReactNode } from 'react';
import { errorText } from './format';
import { Skeleton } from './Skeleton';

/** `flush` drops the state's own padding, for a panel body that already pads. */
export function EmptyState({ title, children, action, flush }: { title: string; children?: ReactNode; action?: ReactNode; flush?: boolean }) {
  return (
    <div className={flush ? 'k-state k-state-flush' : 'k-state'}>
      <p className="k-state-title">{title}</p>
      {children && <p className="k-state-detail">{children}</p>}
      {action}
    </div>
  );
}

/** Skeleton rows from DeskLoading, plus the words for screen readers. */
export function LoadingState({ what }: { what: string }) {
  return (
    <div role="status" aria-live="polite">
      <Skeleton />
      <span className="sr-only">Loading {what}</span>
    </div>
  );
}

export function ErrorState({ error, action }: { error: unknown; action?: ReactNode }) {
  const { title, detail, tone } = errorText(error);
  return (
    <div className={`k-state k-state-error${tone === 'serious' ? ' k-state-serious' : ''}`} role="alert">
      <p className="k-state-title">{title}</p>
      <p className="k-state-detail">{detail}</p>
      {action}
    </div>
  );
}
