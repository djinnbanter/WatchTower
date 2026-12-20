import { Button } from '../../kit/Button';
import type { ExplainerSummary } from '../../features/modExplainer';
import type { ModCapabilities } from './view';
import './mods-problems.css';

type CountProps = { value: number; label: string; tone: 'needs' | 'look' | 'safe' };

function Count({ value, label, tone }: CountProps) {
  return (
    <div className={`mp-count mp-count-${tone}${value === 0 ? ' mp-count-zero' : ''}`}>
      <span className="mp-count-num">{value}</span>
      <span className="mp-count-label">{label}</span>
    </div>
  );
}

export type ProblemsHeaderProps = {
  summary: ExplainerSummary;
  caps: ModCapabilities;
  rescanBusy: boolean;
  rescanError?: string;
  onRescan: () => void;
};

export function ProblemsHeader({ summary, caps, rescanBusy, rescanError, onRescan }: ProblemsHeaderProps) {
  return (
    <div className="mp-phead">
      <div className="mp-phead-row">
        <div className="mp-counts" role="group" aria-label="Mods by what to do">
          <Count value={summary.needsAction} label="Needs action" tone="needs" />
          <Count value={summary.worthALook} label="Worth a look" tone="look" />
          <Count value={summary.safeToIgnore} label="Safe to ignore" tone="safe" />
        </div>
        <Button
          kind="ghost"
          small
          disabled={!caps.canWrite || rescanBusy}
          aria-busy={rescanBusy || undefined}
          title={!caps.canWrite ? caps.writeBlockedTitle : undefined}
          onClick={onRescan}
        >
          {rescanBusy ? 'Checking the log' : 'Check the log again'}
        </Button>
      </div>
      {rescanError ? (
        <p className="md-inline-error" role="alert">
          {rescanError}
        </p>
      ) : null}
    </div>
  );
}
