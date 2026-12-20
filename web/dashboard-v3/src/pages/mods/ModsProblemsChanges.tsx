import { Button } from '../../kit/Button';
import { formatAgo } from '../../kit/format';
import { Panel } from '../../kit/Panel';
import { Tag, type Tone } from '../../kit/Tag';
import { JarChangesCard } from './JarChangesCard';
import {
  undoAllowed,
  type ModBackupItem,
  type ModCapabilities,
  type ModHistoryEntry,
  type ModHistoryEntryItem,
} from './view';
import './mods-panels.css';

export { ModsProblemsPanel } from './ModsProblemsPanel';
export type { ModsProblemsPanelProps } from './ModsProblemsPanel';

const BACKUP_KIND_LABEL: Record<string, string> = {
  swap: 'Updated',
  quarantine: 'Quarantined',
  install: 'Installed',
  undo: 'Restored',
};

const BACKUP_KIND_TONE: Record<string, Tone> = {
  swap: 'good',
  quarantine: 'needs',
  install: 'good',
  undo: 'neutral',
};

function formatWhenLabel(raw: string, now: Date): string {
  if (!raw || raw === 'Not reported') return 'Not reported';
  const ts = Date.parse(raw);
  if (Number.isNaN(ts)) return raw;
  return `${formatAgo(raw, now)} (${raw})`;
}

export type ModsChangesPanelProps = {
  history: readonly ModHistoryEntry[];
  retentionDays: number;
  maxEntries: number;
  backups: ModBackupItem[];
  caps: ModCapabilities;
  mutateBusy?: boolean;
  onSelectMod: (modId: string) => void;
  onUndoBackup: (backup: ModBackupItem) => void;
  onUndoHistoryItem: (item: ModHistoryEntryItem, entry: ModHistoryEntry) => void;
  onViewResult?: (entry: ModHistoryEntry) => void;
  /** The last update finished in this session, kept so it can be opened again. */
  lastResult?: { summary: string; ok: boolean; canOpen: boolean } | null;
  onOpenLastResult?: () => void;
  /** New jar names the server changed since the last boot. */
  restartJars?: readonly string[];
};

export function ModsChangesPanel({
  history,
  retentionDays,
  maxEntries,
  backups,
  caps,
  mutateBusy = false,
  onSelectMod,
  onUndoBackup,
  onUndoHistoryItem,
  onViewResult,
  lastResult,
  onOpenLastResult,
  restartJars,
}: ModsChangesPanelProps) {
  const now = new Date();
  const seenBackupIds = new Set(
    history.flatMap((e) => e.items.map((i) => i.backupId).filter((id): id is string => Boolean(id))),
  );
  const olderBackups = backups.filter((b) => !seenBackupIds.has(b.backupId));

  return (
    <div className="md-stack">
      {lastResult ? (
        <Panel flush title="Last update result">
          <p className="md-list-foot">
            <Tag tone={lastResult.ok ? 'good' : 'serious'}>{lastResult.ok ? 'Done' : 'Failed'}</Tag> {lastResult.summary}{' '}
            {lastResult.canOpen && onOpenLastResult ? (
              <Button kind="ghost" small onClick={onOpenLastResult}>
                View result
              </Button>
            ) : null}
          </p>
        </Panel>
      ) : null}
      <JarChangesCard
        history={history}
        retentionDays={retentionDays}
        maxEntries={maxEntries}
        caps={caps}
        mutateBusy={mutateBusy}
        onSelectMod={onSelectMod}
        onUndoHistoryItem={onUndoHistoryItem}
        onViewResult={onViewResult}
        restartJars={restartJars}
      />

      {olderBackups.length > 0 ? (
        <Panel
          flush
          title="Saved jar backups"
          note={`${olderBackups.length} ${olderBackups.length === 1 ? 'backup' : 'backups'}`}
        >
          <ul className="md-change-list">
            {olderBackups.map((b) => {
              const allowed = undoAllowed(caps, b.kind);
              const blockedTitle =
                b.kind === 'quarantine' && !caps.canDisable
                  ? caps.disableBlockedTitle
                  : caps.mutateBlockedTitle;
              const versionText =
                b.fromVersion !== 'Not reported' && b.toVersion !== 'Not reported'
                  ? `${b.fromVersion} to ${b.toVersion}`
                  : b.jarBasename;
              return (
                <li key={b.backupId || `${b.modId}-${b.createdAt}`} className="md-change-row">
                  <Tag tone={BACKUP_KIND_TONE[b.kind] ?? 'neutral'}>
                    {BACKUP_KIND_LABEL[b.kind] ?? b.kind}
                  </Tag>
                  <div className="md-change-main">
                    {b.modId ? (
                      <button
                        type="button"
                        className="md-mod-link"
                        onClick={() => onSelectMod(b.modId)}
                      >
                        {b.displayName}
                      </button>
                    ) : (
                      <span className="md-row-name">{b.displayName}</span>
                    )}
                    <span className="md-change-meta">
                      {versionText} | {b.jarBasename} | by {b.actorName} | {formatWhenLabel(b.createdAt, now)}
                    </span>
                  </div>
                  <Button
                    kind="ghost"
                    small
                    disabled={!allowed || mutateBusy}
                    title={!allowed ? blockedTitle : undefined}
                    onClick={() => onUndoBackup(b)}
                  >
                    Undo
                  </Button>
                </li>
              );
            })}
          </ul>
        </Panel>
      ) : null}
    </div>
  );
}
