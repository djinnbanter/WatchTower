import { useMemo, useState } from 'react';
import NumberFlow from '@number-flow/react';
import { Search } from 'lucide-react';
import { Badge } from '@/components/ui/badge';
import { Input } from '@/components/ui/input';
import { Label } from '@/components/ui/label';
import {
  CHANGE_GROUP_ORDER,
  changeJarLine,
  changeRowId,
  changeRowName,
  changeVersionLine,
  formatJarBytes,
  packChangesLead,
  type PackChangeKind,
} from '@/features/mods/pack-changes';
import { wtSeverityBadge, type WtSeverity } from '@/lib/desk-chrome';
import { cn, str } from '@/lib/utils';
import { Plate } from '../Plate';
import { DeskModIcon } from './DeskModIcon';

const FOOT =
  'mt-auto flex h-11 shrink-0 items-center border-t border-[color:var(--wt-line)] px-4 bg-[color:var(--wt-bg3)]';

type ListFilter = 'all' | PackChangeKind;

const KIND_LABEL: Record<PackChangeKind, string> = {
  added: 'Added',
  removed: 'Removed',
  changed: 'Swapped',
};

const KIND_SECTION: Record<PackChangeKind, string> = {
  added: 'Added to the pack',
  removed: 'Gone from the pack',
  changed: 'Jar swapped',
};

function kindSeverity(kind: PackChangeKind): WtSeverity {
  if (kind === 'added') return 'ok';
  if (kind === 'removed') return 'danger';
  return 'warn';
}

function finiteNum(v: unknown): number | null {
  if (typeof v === 'number' && Number.isFinite(v)) return v;
  if (typeof v === 'string' && v.trim()) {
    const n = Number(v);
    return Number.isFinite(n) ? n : null;
  }
  return null;
}

function matchesQuery(item: Record<string, unknown>, q: string): boolean {
  if (!q) return true;
  return [item.display_name, item.id, item.mod_id, item.jar, item.prev_jar]
    .map((p) => str(p).toLowerCase())
    .some((p) => p.includes(q));
}

export function DeskChangesPlate({
  added,
  removed,
  changed,
  catalogRows,
  onOpenMod,
}: {
  added: Record<string, unknown>[];
  removed: Record<string, unknown>[];
  changed: Record<string, unknown>[];
  catalogRows?: Record<string, unknown>[];
  onOpenMod?: (id: string) => void;
}) {
  const [search, setSearch] = useState('');
  const [filter, setFilter] = useState<ListFilter>('all');
  const q = search.trim().toLowerCase();
  const catalogById = useMemo(() => {
    const map = new Map<string, Record<string, unknown>>();
    for (const row of catalogRows ?? []) {
      const id = str(row.id);
      const mid = str(row.mod_id);
      if (id) map.set(id, row);
      if (mid && !map.has(mid)) map.set(mid, row);
    }
    return map;
  }, [catalogRows]);

  const byKind = useMemo(
    () => ({
      added: added.filter((item) => matchesQuery(item, q)),
      removed: removed.filter((item) => matchesQuery(item, q)),
      changed: changed.filter((item) => matchesQuery(item, q)),
    }),
    [added, removed, changed, q],
  );

  const visibleKinds = CHANGE_GROUP_ORDER.filter((kind) => {
    if (filter !== 'all' && filter !== kind) return false;
    return byKind[kind].length > 0;
  });

  const visibleCount =
    (filter === 'all' || filter === 'added' ? byKind.added.length : 0) +
    (filter === 'all' || filter === 'removed' ? byKind.removed.length : 0) +
    (filter === 'all' || filter === 'changed' ? byKind.changed.length : 0);

  const lead = packChangesLead(added.length, removed.length, changed.length);

  return (
    <Plate className="overflow-hidden bg-[color:var(--wt-bg1)] flex flex-col">
      <div className="flex min-h-11 shrink-0 flex-col gap-3 border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)] px-4 py-3">
        <div>
          <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)] uppercase font-bold">
            Pack jar changes
          </p>
          <p className="m-0 mt-1 font-heading text-lg font-bold tracking-tight text-foreground leading-tight">
            {lead}
          </p>
        </div>
        <div className="relative max-w-md">
          <Search size={13} className="absolute left-3 top-1/2 -translate-y-1/2 text-muted-foreground" />
          <Label className="sr-only" htmlFor="changes-search">
            Search jar changes
          </Label>
          <Input
            id="changes-search"
            type="search"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            placeholder="Filter by name or jar…"
            className="h-8 pl-8 text-xs font-mono bg-[color:var(--wt-bg0)] border-[color:var(--wt-line)] rounded-none"
          />
        </div>
      </div>

      <div className="grid grid-cols-3 border-b border-[color:var(--wt-line)]">
        {CHANGE_GROUP_ORDER.map((kind) => {
          const count = kind === 'added' ? added.length : kind === 'removed' ? removed.length : changed.length;
          const active = filter === kind;
          return (
            <button
              key={kind}
              type="button"
              onClick={() => setFilter(filter === kind ? 'all' : kind)}
              className={cn(
                'p-4 text-left cursor-pointer border-r border-[color:var(--wt-line)] last:border-r-0 hover:bg-[color:var(--wt-bg0)]',
                active && 'bg-[color:var(--wt-bg0)]',
              )}
            >
              <p className="m-0 font-mono text-[0.62rem] uppercase text-[color:var(--wt-text-low)]">
                {KIND_LABEL[kind]}
              </p>
              <p
                className={cn(
                  'm-0 font-heading text-3xl font-bold tabular-nums tracking-tight',
                  kind === 'removed' && 'text-[color:var(--wt-danger)]',
                  kind === 'added' && 'text-[color:var(--wt-ok)]',
                )}
              >
                <NumberFlow value={count} />
              </p>
            </button>
          );
        })}
      </div>

      {visibleCount === 0 ? (
        <div className="p-10 text-center font-mono text-xs text-muted-foreground">
          <p className="m-0 font-bold text-foreground">No matching jar changes</p>
          <p className="m-0 mt-1">Clear the search or pick another filter.</p>
        </div>
      ) : (
        <div
          className="max-h-[min(56vh,36rem)] overflow-auto divide-y divide-[color:var(--wt-line)]"
          role="list"
          aria-label="Pack jar changes"
        >
          {visibleKinds.map((kind) => (
            <section key={kind}>
              <div className="px-3 py-1.5 bg-[color:var(--wt-bg1)] text-[0.65rem] font-mono font-bold uppercase tracking-wider text-[color:var(--wt-text-mid)] border-b border-[color:var(--wt-line)] sticky top-0 z-[1]">
                {KIND_SECTION[kind]} ({byKind[kind].length})
              </div>
              {byKind[kind].map((item, i) => {
                const id = changeRowId(item);
                const name = changeRowName(item);
                const versions = changeVersionLine(item);
                const jars = changeJarLine(item);
                const size = formatJarBytes(finiteNum(item.size));
                const prevSize = formatJarBytes(finiteNum(item.prev_size));
                const clickable =
                  kind !== 'removed' && !!id && !!onOpenMod && catalogById.has(id);
                const cat = id ? catalogById.get(id) : undefined;
                const iconMod = cat ?? item;
                return (
                  <div
                    key={`${kind}-${id || jars || i}`}
                    role="listitem"
                    aria-label={`${KIND_LABEL[kind]} ${name}`}
                    tabIndex={clickable ? 0 : undefined}
                    onClick={clickable ? () => onOpenMod?.(id) : undefined}
                    onKeyDown={
                      clickable
                        ? (e) => {
                            if (e.key === 'Enter' || e.key === ' ') {
                              e.preventDefault();
                              onOpenMod?.(id);
                            }
                          }
                        : undefined
                    }
                    className={cn(
                      'p-3 flex items-start gap-3 select-none',
                      clickable
                        ? 'cursor-pointer hover:bg-[color:var(--wt-bg0)]'
                        : 'opacity-80',
                    )}
                  >
                    <DeskModIcon mod={iconMod} name={name} size={36} />
                    <div className="min-w-0 flex-1 space-y-0.5">
                      <div className="flex items-center gap-2 flex-wrap">
                        <span
                          className={cn(
                            'font-bold text-sm text-foreground',
                            kind === 'removed' && 'line-through text-muted-foreground',
                          )}
                        >
                          {name}
                        </span>
                        <Badge
                          variant="outline"
                          className={cn(
                            'rounded-none text-[0.62rem] uppercase font-bold font-mono px-1.5 py-0',
                            wtSeverityBadge(kindSeverity(kind)),
                          )}
                        >
                          {KIND_LABEL[kind]}
                        </Badge>
                      </div>
                      {versions ? (
                        <p className="m-0 font-mono text-[0.68rem] text-[color:var(--wt-text-low)]">
                          {versions}
                          {prevSize && size ? (
                            <>
                              <span className="mx-1.5">·</span>
                              {prevSize} → {size}
                            </>
                          ) : size ? (
                            <>
                              <span className="mx-1.5">·</span>
                              {size}
                            </>
                          ) : null}
                        </p>
                      ) : size ? (
                        <p className="m-0 font-mono text-[0.68rem] text-[color:var(--wt-text-low)]">{size}</p>
                      ) : null}
                      {jars ? (
                        <p className="m-0 font-mono text-[0.65rem] text-muted-foreground truncate">{jars}</p>
                      ) : null}
                    </div>
                  </div>
                );
              })}
            </section>
          ))}
        </div>
      )}

      <div className={`${FOOT} text-xs font-mono text-[color:var(--wt-text-low)]`}>
        Showing <strong className="text-foreground">{visibleCount}</strong> of{' '}
        {added.length + removed.length + changed.length} jar changes
      </div>
    </Plate>
  );
}
