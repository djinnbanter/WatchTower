import { useState } from 'react';
import { Link } from 'wouter';
import { hrefFor } from '../../app/pages';
import { Button } from '../../kit/Button';
import { Chip } from '../../kit/Chip';
import { formatAgo } from '../../kit/format';
import { Panel } from '../../kit/Panel';
import { EmptyState } from '../../kit/States';
import { Table, type Column } from '../../kit/Table';
import { Tag } from '../../kit/Tag';
import {
  HISTORY_ITEM_TONE,
  MOD_HISTORY_INITIAL_ROWS,
  buildModHistoryTable,
  historyRetentionLine,
  modHistorySourceCounts,
  type ModHistorySourceFilter,
  type ModHistoryTableRow,
} from './jarChanges';
import { canViewResult } from './mutateView';
import { isPendingRestart } from './pendingRestart';
import {
  undoAllowed,
  type ModCapabilities,
  type ModHistoryEntry,
  type ModHistoryEntryItem,
} from './view';
import './mods-jar-changes.css';

const SOURCE_LABEL: Record<ModHistorySourceFilter, string> = {
  all: 'All',
  watchtower: 'WatchTower',
  manual: 'By hand',
};

function whenLabel(at: string, now: Date): string {
  if (!at) return '-';
  const ts = Date.parse(at);
  if (Number.isNaN(ts)) return at;
  return formatAgo(at, now);
}

export function JarChangesCard({
  history,
  retentionDays = 90,
  maxEntries = 500,
  caps,
  mutateBusy = false,
  onSelectMod,
  onUndoHistoryItem,
  onViewResult,
  restartJars = [],
}: {
  history: readonly ModHistoryEntry[];
  retentionDays?: number;
  maxEntries?: number;
  caps?: ModCapabilities;
  mutateBusy?: boolean;
  onSelectMod: (modId: string) => void;
  onUndoHistoryItem?: (item: ModHistoryEntryItem, entry: ModHistoryEntry) => void;
  /** Opens the stored result of the update behind a row, read-only. */
  onViewResult?: (entry: ModHistoryEntry) => void;
  /** New jar names the server changed since the last boot; their rows say "Pending restart". */
  restartJars?: readonly string[];
}) {
  const [filter, setFilter] = useState<ModHistorySourceFilter>('all');
  const [showAll, setShowAll] = useState(false);
  const counts = modHistorySourceCounts(history);
  const allRows = buildModHistoryTable(history, filter);
  const shownRows = showAll ? allRows : allRows.slice(0, MOD_HISTORY_INITIAL_ROWS);
  const hasUndo = Boolean(onUndoHistoryItem && allRows.some((r) => r.undoable && r.item));
  const hasView = Boolean(onViewResult && allRows.some((r) => canViewResult(r.entry)));
  const now = new Date();

  const columns: Column<ModHistoryTableRow>[] = [
    {
      key: 'kind',
      header: 'Change',
      render: (r) => (
        <span className={r.kind === 'changed_in_place' ? 'jc-drift' : undefined}>
          <Tag tone={HISTORY_ITEM_TONE[r.kind]}>{r.kindWord}</Tag>
        </span>
      ),
    },
    {
      key: 'mod',
      header: 'Mod',
      render: (r) => (
        <div className="mh-mod-cell">
          {r.modId ? (
            <button type="button" className="md-mod-link" onClick={() => onSelectMod(r.modId)}>
              {r.displayName}
            </button>
          ) : (
            <span className="md-row-name">{r.displayName}</span>
          )}
          {r.jarText ? <span className="mh-jar">{r.jarText}</span> : null}
          {isPendingRestart(r.item?.jar, restartJars) ? <Tag tone="needs">Pending restart</Tag> : null}
        </div>
      ),
    },
    {
      key: 'version',
      header: 'Version',
      render: (r) => <span className="mh-ver">{r.versionText || '-'}</span>,
    },
    {
      key: 'size',
      header: 'Size',
      numeric: true,
      render: (r) => <span className="mh-ver">{r.sizeText}</span>,
    },
    {
      key: 'how',
      header: 'How',
      render: (r) => <Tag tone={r.source === 'watchtower' ? 'good' : 'neutral'}>{r.sourceLabel}</Tag>,
    },
    {
      key: 'when',
      header: 'When',
      render: (r) => (
        <span className="mh-when" title={r.at}>
          {whenLabel(r.at, now)}
        </span>
      ),
    },
  ];

  if (hasUndo || hasView) {
    columns.push({
      key: 'action',
      header: '',
      render: (r) => {
        const item = r.item;
        const viewBtn =
          onViewResult && canViewResult(r.entry) ? (
            <Button kind="ghost" small onClick={() => onViewResult(r.entry)}>
              View result
            </Button>
          ) : null;
        if (!item || !r.undoable || !onUndoHistoryItem) return viewBtn;
        const isToggle = item.kind === 'disabled' || item.kind === 'enabled';
        const canUndoItem = Boolean(caps) && (isToggle
          ? Boolean(caps?.canDisable)
          : undoAllowed(caps!, item.backupKind ?? 'swap'));
        const blockedTitle = !caps
          ? undefined
          : isToggle
            ? caps.disableBlockedTitle
            : item.backupKind === 'quarantine' && !caps.canDisable
              ? caps.disableBlockedTitle
              : caps.mutateBlockedTitle;
        return (
          <span className="jc-actions">
            {viewBtn}
            <Button
              kind="ghost"
              small
              disabled={!canUndoItem || mutateBusy}
              title={!canUndoItem ? blockedTitle : undefined}
              onClick={() => onUndoHistoryItem(item, r.entry)}
            >
              Undo
            </Button>
          </span>
        );
      },
    });
  }

  return (
    <Panel flush title="Mod history" note={
        <span className="jc-head-note">
          {counts.all} {counts.all === 1 ? 'change' : 'changes'}
          <Link href={hrefFor('settings', { panel: 'data_kept' })} className="k-btn k-btn-ghost k-btn-small jc-data-kept-link">
            Data kept settings
          </Link>
        </span>
      }>
      {counts.all === 0 ? (
        <EmptyState title="No mod changes recorded yet">
          Changes in mods/ detected on disk or performed by WatchTower appear here.
        </EmptyState>
      ) : (
        <>
          <div className="jc-bar">
            <div className="jc-chips" role="group" aria-label="Filter mod history">
              {(['all', 'watchtower', 'manual'] as ModHistorySourceFilter[])
                .filter((f) => f === 'all' || counts[f] > 0)
                .map((f) => (
                  <Chip
                    key={f}
                    selected={filter === f}
                    onClick={() => {
                      setFilter(f);
                      setShowAll(false);
                    }}
                  >
                    {SOURCE_LABEL[f]} {counts[f]}
                  </Chip>
                ))}
            </div>
          </div>
          <div className="jc-table">
            <Table caption="Mod history" columns={columns} rows={shownRows} rowKey={(r) => r.key} />
          </div>
          {allRows.length > MOD_HISTORY_INITIAL_ROWS ? (
            <div className="mh-more">
              <Button kind="ghost" small onClick={() => setShowAll((v) => !v)}>
                {showAll ? `Show first ${MOD_HISTORY_INITIAL_ROWS}` : `Show all ${allRows.length} rows`}
              </Button>
            </div>
          ) : null}
        </>
      )}
      <p className="md-list-foot">
        {historyRetentionLine(retentionDays, maxEntries)}{' '}
        Every WatchTower update backs up the old jar in <code className="md-mono">watchtower/mod-backups/</code>.
      </p>
    </Panel>
  );
}
