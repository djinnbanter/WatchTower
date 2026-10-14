import { useMemo, useState } from 'react';
import NumberFlow from '@number-flow/react';
import { ExternalLink, Search } from 'lucide-react';
import { Badge } from '@/components/ui/badge';
import { Input } from '@/components/ui/input';
import { Label } from '@/components/ui/label';
import { MetaButton } from '@/components/ui/desk';
import {
  MODRINTH_STAGE_BANDS,
  bandStatus,
  classifyScanRows,
  formatEta,
  modrinthLookupLead,
  scanRowId,
  scanRowTitle,
} from '@/features/mods/modrinth-scan';
import { asRecord, bool, cn, str, timeAgo } from '@/lib/utils';
import { wtSeverityBadge } from '@/lib/desk-chrome';
import { Plate } from '../Plate';
import { DeskModIcon } from './DeskModIcon';

const FOOT =
  'mt-auto flex h-11 shrink-0 items-center border-t border-[color:var(--wt-line)] px-4 bg-[color:var(--wt-bg3)]';

function finiteNum(v: unknown): number | null {
  if (typeof v === 'number' && Number.isFinite(v)) return v;
  if (typeof v === 'string' && v.trim()) {
    const n = Number(v);
    return Number.isFinite(n) ? n : null;
  }
  return null;
}

type ListFilter = 'newer' | 'unmatched';

export function DeskModrinthConsole({
  loadError,
  status,
  matchRows,
  scanError,
  lookupEnabled,
  scanBusy,
  scanDisabled,
  scanHint,
  onScan,
  onOpenUpdate,
  onOpenMod,
  onOpenUpdatesList,
  onOpenSettings,
}: {
  loadError: boolean;
  status: Record<string, unknown>;
  matchRows: Record<string, unknown>[];
  scanError: string | null;
  lookupEnabled: boolean;
  scanBusy?: boolean;
  scanDisabled?: boolean;
  scanHint?: string;
  onScan: () => void;
  onOpenUpdate?: (modId: string) => void;
  onOpenMod?: (modId: string) => void;
  onOpenUpdatesList?: () => void;
  onOpenSettings?: () => void;
}) {
  const [listFilter, setListFilter] = useState<ListFilter>('newer');
  const [query, setQuery] = useState('');
  const classified = useMemo(() => classifyScanRows(matchRows), [matchRows]);
  const q = query.trim().toLowerCase();
  const visibleRows = useMemo(() => {
    const source = listFilter === 'unmatched' ? classified.unmatched : classified.outdated;
    if (!q) return source;
    return source.filter((row) => {
      const hay = `${scanRowTitle(row)} ${scanRowId(row)} ${str(row.jar_file)} ${str(row.jar)}`.toLowerCase();
      return hay.includes(q);
    });
  }, [classified, listFilter, q]);

  if (loadError) {
    return (
      <Plate className="border-rose-500/40 bg-rose-500/10 px-4 py-3">
        <p className="m-0 font-mono text-xs font-bold text-rose-400">Could not load Modrinth lookup</p>
      </Plate>
    );
  }

  if (lookupEnabled === false) {
    return (
      <Plate className="p-6 space-y-3">
        <p className="m-0 font-heading text-lg font-bold tracking-tight">Modrinth lookup is off</p>
        <p className="m-0 font-mono text-xs text-muted-foreground leading-relaxed max-w-xl">
          Turn it on in Settings if you want WatchTower to look up project pages and updates. It never
          downloads jars.
        </p>
        {onOpenSettings ? (
          <MetaButton type="button" onClick={onOpenSettings} className="text-xs py-1 px-3 font-bold">
            Open Settings
          </MetaButton>
        ) : null}
      </Plate>
    );
  }

  const stats = asRecord(status.stats);
  const lastRun = asRecord(status.last_run);
  const running = bool(status.running) || !!scanBusy;
  const success = status.success === true ? true : status.success === false ? false : null;
  const activeId = str(status.stage) || MODRINTH_STAGE_BANDS[0].stageIds[0];
  const coverage = finiteNum(stats.coverage_pct ?? stats.coverage);
  const outdatedStat = finiteNum(
    stats.outdated ?? (typeof stats.updates === 'number' ? stats.updates : null),
  );
  const jars = finiteNum(stats.jars_considered ?? stats.jars);
  const matchedStat = finiteNum(stats.matched);
  const unmatchedCount =
    classified.unmatched.length ||
    (jars != null && matchedStat != null ? Math.max(0, jars - matchedStat) : 0);
  const outdatedCount = outdatedStat ?? classified.outdated.length;
  const scanned = success === true || matchRows.length > 0 || lastRun.success === true;
  const eta = formatEta(finiteNum(status.eta_seconds));
  const lastLabel = str(lastRun.finished_at)
    ? timeAgo(str(lastRun.finished_at))
    : success === true
      ? 'just now'
      : null;
  const progress = asRecord(status.progress);
  const progressDone = finiteNum(progress.done);
  const progressTotal = finiteNum(progress.total);
  const tapePct = running
    ? progressTotal && progressTotal > 0
      ? Math.round(((progressDone ?? 0) / progressTotal) * 100)
      : 12
      : coverage ?? (jars && matchedStat != null ? Math.round((matchedStat / jars) * 100) : 0);

  const lead = modrinthLookupLead({
    coverage,
    matched: matchedStat,
    jars,
    outdated: outdatedCount,
    unmatched: unmatchedCount,
    scanned,
  });

  function openRow(row: Record<string, unknown>) {
    const id = scanRowId(row);
    if (!id) return;
    if (listFilter === 'newer' && onOpenUpdate) onOpenUpdate(id);
    else if (onOpenMod) onOpenMod(id);
    else onOpenUpdate?.(id);
  }

  return (
    <Plate className="overflow-hidden bg-[color:var(--wt-bg1)] flex flex-col">
      <div className="flex min-h-11 shrink-0 flex-col gap-3 border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)] px-4 py-3">
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div className="min-w-0">
            <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)] uppercase font-bold">
              Modrinth lookup
            </p>
            <p className="m-0 mt-1 font-heading text-lg font-bold tracking-tight text-foreground leading-tight">
              {lead}
            </p>
          </div>
          <MetaButton
            type="button"
            disabled={scanDisabled}
            title={scanDisabled ? scanHint : undefined}
            onClick={onScan}
            className="text-xs py-1 px-3 font-bold shrink-0"
          >
            {running ? 'Scanning…' : scanned ? 'Scan again' : 'Run scan'}
          </MetaButton>
        </div>

        {scanError ? (
          <p className="m-0 font-mono text-xs font-bold text-rose-400" role="alert">
            Could not start Modrinth scan. {scanError}
          </p>
        ) : null}

        <div className="space-y-1.5">
          <div className="h-2 w-full border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)]">
            <div
              className={cn(
                'h-full bg-[color:var(--wt-accent)] transition-[width] duration-500',
                running && 'opacity-90',
              )}
              style={{ width: `${Math.max(0, Math.min(100, tapePct))}%` }}
            />
          </div>
          <div className="flex flex-wrap items-baseline justify-between gap-2 font-mono text-[0.68rem] text-[color:var(--wt-text-low)]">
            <span>
              {matchedStat != null && jars != null ? (
                <>
                  <strong className="text-foreground tabular-nums">{matchedStat}</strong>
                  {' of '}
                  {jars} jars matched
                </>
              ) : running ? (
                str(status.stage_detail) || str(status.stage_label) || 'Working…'
              ) : (
                'No scan yet'
              )}
            </span>
            {lastLabel ? <span>Last scan {lastLabel}</span> : null}
          </div>
        </div>

        <div className="grid grid-cols-4 border border-[color:var(--wt-line)] divide-x divide-[color:var(--wt-line)] bg-[color:var(--wt-bg0)]">
          {MODRINTH_STAGE_BANDS.map((band) => {
            const st = bandStatus(band, activeId, running, success);
            return (
              <div
                key={band.id}
                className={cn(
                  'px-2 py-1.5 text-center font-mono text-[0.62rem] uppercase font-bold tracking-wider',
                  st === 'done' && 'bg-[color:color-mix(in_srgb,var(--wt-ok)_12%,transparent)] text-[color:var(--wt-ok)]',
                  st === 'active' &&
                    'bg-[color:var(--wt-accent-soft)] text-[color:var(--wt-accent)]',
                  st === 'pending' && 'text-[color:var(--wt-text-low)]',
                )}
              >
                {band.label}
              </div>
            );
          })}
        </div>
        {running ? (
          <p className="m-0 font-mono text-[0.68rem] text-[color:var(--wt-accent)]">
            {str(status.stage_label) || 'Scanning'}
            {str(status.stage_detail) ? ` · ${str(status.stage_detail)}` : ''}
            {eta ? ` · ${eta}` : ''}
          </p>
        ) : null}
      </div>

      <div className="grid grid-cols-2 md:grid-cols-3 border-b border-[color:var(--wt-line)]">
        <button
          type="button"
          disabled={!onOpenUpdatesList || !outdatedCount}
          onClick={() => onOpenUpdatesList?.()}
          className="p-4 text-left hover:bg-[color:var(--wt-bg0)] disabled:hover:bg-transparent disabled:cursor-default cursor-pointer border-r border-[color:var(--wt-line)]"
        >
          <p className="m-0 font-mono text-[0.62rem] uppercase text-[color:var(--wt-text-low)]">Newer on Modrinth</p>
          <p className="m-0 font-heading text-3xl font-bold tabular-nums tracking-tight">
            {outdatedCount != null ? <NumberFlow value={outdatedCount} /> : '—'}
          </p>
          <p className="m-0 mt-1 font-mono text-[0.68rem] text-[color:var(--wt-text-low)]">
            {outdatedCount ? 'Open the briefing' : 'None this scan'}
          </p>
        </button>
        <div className="p-4 border-r border-[color:var(--wt-line)]">
          <p className="m-0 font-mono text-[0.62rem] uppercase text-[color:var(--wt-text-low)]">Unmatched</p>
          <p className="m-0 font-heading text-3xl font-bold tabular-nums tracking-tight">
            {unmatchedCount ? <NumberFlow value={unmatchedCount} /> : 0}
          </p>
          <p className="m-0 mt-1 font-mono text-[0.68rem] text-[color:var(--wt-text-low)]">
            Not on Modrinth
          </p>
        </div>
        <div className="p-4 col-span-2 md:col-span-1">
          <p className="m-0 font-mono text-[0.62rem] uppercase text-[color:var(--wt-text-low)]">Coverage</p>
          <p className="m-0 font-heading text-3xl font-bold tabular-nums tracking-tight">
            {coverage != null ? (
              <>
                <NumberFlow value={Math.round(coverage)} />
                <span className="text-lg">%</span>
              </>
            ) : (
              '—'
            )}
          </p>
          <p className="m-0 mt-1 font-mono text-[0.68rem] text-[color:var(--wt-text-low)]">
            Lookup only · never downloads
          </p>
        </div>
      </div>

      <div className="p-2.5 border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)] space-y-2">
        <div className="flex flex-wrap items-center gap-2">
          <div className="flex gap-0.5 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-0.5">
            <button
              type="button"
              onClick={() => setListFilter('newer')}
              className={cn(
                'px-2 py-0.5 text-[0.65rem] font-mono cursor-pointer',
                listFilter === 'newer'
                  ? 'bg-primary/20 text-primary font-bold'
                  : 'text-muted-foreground hover:text-foreground',
              )}
            >
              Newer ({classified.outdated.length})
            </button>
            <button
              type="button"
              onClick={() => setListFilter('unmatched')}
              className={cn(
                'px-2 py-0.5 text-[0.65rem] font-mono cursor-pointer',
                listFilter === 'unmatched'
                  ? 'bg-primary/20 text-primary font-bold'
                  : 'text-muted-foreground hover:text-foreground',
              )}
            >
              Unmatched ({classified.unmatched.length})
            </button>
          </div>
          <div className="relative min-w-[12rem] flex-1">
            <Search size={12} className="absolute left-2.5 top-1/2 -translate-y-1/2 text-muted-foreground" />
            <Label className="sr-only" htmlFor="modrinth-row-search">
              Filter matched jars
            </Label>
            <Input
              id="modrinth-row-search"
              type="search"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder="Filter by name or jar…"
              className="h-7 pl-7 text-xs font-mono bg-[color:var(--wt-bg0)] border-[color:var(--wt-line)] rounded-none"
            />
          </div>
        </div>
      </div>

      {visibleRows.length === 0 ? (
        <div className="p-10 text-center font-mono text-xs text-muted-foreground">
          <p className="m-0 font-bold text-foreground">
            {listFilter === 'unmatched' ? 'Every jar matched' : 'No newer builds in this list'}
          </p>
          <p className="m-0 mt-1">
            {scanned ? 'Clear the filter, or run another scan.' : 'Run a scan to fill this list.'}
          </p>
        </div>
      ) : (
        <div
          className="max-h-[min(56vh,36rem)] overflow-auto divide-y divide-[color:var(--wt-line)]"
          role="list"
          aria-label={listFilter === 'unmatched' ? 'Unmatched jars' : 'Newer on Modrinth'}
        >
          {visibleRows.map((row, i) => {
            const id = scanRowId(row);
            const title = scanRowTitle(row);
            const url = str(row.modrinth_url);
            const current = str(row.modrinth_version_number || row.version);
            const latest = str(row.modrinth_compatible_version_number || row.latest_compatible);
            const outdated = row.modrinth_outdated === true || listFilter === 'newer';
            return (
              <div
                key={id || String(i)}
                role="listitem"
                tabIndex={0}
                onClick={() => openRow(row)}
                onKeyDown={(e) => {
                  if (e.key === 'Enter' || e.key === ' ') {
                    e.preventDefault();
                    openRow(row);
                  }
                }}
                className="p-3 flex items-start gap-3 cursor-pointer select-none bg-[color:var(--wt-bg1)] hover:bg-[color:var(--wt-bg0)]"
              >
                <DeskModIcon mod={row} name={title} size={36} />
                <div className="min-w-0 flex-1 space-y-0.5">
                  <div className="flex items-center gap-2 flex-wrap">
                    <span className="font-bold text-sm text-foreground">{title}</span>
                    {outdated ? (
                      <Badge
                        variant="outline"
                        className={cn(
                          'rounded-none text-[0.62rem] uppercase font-bold font-mono px-1.5 py-0',
                          wtSeverityBadge('warn'),
                        )}
                      >
                        Newer
                      </Badge>
                    ) : (
                      <Badge
                        variant="outline"
                        className={cn(
                          'rounded-none text-[0.62rem] uppercase font-bold font-mono px-1.5 py-0',
                          wtSeverityBadge('neutral'),
                        )}
                      >
                        Unmatched
                      </Badge>
                    )}
                  </div>
                  <p className="m-0 font-mono text-[0.68rem] text-[color:var(--wt-text-low)]">
                    {current && latest ? (
                      <>
                        {current} <span className="mx-0.5">→</span> <strong className="text-foreground">{latest}</strong>
                      </>
                    ) : current ? (
                      current
                    ) : (
                      str(row.jar_file || row.jar) || id
                    )}
                  </p>
                </div>
                {url ? (
                  <a
                    href={url}
                    target="_blank"
                    rel="noreferrer"
                    title="Open on Modrinth"
                    className="shrink-0 mt-1 text-muted-foreground hover:text-foreground"
                    onClick={(e) => e.stopPropagation()}
                  >
                    <ExternalLink size={13} />
                    <span className="sr-only">Open {title} on Modrinth</span>
                  </a>
                ) : null}
              </div>
            );
          })}
        </div>
      )}

      <div className={`${FOOT} justify-between gap-3 text-xs font-mono text-[color:var(--wt-text-low)]`}>
        <span>
          Showing <strong className="text-foreground">{visibleRows.length}</strong>
          {listFilter === 'newer' ? ' newer' : ' unmatched'}
        </span>
        <span>
          {classified.matched.length ? `${classified.matched.length} matched` : null}
          {classified.matched.length && unmatchedCount ? ' · ' : null}
          {unmatchedCount ? `${unmatchedCount} unmatched` : null}
        </span>
      </div>
    </Plate>
  );
}
