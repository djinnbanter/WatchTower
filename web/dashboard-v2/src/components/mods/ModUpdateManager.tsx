import { useEffect, useMemo, useState } from 'react';
import { Ban, CheckCircle2, CircleHelp, ExternalLink, Link2, Search } from 'lucide-react';
import { Badge } from '@/components/ui/badge';
import { Input } from '@/components/ui/input';
import { Label } from '@/components/ui/label';
import { MetaButton } from '@/components/ui/desk';
import { UPDATE_VERDICT_FILTERS } from '@/features/mods/side';
import type { VerdictFilter } from '@/features/mods/types';
import {
  BRIEFING_BAND_ORDER,
  bandBadgeLabel,
  briefingCounts,
  briefingLead,
  briefingSectionTitle,
  collapseSafeByDefault,
  type UpdateBand,
} from '@/features/mods/update-briefing';
import { wtSeverityBadge, type WtSeverity } from '@/lib/desk-chrome';
import { cn } from '@/lib/utils';
import { Plate } from '../Plate';
import { DeskModIcon } from './DeskModIcon';

const FOOT =
  'mt-auto flex h-11 shrink-0 items-center border-t border-[color:var(--wt-line)] px-4 bg-[color:var(--wt-bg3)]';

export type DeskUpdateItem = {
  id: string;
  display_name: string;
  version?: string;
  latest?: string;
  band: UpdateBand;
  impact_verdict: string;
  impact_summary: string;
  blockers: Record<string, unknown>[];
  co_updates: Record<string, unknown>[];
  dependents: Record<string, unknown>[];
  jar?: string;
  related_pair?: string;
  related_pair_name?: string;
  modrinth_url?: string;
  modrinth_icon_url?: string;
};

function bandSeverity(band: UpdateBand): WtSeverity {
  if (band === 'safe') return 'ok';
  if (band === 'caution') return 'warn';
  if (band === 'breaking') return 'danger';
  return 'neutral';
}

function BandIcon({ band }: { band: UpdateBand }) {
  if (band === 'breaking') return <Ban size={11} />;
  if (band === 'caution') return <Link2 size={11} />;
  if (band === 'safe') return <CheckCircle2 size={11} />;
  return <CircleHelp size={11} />;
}

function VersionDelta({ version, latest }: { version?: string; latest?: string }) {
  if (!version && !latest) return null;
  return (
    <span className="font-mono text-[0.68rem] text-[color:var(--wt-text-low)]">
      {version ? <span>{version}</span> : null}
      {version && latest ? <span className="mx-1">→</span> : null}
      {latest ? <strong className="text-foreground">{latest}</strong> : null}
    </span>
  );
}

function matchesSearch(m: DeskUpdateItem, q: string) {
  if (!q) return true;
  return (
    m.display_name.toLowerCase().includes(q) ||
    m.id.toLowerCase().includes(q) ||
    (m.jar || '').toLowerCase().includes(q)
  );
}

function matchesVerdict(m: DeskUpdateItem, filter: VerdictFilter) {
  if (filter === 'all') return true;
  if (filter === 'break') return m.band === 'breaking';
  return m.band === filter;
}

export function ModUpdateManager({
  updates,
  onOpenMod,
  onOpenBatch,
  applyDisabled,
  canMutate = true,
  viewOnlyTitle,
}: {
  updates: DeskUpdateItem[];
  onOpenMod: (id: string) => void;
  onOpenBatch: (selectedIds: string[]) => void;
  applyDisabled?: boolean;
  canMutate?: boolean;
  viewOnlyTitle?: string;
}) {
  const [searchQuery, setSearchQuery] = useState('');
  const [verdictFilter, setVerdictFilter] = useState<VerdictFilter>('all');
  const [selectedIds, setSelectedIds] = useState<Set<string>>(() => new Set());
  const counts = useMemo(() => briefingCounts(updates), [updates]);
  const [safeOpen, setSafeOpen] = useState(() => !collapseSafeByDefault(counts));

  useEffect(() => {
    const valid = new Set(updates.map((u) => u.id));
    setSelectedIds((prev) => {
      const next = new Set([...prev].filter((id) => valid.has(id)));
      return next.size === prev.size ? prev : next;
    });
  }, [updates]);

  const q = searchQuery.trim().toLowerCase();
  const byBand = useMemo(() => {
    const grouped: Record<UpdateBand, DeskUpdateItem[]> = {
      breaking: [],
      caution: [],
      unknown: [],
      safe: [],
    };
    for (const u of updates) {
      if (!matchesSearch(u, q) || !matchesVerdict(u, verdictFilter)) continue;
      grouped[u.band].push(u);
    }
    return grouped;
  }, [updates, q, verdictFilter]);

  const visibleCount =
    byBand.breaking.length + byBand.caution.length + byBand.unknown.length + byBand.safe.length;
  const showSafeRows = verdictFilter === 'safe' || safeOpen || byBand.safe.length <= 8;
  const safeIds = byBand.safe.map((u) => u.id);
  const allSafeSelected = safeIds.length > 0 && safeIds.every((id) => selectedIds.has(id));

  function toggleId(id: string, on: boolean) {
    setSelectedIds((prev) => {
      const next = new Set(prev);
      if (on) next.add(id);
      else next.delete(id);
      return next;
    });
  }

  function toggleAllSafe(on: boolean) {
    setSelectedIds((prev) => {
      const next = new Set(prev);
      for (const id of safeIds) {
        if (on) next.add(id);
        else next.delete(id);
      }
      return next;
    });
  }

  if (!updates.length) {
    return (
      <Plate className="p-6">
        <p className="m-0 font-mono text-xs text-muted-foreground">No updates in this pack.</p>
      </Plate>
    );
  }

  return (
    <Plate className="overflow-hidden bg-[color:var(--wt-bg1)] flex flex-col">
      <div className="flex min-h-11 shrink-0 flex-col items-start justify-center gap-0.5 border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)] px-4 py-2">
        <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)] uppercase font-bold">
          Pack update briefing
        </p>
        <p className="m-0 font-mono text-[0.72rem] text-foreground leading-snug">{briefingLead(counts)}</p>
      </div>

      <div className="p-2.5 border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)] space-y-2">
        <div className="relative">
          <Search size={12} className="absolute left-2.5 top-1/2 -translate-y-1/2 text-muted-foreground" />
          <Label className="sr-only" htmlFor="update-briefing-search">
            Filter updates
          </Label>
          <Input
            id="update-briefing-search"
            type="search"
            value={searchQuery}
            onChange={(e) => setSearchQuery(e.target.value)}
            placeholder="Filter by name or jar…"
            className="h-7 pl-7 text-xs font-mono bg-[color:var(--wt-bg0)] border-[color:var(--wt-line)] rounded-none"
          />
        </div>
        <div className="flex flex-wrap gap-0.5 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-0.5">
          {UPDATE_VERDICT_FILTERS.map((opt) => (
            <button
              key={opt.value}
              type="button"
              onClick={() => setVerdictFilter(opt.value)}
              className={cn(
                'px-2 py-0.5 text-[0.65rem] font-mono cursor-pointer',
                verdictFilter === opt.value
                  ? 'bg-primary/20 text-primary font-bold'
                  : 'text-muted-foreground hover:text-foreground',
              )}
            >
              {opt.label}
            </button>
          ))}
        </div>
      </div>

      {visibleCount === 0 ? (
        <div className="p-12 text-center text-muted-foreground font-mono text-xs">
          <p className="font-bold text-foreground m-0">No matching updates</p>
          <p className="m-0 mt-1 text-[0.72rem]">Clear the search or pick another impact filter.</p>
        </div>
      ) : (
        <div
          className="max-h-[min(70vh,44rem)] overflow-auto divide-y divide-[color:var(--wt-line)]"
          role="list"
          aria-label="Pack update briefing"
        >
          {BRIEFING_BAND_ORDER.map((band) => {
            const rows = byBand[band];
            if (!rows.length) return null;
            const collapsed = band === 'safe' && !showSafeRows;
            return (
              <section key={band}>
                <div className="px-3 py-1.5 bg-[color:var(--wt-bg1)] text-[0.65rem] font-mono font-bold uppercase tracking-wider text-[color:var(--wt-text-mid)] flex items-center justify-between border-b border-[color:var(--wt-line)] sticky top-0 z-[1]">
                  <span className="flex items-center gap-1.5">
                    <BandIcon band={band} />
                    {briefingSectionTitle(band, rows.length)}
                  </span>
                  {band === 'safe' && rows.length > 0 ? (
                    <div className="flex items-center gap-2 font-normal normal-case tracking-normal">
                      {updates.filter((u) => u.band === 'safe').length > 8 && verdictFilter !== 'safe' ? (
                        <button
                          type="button"
                          className="text-[0.65rem] font-mono text-muted-foreground hover:text-foreground cursor-pointer"
                          onClick={() => setSafeOpen((v) => !v)}
                        >
                          {showSafeRows ? 'Hide' : 'Show'}
                        </button>
                      ) : null}
                      {canMutate && showSafeRows ? (
                        <label className="flex items-center gap-1.5 text-[0.65rem] font-mono text-muted-foreground cursor-pointer">
                          <input
                            type="checkbox"
                            checked={allSafeSelected}
                            onChange={(e) => toggleAllSafe(e.target.checked)}
                          />
                          Select all
                        </label>
                      ) : null}
                    </div>
                  ) : null}
                </div>
                {collapsed ? (
                  <p className="m-0 px-3 py-2 font-mono text-[0.7rem] text-muted-foreground">
                    {rows.length} jars with no pack blockers. Open the list if you want to review them.
                  </p>
                ) : (
                  rows.map((mod) => (
                    <BriefingRow
                      key={mod.id}
                      mod={mod}
                      canSelect={canMutate && band === 'safe'}
                      checked={selectedIds.has(mod.id)}
                      onToggle={(on) => toggleId(mod.id, on)}
                      onOpen={() => onOpenMod(mod.id)}
                    />
                  ))
                )}
              </section>
            );
          })}
        </div>
      )}

      <div className={`${FOOT} justify-between gap-3 text-xs font-mono text-[color:var(--wt-text-low)]`}>
        <span>
          {counts.breaking ? (
            <strong className="text-[color:var(--wt-danger)]">{counts.breaking} break</strong>
          ) : null}
          {counts.breaking && (counts.caution || counts.unknown || counts.safe) ? ' · ' : null}
          {counts.caution ? (
            <strong className="text-[color:var(--wt-warn)]">{counts.caution} caution</strong>
          ) : null}
          {counts.caution && (counts.unknown || counts.safe) ? ' · ' : null}
          {counts.unknown ? <span>{counts.unknown} unknown</span> : null}
          {counts.unknown && counts.safe ? ' · ' : null}
          {counts.safe ? <span>{counts.safe} safe</span> : null}
        </span>
        {canMutate ? (
          <MetaButton
            type="button"
            disabled={!selectedIds.size || applyDisabled}
            title={viewOnlyTitle}
            onClick={() => onOpenBatch([...selectedIds])}
            className="text-xs py-1 px-3 font-bold shrink-0"
          >
            {selectedIds.size
              ? `Swap ${selectedIds.size} selected jar${selectedIds.size === 1 ? '' : 's'}`
              : 'Swap selected jars'}
          </MetaButton>
        ) : null}
      </div>
    </Plate>
  );
}

function BriefingRow({
  mod,
  canSelect,
  checked,
  onToggle,
  onOpen,
}: {
  mod: DeskUpdateItem;
  canSelect: boolean;
  checked: boolean;
  onToggle: (on: boolean) => void;
  onOpen: () => void;
}) {
  const pairName = mod.related_pair_name || mod.related_pair;
  return (
    <div
      role="listitem"
      tabIndex={0}
      onClick={onOpen}
      onKeyDown={(e) => {
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          onOpen();
        }
      }}
      className="p-3 flex items-start gap-3 cursor-pointer select-none bg-[color:var(--wt-bg1)] hover:bg-[color:var(--wt-bg0)] border-b border-[color:var(--wt-line)]"
    >
      {canSelect ? (
        <input
          type="checkbox"
          className="mt-1.5 shrink-0"
          checked={checked}
          aria-label={`Select ${mod.display_name} to swap`}
          onClick={(e) => e.stopPropagation()}
          onChange={(e) => onToggle(e.target.checked)}
        />
      ) : null}
      <DeskModIcon
        mod={{ id: mod.id, display_name: mod.display_name, modrinth_icon_url: mod.modrinth_icon_url }}
        name={mod.display_name}
        size={36}
      />
      <div className="min-w-0 flex-1 space-y-1">
        <div className="flex items-center gap-2 flex-wrap">
          <span className="font-bold text-sm text-foreground">{mod.display_name}</span>
          <Badge
            variant="outline"
            className={cn(
              'rounded-none text-[0.62rem] uppercase font-bold font-mono px-1.5 py-0',
              wtSeverityBadge(bandSeverity(mod.band)),
            )}
          >
            {bandBadgeLabel(mod.band)}
          </Badge>
          {pairName ? (
            <Badge
              variant="outline"
              className="rounded-none text-[0.62rem] uppercase font-bold font-mono px-1.5 py-0 text-[color:var(--wt-warn)] border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))]"
            >
              With {pairName}
            </Badge>
          ) : null}
        </div>
        <div className="flex flex-wrap items-center gap-x-2">
          <VersionDelta version={mod.version} latest={mod.latest} />
        </div>
        {mod.impact_summary ? (
          <p className="m-0 font-sans text-xs text-muted-foreground leading-snug line-clamp-2">
            {mod.impact_summary}
          </p>
        ) : null}
      </div>
      {mod.modrinth_url ? (
        <a
          href={mod.modrinth_url}
          target="_blank"
          rel="noreferrer"
          title="Open on Modrinth"
          className="shrink-0 mt-1 text-muted-foreground hover:text-foreground"
          onClick={(e) => e.stopPropagation()}
        >
          <ExternalLink size={13} />
          <span className="sr-only">Open {mod.display_name} on Modrinth</span>
        </a>
      ) : null}
    </div>
  );
}
