import { useMemo, useRef, useState } from 'react';
import { useVirtualizer } from '@tanstack/react-virtual';
import { Badge } from '@/components/ui/badge';
import { Input } from '@/components/ui/input';
import { Label } from '@/components/ui/label';
import { Switch } from '@/components/ui/switch';
import { Boxes, Search, SlidersHorizontal } from 'lucide-react';
import { cn, str } from '@/lib/utils';
import {
  CATALOG_FILTERS,
  CATALOG_SORT_OPTIONS,
  sideBadgeSpecsForRow,
  sortCatalogRows,
} from '@/features/mods/catalog';
import { catalogJarCell, catalogVersionDisplay } from '@/features/mods/catalog-columns';
import { matchesCatalogFilter, modDisplayName } from '@/features/mods/side';
import type { BadgeMaps, CatalogFilter, CatalogRow, CatalogSort, Tone } from '@/features/mods/types';
import { wtSeverityBadge, type WtSeverity } from '@/lib/desk-chrome';
import { Plate } from '../Plate';
import { DeskModIcon } from './DeskModIcon';

const VIRTUALIZE_THRESHOLD = 50;
const CATALOG_ROW_ESTIMATE = 72;
const FOOT =
  'mt-auto flex h-11 shrink-0 items-center border-t border-[color:var(--wt-line)] px-4 bg-[color:var(--wt-bg3)]';

function toneToSeverity(tone: Tone): WtSeverity {
  if (tone === 'ok') return 'ok';
  if (tone === 'warn') return 'warn';
  if (tone === 'danger') return 'danger';
  if (tone === 'info') return 'info';
  return 'neutral';
}

function finiteNum(v: unknown): number | null {
  if (typeof v === 'number' && Number.isFinite(v)) return v;
  if (typeof v === 'string' && v.trim()) {
    const n = Number(v);
    return Number.isFinite(n) ? n : null;
  }
  return null;
}

function jarSizeBytes(row: CatalogRow): number | null {
  return finiteNum(row.size_bytes) ?? finiteNum(row.file_size) ?? finiteNum(row.jar_size);
}

const FILTER_CHIPS: { value: CatalogFilter; label: string }[] = [
  ...CATALOG_FILTERS,
  { value: 'both', label: 'Both' },
];

export function DeskCatalogList({
  catalogRows,
  badgeMaps,
  filter,
  onFilter,
  updatesCount,
  onUpdatesJump,
  showTechNames,
  onShowTechNamesChange,
  onOpenMod,
  onOpenEnable,
  onOpenDisable,
  canDisableMods = true,
  mutateBusy = false,
  viewOnlyTitle,
}: {
  catalogRows: CatalogRow[];
  badgeMaps: BadgeMaps;
  filter: CatalogFilter;
  onFilter: (next: CatalogFilter) => void;
  updatesCount: number;
  onUpdatesJump: () => void;
  showTechNames: boolean;
  onShowTechNamesChange: (next: boolean) => void;
  onOpenMod: (id: string) => void;
  onOpenEnable: (row: CatalogRow) => void;
  onOpenDisable: (row: CatalogRow) => void;
  canMutate?: boolean;
  canDisableMods?: boolean;
  mutateBusy?: boolean;
  viewOnlyTitle?: string;
}) {
  const [search, setSearch] = useState('');
  const [sort, setSort] = useState<CatalogSort>('name');
  const listRef = useRef<HTMLDivElement>(null);
  const hasFacts = badgeMaps.hasFacts;

  const counts = useMemo(() => {
    const out: Record<string, number> = {};
    for (const chip of FILTER_CHIPS) {
      out[chip.value] = catalogRows.filter((r) => matchesCatalogFilter(r, chip.value, hasFacts)).length;
    }
    out.all = catalogRows.length;
    return out;
  }, [catalogRows, hasFacts]);

  const filteredMods = useMemo(() => {
    const q = search.trim().toLowerCase();
    let rows = catalogRows.filter((r) => matchesCatalogFilter(r, filter, hasFacts));
    if (q) {
      rows = rows.filter((r) => {
        const name = modDisplayName(r, showTechNames).toLowerCase();
        const jar = catalogJarCell(r).raw.toLowerCase();
        const author = str(r.author).toLowerCase();
        return (
          name.includes(q) ||
          r.id.toLowerCase().includes(q) ||
          jar.includes(q) ||
          author.includes(q) ||
          str(r.modrinth_slug).toLowerCase().includes(q)
        );
      });
    }
    return sortCatalogRows(rows, sort, showTechNames);
  }, [catalogRows, search, filter, sort, hasFacts, showTechNames]);

  const virtualize = filteredMods.length >= VIRTUALIZE_THRESHOLD;
  const virtualizer = useVirtualizer({
    count: virtualize ? filteredMods.length : 0,
    getScrollElement: () => listRef.current,
    estimateSize: () => CATALOG_ROW_ESTIMATE,
    overscan: 12,
  });

  const payloadBytes = catalogRows.reduce<number | null>((acc, r) => {
    const n = jarSizeBytes(r);
    if (n == null) return acc;
    return (acc ?? 0) + n;
  }, null);

  const clientCount = counts.client ?? 0;
  const serverCount = counts.server ?? 0;
  const bothCount = counts.both ?? 0;

  return (
    <Plate className="overflow-hidden bg-[color:var(--wt-bg1)] flex flex-col">
      <div className="border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)] p-3 px-4 flex flex-col lg:flex-row lg:items-center justify-between gap-3">
        <div className="relative flex-1 min-w-[16rem] max-w-lg">
          <Search size={13} className="absolute left-3 top-1/2 -translate-y-1/2 text-muted-foreground" />
          <Label className="sr-only" htmlFor="mod-search">
            Search mods
          </Label>
          <Input
            id="mod-search"
            type="search"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            placeholder="Search by name, id, or jar..."
            className="h-8.5 pl-8.5 text-xs font-mono bg-[color:var(--wt-bg0)] border-[color:var(--wt-line)] rounded-none"
          />
        </div>

        <div className="flex flex-wrap items-center gap-2.5">
          <div className="flex items-center border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-0.5 flex-wrap">
            {FILTER_CHIPS.map((tab) => {
              const count = counts[tab.value] ?? 0;
              return (
                <button
                  key={tab.value}
                  type="button"
                  onClick={() => onFilter(tab.value)}
                  className={cn(
                    'px-2.5 py-1 text-xs font-mono transition-colors cursor-pointer',
                    filter === tab.value
                      ? 'bg-primary/20 text-primary font-bold'
                      : 'text-muted-foreground hover:text-foreground',
                  )}
                >
                  {tab.label}
                  <span className="ml-1 text-[0.68rem] tabular-nums">({count})</span>
                </button>
              );
            })}
            <button
              type="button"
              onClick={onUpdatesJump}
              className={cn(
                'px-2.5 py-1 text-xs font-mono transition-colors cursor-pointer',
                updatesCount > 0
                  ? 'text-emerald-400 font-semibold hover:text-emerald-300'
                  : 'text-muted-foreground hover:text-foreground',
              )}
            >
              Updates
              <span className="ml-1 text-[0.68rem] tabular-nums">({updatesCount})</span>
            </button>
          </div>

          <label className="flex items-center gap-1.5 font-mono text-xs text-muted-foreground cursor-pointer select-none">
            <input
              type="checkbox"
              checked={showTechNames}
              onChange={(e) => onShowTechNamesChange(e.target.checked)}
              className="accent-[color:var(--wt-accent)]"
            />
            Tech names
          </label>

          <div className="flex items-center gap-1.5 text-muted-foreground">
            <SlidersHorizontal size={13} />
            <select
              value={sort}
              onChange={(e) => setSort(e.target.value as CatalogSort)}
              aria-label="Sort mods"
              className="h-8 bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)] px-2 text-xs font-mono text-foreground focus:outline-none cursor-pointer rounded-none"
            >
              {CATALOG_SORT_OPTIONS.map((o) => (
                <option key={o.value} value={o.value}>
                  {o.label}
                </option>
              ))}
            </select>
          </div>
        </div>
      </div>

      {filteredMods.length === 0 ? (
        <div className="p-16 text-center text-muted-foreground font-mono text-xs">
          <Boxes size={28} className="mx-auto mb-2 opacity-40" />
          <p className="font-bold text-foreground m-0">No matching mods found</p>
          <p className="text-[0.72rem] mt-1">Try clearing your search query or switching active side filters.</p>
        </div>
      ) : virtualize ? (
        <div
          ref={listRef}
          className="max-h-[min(70vh,44rem)] overflow-auto"
          role="list"
          aria-label="Installed mods"
        >
          <div style={{ height: `${virtualizer.getTotalSize()}px`, width: '100%', position: 'relative' }}>
            {virtualizer.getVirtualItems().map((virt) => {
              const row = filteredMods[virt.index];
              if (!row) return null;
              return (
                <div
                  key={row.id}
                  data-index={virt.index}
                  ref={virtualizer.measureElement}
                  role="listitem"
                  style={{
                    position: 'absolute',
                    top: 0,
                    left: 0,
                    width: '100%',
                    transform: `translateY(${virt.start}px)`,
                  }}
                >
                  <DeskCatalogRow
                    row={row}
                    badgeMaps={badgeMaps}
                    showTechNames={showTechNames}
                    onOpenMod={onOpenMod}
                    onOpenEnable={onOpenEnable}
                    onOpenDisable={onOpenDisable}
                    canDisableMods={canDisableMods}
                    mutateBusy={mutateBusy}
                    viewOnlyTitle={viewOnlyTitle}
                  />
                </div>
              );
            })}
          </div>
        </div>
      ) : (
        <div className="divide-y divide-[color:var(--wt-line)]" role="list" aria-label="Installed mods">
          {filteredMods.map((row) => (
            <DeskCatalogRow
              key={row.id}
              row={row}
              badgeMaps={badgeMaps}
              showTechNames={showTechNames}
              onOpenMod={onOpenMod}
              onOpenEnable={onOpenEnable}
              onOpenDisable={onOpenDisable}
              canDisableMods={canDisableMods}
              mutateBusy={mutateBusy}
              viewOnlyTitle={viewOnlyTitle}
            />
          ))}
        </div>
      )}

      <div className={`${FOOT} justify-between text-xs font-mono text-[color:var(--wt-text-low)]`}>
        <span>
          Showing <strong className="text-foreground">{filteredMods.length}</strong> of {catalogRows.length} mods
        </span>
        <div className="flex items-center gap-4">
          <span>
            Client: {clientCount} · Server: {serverCount} · Dual: {bothCount}
          </span>
          {payloadBytes != null ? (
            <span>
              Total Payload:{' '}
              <strong className="text-foreground">{(payloadBytes / (1024 * 1024)).toFixed(1)} MB</strong>
            </span>
          ) : null}
        </div>
      </div>
    </Plate>
  );
}

function DeskCatalogRow({
  row,
  badgeMaps,
  showTechNames,
  onOpenMod,
  onOpenEnable,
  onOpenDisable,
  canDisableMods = true,
  mutateBusy,
  viewOnlyTitle,
}: {
  row: CatalogRow;
  badgeMaps: BadgeMaps;
  showTechNames: boolean;
  onOpenMod: (id: string) => void;
  onOpenEnable: (row: CatalogRow) => void;
  onOpenDisable: (row: CatalogRow) => void;
  canDisableMods?: boolean;
  mutateBusy?: boolean;
  viewOnlyTitle?: string;
}) {
  const title = modDisplayName(row, showTechNames);
  const jar = catalogJarCell(row);
  const version = catalogVersionDisplay(str(row.version));
  const author = str(row.author);
  const description = str(row.description) || str(row.modrinth_description);
  const isDisabled = row.disabled === true;
  const badges = sideBadgeSpecsForRow(row, badgeMaps);
  const size = jarSizeBytes(row);
  const disableDisabled = !canDisableMods || mutateBusy || !jar.raw;

  return (
    <div
      role="listitem"
      tabIndex={0}
      onClick={() => onOpenMod(row.id)}
      onKeyDown={(e) => {
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          onOpenMod(row.id);
        }
      }}
      className={cn(
        'p-3.5 transition-all cursor-pointer group flex flex-col md:flex-row md:items-center justify-between gap-3 select-none border-b border-[color:var(--wt-line)]',
        isDisabled ? 'opacity-50 bg-zinc-950/40' : 'bg-[color:var(--wt-bg1)] hover:bg-[color:var(--wt-bg0)]',
      )}
    >
      <div className="flex items-start gap-3.5 min-w-0 flex-1">
        <DeskModIcon mod={row} name={title} size={44} />
        <div className="min-w-0 space-y-1">
          <div className="flex items-center gap-2 flex-wrap">
            <span className="font-bold text-sm text-foreground group-hover:text-primary transition-colors">
              {title}
            </span>
            {author && !showTechNames ? (
              <span className="text-xs font-mono text-muted-foreground">
                by <strong className="text-foreground">{author}</strong>
              </span>
            ) : null}
            {badges.map((b) => (
              <Badge
                key={b.key}
                variant="outline"
                className={cn(
                  'rounded-none text-[0.62rem] uppercase font-bold font-mono px-1.5 py-0',
                  wtSeverityBadge(toneToSeverity(b.tone)),
                )}
              >
                {b.label}
              </Badge>
            ))}
          </div>

          {description ? (
            <p className="font-sans text-xs text-muted-foreground truncate max-w-2xl m-0 leading-relaxed">
              {description}
            </p>
          ) : null}

          <div className="flex flex-wrap items-center gap-x-3 gap-y-0.5 text-xs font-mono text-[color:var(--wt-text-low)] pt-0.5">
            {version !== '—' ? <span className="font-bold text-foreground">{version}</span> : null}
            {version !== '—' && jar.display !== '—' ? <span>·</span> : null}
            {jar.display !== '—' ? (
              <code className="text-[0.7rem] text-muted-foreground truncate max-w-xs">{jar.display}</code>
            ) : null}
            {size != null ? (
              <>
                {(version !== '—' || jar.display !== '—') ? <span>·</span> : null}
                <span className="tabular-nums font-semibold">{(size / (1024 * 1024)).toFixed(1)} MB</span>
              </>
            ) : null}
          </div>
        </div>
      </div>

      <div
        className="flex items-center gap-3 shrink-0 self-end md:self-center"
        onClick={(e) => e.stopPropagation()}
        onKeyDown={(e) => e.stopPropagation()}
      >
        {jar.raw ? (
          <Switch
            size="sm"
            checked={!isDisabled}
            disabled={disableDisabled}
            title={canDisableMods ? (isDisabled ? 'Enable mod' : 'Disable mod') : viewOnlyTitle}
            aria-label={isDisabled ? 'Enable mod' : 'Disable mod'}
            onCheckedChange={(next) => {
              if (next) {
                if (isDisabled) onOpenEnable(row);
              } else if (!isDisabled) {
                onOpenDisable(row);
              }
            }}
          />
        ) : (
          <span className="font-mono text-xs text-muted-foreground">—</span>
        )}
      </div>
    </div>
  );
}
