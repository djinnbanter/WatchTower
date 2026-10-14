import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import { Badge } from '@/components/ui/badge';
import { Input } from '@/components/ui/input';
import { Label } from '@/components/ui/label';
import { MetaButton } from '@/components/ui/desk';
import { Search } from 'lucide-react';
import { guessModIdFromConfigPath } from '@/features/mods/config-paths';
import { asArray, asRecord, str } from '@/lib/utils';
import { Plate } from '../Plate';

const HEAD =
  'flex h-11 shrink-0 items-center border-b border-[color:var(--wt-line)] px-4 bg-[color:var(--wt-bg3)]';

export function DeskForensicsPlate({
  factsOptional,
  hasReport,
  onOpenSettings,
  onOpenConfigPath,
}: {
  factsOptional: Record<string, unknown>;
  hasReport: boolean;
  onOpenSettings?: () => void;
  onOpenConfigPath?: (path: string, modId: string | null) => void;
}) {
  const statusQ = useQuery({
    queryKey: keys.forensicsStatus,
    queryFn: api.forensicsStatus,
  });
  const [search, setSearch] = useState('');
  const status = asRecord(statusQ.data);
  const mf = asRecord(factsOptional.mod_forensics);
  const deep = asRecord(status.mods_deep);
  const health =
    Array.isArray(deep.config_health) && deep.config_health.length
      ? asArray<Record<string, unknown>>(deep.config_health)
      : asArray<Record<string, unknown>>(factsOptional.config_health);
  const corrupt =
    Array.isArray(deep.corrupt_jars) && deep.corrupt_jars.length
      ? asArray<Record<string, unknown>>(deep.corrupt_jars)
      : asArray<Record<string, unknown>>(mf.corrupt_jars);
  const q = search.trim().toLowerCase();
  const corruptFiltered = q
    ? corrupt.filter(
        (c) =>
          str(c.path).toLowerCase().includes(q) ||
          str(c.reason).toLowerCase().includes(q) ||
          str(c.source).toLowerCase().includes(q),
      )
    : corrupt;
  const healthFiltered = q
    ? health.filter(
        (c) => str(c.path).toLowerCase().includes(q) || str(c.reason).toLowerCase().includes(q),
      )
    : health;
  const index = asRecord(status.index);
  const indexState = str(index.state ?? mf.class_index_status, '—');
  const masterOff = asRecord(status.config).mod_forensics_scan === false;
  const skipped = masterOff || indexState === 'skipped';
  const jarCount = index.jar_count;
  const entryCount = index.entry_count;
  const stale = !!index.stale;

  if (skipped) {
    return (
      <Plate className="p-6 space-y-3">
        <p className="m-0 font-mono text-sm font-bold">Forensics is off</p>
        <p className="m-0 font-mono text-xs text-muted-foreground">
          Turn on jar forensics in Settings if you want WatchTower to index jars, find which jar owns a
          class, scan for corrupt files, and check config health.
        </p>
        {onOpenSettings ? (
          <MetaButton type="button" onClick={onOpenSettings} className="text-xs py-1 px-3 font-bold">
            Open Settings
          </MetaButton>
        ) : null}
      </Plate>
    );
  }

  return (
    <div className="space-y-3">
      <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
        <div className={`${HEAD} justify-between gap-3`}>
          <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)] uppercase font-bold">Forensics</p>
          <div className="flex items-center gap-2">
            <div className="relative min-w-[12rem]">
              <Search size={13} className="absolute left-3 top-1/2 -translate-y-1/2 text-muted-foreground" />
              <Label className="sr-only" htmlFor="forensics-search">
                Search forensics
              </Label>
              <Input
                id="forensics-search"
                type="search"
                value={search}
                onChange={(e) => setSearch(e.target.value)}
                placeholder="Search corrupt jars or config paths…"
                className="h-8 pl-8.5 text-xs font-mono bg-[color:var(--wt-bg0)] border-[color:var(--wt-line)] rounded-none"
              />
            </div>
            <MetaButton
              type="button"
              disabled={statusQ.isFetching}
              onClick={() => void statusQ.refetch()}
              className="text-xs py-1 px-3 font-bold"
            >
              {statusQ.isFetching ? 'Refreshing…' : 'Refresh'}
            </MetaButton>
          </div>
        </div>
        <div className="grid grid-cols-1 md:grid-cols-3 divide-y md:divide-y-0 md:divide-x divide-[color:var(--wt-line)]">
          <div className="p-4">
            <p className="m-0 font-mono text-[0.62rem] uppercase text-[color:var(--wt-text-low)]">Class index</p>
            <div className="mt-1 flex items-center gap-2">
              <Badge
                variant="outline"
                className={
                  stale
                    ? 'rounded-none text-[0.62rem] uppercase'
                    : 'rounded-none text-[0.62rem] uppercase'
                }
              >
                {indexState}
              </Badge>
              {stale ? (
                <Badge variant="outline" className="rounded-none text-[0.62rem] uppercase">
                  stale
                </Badge>
              ) : null}
            </div>
            <p className="m-0 mt-1 font-mono text-xs text-muted-foreground">
              {jarCount != null ? `${jarCount} jars · ${entryCount ?? 0} entries` : 'From live status / last report'}
            </p>
          </div>
          <div className="p-4">
            <p className="m-0 font-mono text-[0.62rem] uppercase text-[color:var(--wt-text-low)]">Corrupt jars</p>
            <p className="m-0 mt-1 font-mono text-lg font-bold">{corrupt.length}</p>
          </div>
          <div className="p-4">
            <p className="m-0 font-mono text-[0.62rem] uppercase text-[color:var(--wt-text-low)]">Config health</p>
            <p className="m-0 mt-1 font-mono text-lg font-bold">{health.length}</p>
            {!hasReport ? (
              <p className="m-0 mt-1 font-mono text-xs text-muted-foreground">Awaiting a report</p>
            ) : null}
          </div>
        </div>
      </Plate>

      <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
        <div className={HEAD}>
          <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)] uppercase font-bold">Corrupt jars</p>
        </div>
        {corruptFiltered.length === 0 ? (
          <p className="m-0 p-4 font-mono text-xs text-muted-foreground">No corrupt jars listed.</p>
        ) : (
          <div className="divide-y divide-[color:var(--wt-line)]">
            {corruptFiltered.map((c, i) => (
              <div key={str(c.path) || String(i)} className="p-4 space-y-1">
                <p className="m-0 font-mono text-xs font-bold break-all">{str(c.path) || '—'}</p>
                <p className="m-0 font-mono text-xs text-muted-foreground">
                  {str(c.source) || 'scan'} · {str(c.reason) || 'unreadable jar'}
                </p>
              </div>
            ))}
          </div>
        )}
      </Plate>

      <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
        <div className={HEAD}>
          <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)] uppercase font-bold">Config health</p>
        </div>
        {healthFiltered.length === 0 ? (
          <p className="m-0 p-4 font-mono text-xs text-muted-foreground">No config health findings.</p>
        ) : (
          <div className="divide-y divide-[color:var(--wt-line)]">
            {healthFiltered.map((c, i) => {
              const path = str(c.path);
              const isConfig = path.replace(/\\/g, '/').toLowerCase().startsWith('config/');
              const modId = isConfig ? guessModIdFromConfigPath(path) : null;
              const clickable = isConfig && !!onOpenConfigPath;
              const inner = (
                <>
                  <p className="m-0 font-mono text-xs font-bold break-all">{path || '—'}</p>
                  <p className="m-0 font-sans text-xs text-muted-foreground">{str(c.reason) || '—'}</p>
                </>
              );
              return clickable ? (
                <button
                  key={path || String(i)}
                  type="button"
                  className="w-full text-left p-4 space-y-1 hover:bg-[color:var(--wt-bg0)] cursor-pointer"
                  onClick={() => onOpenConfigPath?.(path, modId)}
                >
                  {inner}
                </button>
              ) : (
                <div key={path || String(i)} className="p-4 space-y-1">
                  {inner}
                </div>
              );
            })}
          </div>
        )}
      </Plate>
    </div>
  );
}
