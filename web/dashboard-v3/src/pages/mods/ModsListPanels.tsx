import { useMemo, useState } from 'react';
import { Link } from 'wouter';
import type { WireModrinthStatus } from '../../api/wire.gen';
import { hrefFor, type ModsFilterId, type ModsSortId } from '../../app/pages';
import { Button } from '../../kit/Button';
import { formatAgo } from '../../kit/format';
import { Panel } from '../../kit/Panel';
import { EmptyState } from '../../kit/States';
import { Tag } from '../../kit/Tag';
import {
  filterAndSortMods,
  type ModCapabilities,
  type ModCatalogItem,
  type ModUpdateCard,
  type UpdateBand,
  type UpdateBriefing,
} from './view';
import {
  allShownChecked,
  bulkActions,
  checkLabel,
  footerText,
  rowFlag,
  selectedLabel,
  sideWord,
  toggleAllShown,
  type Ticks,
} from './board';
import { ModIcon } from './ModIcon';
import { sortUpdatesForList, updatesSummaryLine } from './updatesView';
import { UpdatesBulkBar } from './updates/UpdateParts';
import { useUpdatePicks } from './updates/useUpdatePicks';
import { UpdatesGroupedList } from './updates/UpdatesGroupedList';
import { problemCountLabel } from './icon';
import './mods-panels.css';
import './mods-updates.css';

export { safeExternalUrl } from './updatesView';

const BAND_LABEL: Record<UpdateBand, string> = {
  safe: 'Safe',
  caution: 'Caution',
  breaking: 'Would break',
  unknown: "Can't tell",
};

const FILTER_DEFS: ReadonlyArray<{ id: ModsFilterId; label: string }> = [
  { id: 'all', label: 'All' },
  { id: 'problems', label: 'Has a problem' },
  { id: 'updates', label: 'Has update' },
  { id: 'off', label: 'Turned off' },
  { id: 'server', label: 'Server only' },
  { id: 'client', label: 'Client only' },
  { id: 'unknown', label: 'Not on Modrinth' },
];

const SORT_DEFS: ReadonlyArray<{ id: ModsSortId; label: string }> = [
  { id: 'name', label: 'Name' },
  { id: 'side', label: 'Side' },
  { id: 'problems', label: 'Problems first' },
  { id: 'updates', label: 'Updates first' },
];


export type ModsInstalledPanelProps = {
  mods: ModCatalogItem[];
  filterCounts: Record<ModsFilterId, number>;
  filter: ModsFilterId;
  query: string;
  sort: ModsSortId;
  caps: ModCapabilities;
  selectedModId?: string;
  busy?: boolean;
  onQueryChange: (query: string) => void;
  onFilterChange: (filter: ModsFilterId) => void;
  onSortChange: (sort: ModsSortId) => void;
  onSelectMod: (modId: string) => void;
  onToggleMod: (mod: ModCatalogItem, nextOn: boolean) => void;
  /** Update cards, so ticked rows with an update can go through the same batch dialog as the Updates tab. */
  updates?: ModUpdateCard[];
  onBatchUpdate?: (selectedUpdates: ModUpdateCard[], allowNonSafe: boolean) => void;
};

export function ModsInstalledPanel({
  mods,
  filterCounts,
  filter,
  query,
  sort,
  caps,
  selectedModId,
  busy = false,
  onQueryChange,
  onFilterChange,
  onSortChange,
  onSelectMod,
  onToggleMod,
  updates = [],
  onBatchUpdate,
}: ModsInstalledPanelProps) {
  const [ticks, setTicks] = useState<Ticks>({});
  const shown = useMemo(
    () => filterAndSortMods(mods, { query, filter, sort }),
    [mods, query, filter, sort],
  );

  const shownIds = useMemo(() => shown.map((m) => m.id), [shown]);
  const known = useMemo(() => new Set(mods.map((m) => m.id)), [mods]);
  const selected = useMemo(
    () => mods.filter((m) => ticks[m.id] === true && known.has(m.id)),
    [mods, ticks, known],
  );
  const bulk = bulkActions(selected);
  const canUpdate = caps.canMutate && !busy && onBatchUpdate !== undefined;
  const pickedUpdates = updates.filter((u) => ticks[u.modId] === true);

  return (
    <div className="md-stack">
      <div className="md-tools">
        <div className="md-tools-row">
          <label className="md-search-wrap">
            <span className="sr-only">Search mods</span>
            <svg
              aria-hidden="true"
              width="16"
              height="16"
              viewBox="0 0 16 16"
              fill="none"
              stroke="currentColor"
              strokeWidth="2"
              strokeLinecap="square"
              className="md-search-icon"
            >
              <path d="M7 2a5 5 0 1 1 0 10A5 5 0 0 1 7 2z M11 11l3.5 3.5" />
            </svg>
            <input
              type="search"
              className="md-input md-input-search"
              value={query}
              onChange={(e) => onQueryChange(e.target.value)}
              placeholder="Name, mod id or jar file"
            />
          </label>

          <label className="md-sort-wrap">
            <span>Sort</span>
            <select
              className="md-select"
              value={sort}
              onChange={(e) => onSortChange(e.target.value as ModsSortId)}
            >
              {SORT_DEFS.map((s) => (
                <option key={s.id} value={s.id}>
                  {s.label}
                </option>
              ))}
            </select>
          </label>
        </div>

        <div role="group" aria-label="Filter" className="md-chips">
          {FILTER_DEFS.map((f) => {
            const pressed = filter === f.id;
            return (
              <button
                key={f.id}
                type="button"
                className="md-chip"
                aria-pressed={pressed}
                onClick={() => onFilterChange(f.id)}
              >
                <span>{f.label}</span>
                <span className="md-chip-n">{filterCounts[f.id] ?? 0}</span>
              </button>
            );
          })}
        </div>

        {selected.length > 0 ? (
          <div role="toolbar" aria-label="Selected mods" className="md-selbar">
            <span className="md-selbar-n">{selectedLabel(selected.length)}</span>
            {bulk.map((b) => (
              <Button
                key={b.id}
                kind="ghost"
                disabled={!canUpdate}
                title={!caps.canMutate ? caps.mutateBlockedTitle : undefined}
                onClick={() => onBatchUpdate?.(pickedUpdates, false)}
              >
                {b.label}
              </Button>
            ))}
            <button type="button" className="md-selbar-clear" onClick={() => setTicks({})}>
              Clear
            </button>
          </div>
        ) : (
          <p className="md-listhint">Tick mods to act on several at once</p>
        )}
      </div>

      <Panel flush>
        <div className="md-list-cols md-list-head">
          <label className="md-tick">
            <input
              type="checkbox"
              className="md-tickbox"
              checked={allShownChecked(ticks, shownIds)}
              onChange={(e) => setTicks((t) => toggleAllShown(t, shownIds, e.target.checked))}
              aria-label="Select every mod shown"
            />
          </label>
          <span>Mod</span>
          <span>Version</span>
          <span>Side</span>
          <span>On</span>
        </div>

        {shown.length > 0 ? (
          <ul className="md-list">
            {shown.map((mod) => {
              const isOn = !mod.disabled;
              const isSelected = selectedModId === mod.id;
              const flag = rowFlag(mod);
              return (
                <li
                  key={mod.id}
                  className={isSelected ? 'md-list-cols md-row md-row-selected' : 'md-list-cols md-row'}
                >
                  <label className="md-tick">
                    <input
                      type="checkbox"
                      className="md-tickbox"
                      checked={ticks[mod.id] === true}
                      onChange={() => setTicks((t) => toggleAllShown(t, [mod.id], t[mod.id] !== true))}
                      aria-label={checkLabel(mod.displayName)}
                    />
                  </label>

                  <button
                    type="button"
                    className="md-row-pick"
                    aria-current={isSelected ? 'true' : undefined}
                    onClick={() => onSelectMod(mod.id)}
                  >
                    <ModIcon mod={mod} size={32} />
                    <span className="md-row-text">
                      <span className="md-row-title-line">
                        <span className={isOn ? 'md-row-name' : 'md-row-name md-row-name-off'}>
                          {mod.displayName}
                        </span>
                        {flag ? (
                          <span className="md-row-flag" title={flag.text}>
                            <Tag tone={flag.tone}>
                              {mod.hasProblem ? problemCountLabel(mod.problemCount) : flag.text}
                            </Tag>
                          </span>
                        ) : null}
                      </span>
                      <span className="md-row-jar">{mod.jarFile}</span>
                    </span>
                  </button>

                  <span className="md-row-ver">
                    <span className="md-mono">{mod.version}</span>
                    {mod.hasUpdate && mod.latestVersion ? (
                      <span className={`md-upd-hint md-upd-${mod.updateBand ?? 'unknown'}`}>
                        to {mod.latestVersion}
                        {mod.updateBand ? `, ${BAND_LABEL[mod.updateBand].toLowerCase()}` : ''}
                      </span>
                    ) : null}
                  </span>

                  <span className="md-row-side">{sideWord(mod.sideBucket)}</span>

                  <button
                    type="button"
                    role="switch"
                    className="md-switch"
                    aria-checked={isOn}
                    aria-label={`${mod.displayName} is ${isOn ? 'on' : 'off'}`}
                    disabled={!caps.canDisable || busy}
                    title={!caps.canDisable ? caps.disableBlockedTitle : undefined}
                    onClick={() => onToggleMod(mod, !isOn)}
                  >
                    <span aria-hidden="true" className="md-switch-knob" />
                    <span>{isOn ? 'On' : 'Off'}</span>
                  </button>
                </li>
              );
            })}
          </ul>
        ) : (
          <EmptyState
            title={mods.length === 0 ? 'No mods reported yet' : 'No mod matches that filter'}
            action={
              mods.length > 0 && (query.trim() !== '' || filter !== 'all') ? (
                <Button
                  kind="ghost"
                  small
                  onClick={() => {
                    onQueryChange('');
                    onFilterChange('all');
                  }}
                >
                  Clear search and filters
                </Button>
              ) : undefined
            }
          >
            {mods.length === 0
              ? 'WatchTower has not collected the server mod list yet.'
              : 'Try searching by mod id or jar file name.'}
          </EmptyState>
        )}

        <p className="md-list-foot">
          {footerText(shown.length, mods.length)}
        </p>
      </Panel>
    </div>
  );
}

export type ModsUpdatesPanelProps = {
  updates: ModUpdateCard[];
  /** Kept for the caller; the summary line is now worked out from the rows. */
  updateBriefing?: UpdateBriefing | null;
  updatePlan?: import('./modsTypes').ModUpdatePlan | null;
  modrinthStatus?: WireModrinthStatus;
  totalMods: number;
  caps: ModCapabilities;
  mutateBusy?: boolean;
  restartJars?: readonly string[];
  restartModIds?: ReadonlySet<string>;
  onSelectMod: (modId: string) => void;
  onBatchUpdate: (
    selectedUpdates: ModUpdateCard[],
    allowNonSafe: boolean,
    autoReasons?: ReadonlyMap<string, string>,
  ) => void;
};

/**
 * One quiet line about the Modrinth check above the update list. The full scan view (stages, counts, details) lives on the
 * Modrinth tab, so this only says how fresh the list is, or how far a running check has got.
 */
function ModrinthScanStrip({ status }: { status: WireModrinthStatus }) {
  const now = new Date();
  const done = status.progress?.done;
  const total = status.progress?.total;
  const hasProgress = typeof done === 'number' && typeof total === 'number' && total > 0;
  const pct = hasProgress ? Math.min(100, Math.max(0, Math.round((done / total) * 100))) : 0;
  const lastChecked = status.last_run?.finished_at ? formatAgo(status.last_run.finished_at, now) : null;

  let line: string;
  if (!status.enabled) line = 'Modrinth lookup is off, so WatchTower cannot check for updates.';
  else if (status.running) {
    const label = (status.stage_label ?? '').trim() || 'Checking Modrinth';
    line = hasProgress ? `${label}: ${done} of ${total}.` : `${label}.`;
  } else line = lastChecked ? `Checked on Modrinth ${lastChecked}.` : 'Not checked on Modrinth yet.';

  return (
    <div className="md-scan-strip" aria-live="polite">
      <p className="md-scan-line">
        {line} <Link href={hrefFor('mods', { view: 'modrinth' })}>Modrinth tab</Link>
      </p>
      {hasProgress && status.running ? (
        <div className="k-meter-track" role="progressbar" aria-label="Modrinth check progress" aria-valuenow={done} aria-valuemin={0} aria-valuemax={total}>
          <span className="k-meter-fill k-meter-good" style={{ width: `${pct}%` }} />
        </div>
      ) : null}
      {status.error ? (
        <p className="md-inline-error" role="alert">
          {status.error}
        </p>
      ) : null}
    </div>
  );
}

export function ModsUpdatesPanel({
  updates,
  updatePlan,
  modrinthStatus,
  totalMods,
  caps,
  mutateBusy = false,
  restartJars,
  restartModIds,
  onSelectMod,
  onBatchUpdate,
}: ModsUpdatesPanelProps) {
  const sortedUpdates = useMemo(() => sortUpdatesForList(updates), [updates]);
  const picks = useUpdatePicks(sortedUpdates, caps, mutateBusy, updatePlan);

  const mcVer = modrinthStatus?.stats?.minecraft_version;
  const jarCountText = `${totalMods} ${totalMods === 1 ? 'jar' : 'jars'}`;

  return (
    <div className="md-stack">
      {modrinthStatus ? <ModrinthScanStrip status={modrinthStatus} /> : null}

      <div className="md-upd-panel">
      <Panel
        flush
        title={
          <span>{mcVer ? `Updates for Minecraft ${mcVer}` : 'Updates'}</span>
        }
        note={jarCountText}
      >
        <div className="md-briefing">
          <p className="t-answer">{updatesSummaryLine(sortedUpdates)}</p>
          <p className="md-safe-note">
            Safe means no known conflict, and WatchTower checks every new jar's requirements before changing anything.
          </p>
        </div>

        {sortedUpdates.length > 0 ? (
          <>
            <UpdatesBulkBar updates={sortedUpdates} picks={picks} caps={caps} busy={mutateBusy} onBatchUpdate={onBatchUpdate} />
            <UpdatesGroupedList updates={sortedUpdates} updatePlan={updatePlan} picks={picks} onSelectMod={onSelectMod} restartJars={restartJars} restartModIds={restartModIds} />
          </>
        ) : (
          <EmptyState title="No updates waiting">Every matched mod is on its newest compatible release.</EmptyState>
        )}
      </Panel>
      </div>
    </div>
  );
}
