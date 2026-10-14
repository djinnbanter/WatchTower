import { MetaButton } from '@/components/ui/desk';
import { Plate } from '../Plate';

export type DeskMutateKind = 'swap' | 'batch' | 'enable' | 'disable' | 'undo' | 'quarantine';

export type DeskMutateItem = {
  mod_id: string;
  label: string;
  fromVersion?: string;
  toVersion?: string;
};

export function DeskMutateConfirm({
  open,
  kind,
  items,
  impactSummary,
  impactVerdict,
  liveServer,
  needsNonSafe,
  allowNonSafe,
  onAllowNonSafeChange,
  worldRisk,
  confirmWorldRisk,
  onConfirmWorldRiskChange,
  busy,
  error,
  onCancel,
  onConfirm,
}: {
  open: boolean;
  kind: DeskMutateKind;
  items: DeskMutateItem[];
  impactSummary?: string;
  impactVerdict?: string;
  liveServer?: boolean;
  needsNonSafe?: boolean;
  allowNonSafe?: boolean;
  onAllowNonSafeChange?: (v: boolean) => void;
  worldRisk?: boolean;
  confirmWorldRisk?: boolean;
  onConfirmWorldRiskChange?: (v: boolean) => void;
  busy?: boolean;
  error?: string | null;
  onCancel: () => void;
  onConfirm: () => void;
}) {
  if (!open) return null;
  const title =
    kind === 'batch'
      ? 'Swap selected jars'
      : kind === 'swap'
        ? 'Apply update'
        : kind === 'undo'
          ? 'Undo last jar change'
          : kind === 'quarantine'
            ? 'Quarantine jar'
            : kind === 'disable'
              ? 'Disable mod'
              : 'Enable mod';
  const blockedNonSafe = !!needsNonSafe && !allowNonSafe;
  const blockedWorld = !!worldRisk && !confirmWorldRisk;
  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4">
      <Plate className="max-w-lg w-full space-y-3 p-4">
        <h2 className="font-mono text-sm font-bold uppercase tracking-wider">{title}</h2>
        <ul className="font-mono text-xs space-y-1">
          {items.map((it) => (
            <li key={it.mod_id}>
              {it.label}
              {it.fromVersion && it.toVersion ? ` (${it.fromVersion} → ${it.toVersion})` : ''}
            </li>
          ))}
        </ul>
        {impactSummary ? <p className="text-xs text-[color:var(--wt-text-low)]">{impactSummary}</p> : null}
        {impactVerdict ? <p className="text-xs font-mono">Impact: {impactVerdict}</p> : null}
        {liveServer ? (
          <p className="text-xs text-amber-400">
            The server is running. WatchTower will not restart it. Restart from your host panel when you are ready.
          </p>
        ) : null}
        {needsNonSafe && onAllowNonSafeChange ? (
          <label className="flex items-center gap-2 text-xs font-mono">
            <input
              type="checkbox"
              checked={!!allowNonSafe}
              onChange={(e) => onAllowNonSafeChange(e.target.checked)}
            />
            Include Caution or Break updates
          </label>
        ) : null}
        {worldRisk && onConfirmWorldRiskChange ? (
          <label className="flex items-center gap-2 text-xs font-mono">
            <input
              type="checkbox"
              checked={!!confirmWorldRisk}
              onChange={(e) => onConfirmWorldRiskChange(e.target.checked)}
            />
            I understand this jar is high world-risk
          </label>
        ) : null}
        {error ? <p className="text-xs text-rose-400">{error}</p> : null}
        <div className="flex justify-end gap-2">
          <MetaButton type="button" onClick={onCancel} disabled={busy}>
            Cancel
          </MetaButton>
          <MetaButton type="button" onClick={onConfirm} disabled={!!busy || blockedWorld || blockedNonSafe}>
            {busy ? 'Working…' : 'Confirm'}
          </MetaButton>
        </div>
      </Plate>
    </div>
  );
}
