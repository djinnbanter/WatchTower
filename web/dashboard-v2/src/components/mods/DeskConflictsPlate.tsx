import { useMemo, useState } from 'react';
import { Badge } from '@/components/ui/badge';
import { Input } from '@/components/ui/input';
import { Label } from '@/components/ui/label';
import { MetaButton } from '@/components/ui/desk';
import { Search } from 'lucide-react';
import { asArray, cn, str } from '@/lib/utils';
import { wtSeverityBadge, type WtSeverity } from '@/lib/desk-chrome';
import { Plate } from '../Plate';

const HEAD =
  'flex h-11 shrink-0 items-center border-b border-[color:var(--wt-line)] px-4 bg-[color:var(--wt-bg3)]';

type ConflictRow = {
  key: string;
  mod_id: string;
  title: string;
  why: string;
  severity: string;
  category: string;
  fix: string;
  fix_steps: string[];
  action: string;
  action_detail: string;
  sample_line: string;
  modrinth_url: string;
  doc_url: string;
  count: number;
};

function severityOf(sev: string): WtSeverity {
  const s = sev.toLowerCase();
  if (s === 'critical' || s === 'danger' || s === 'error') return 'danger';
  if (s === 'warning' || s === 'warn') return 'warn';
  if (s === 'info' || s === 'informational') return 'info';
  return 'neutral';
}

function severityLabel(sev: string): string {
  const s = sev.toLowerCase();
  if (s === 'critical' || s === 'danger') return 'Critical';
  if (s === 'warning' || s === 'warn') return 'Warning';
  if (s === 'info' || s === 'informational') return 'Info';
  return sev || 'Unknown';
}

function categoryLabel(cat: string): string {
  if (!cat) return 'Conflict';
  return cat.replaceAll('_', ' ');
}

function normalizeRow(raw: Record<string, unknown>, index: number): ConflictRow {
  const id = str(raw.mod_id ?? raw.id);
  const steps = Array.isArray(raw.fix_steps)
    ? (raw.fix_steps as unknown[]).map(String).filter(Boolean)
    : str(raw.fix)
      ? [str(raw.fix)]
      : asArray(raw.hints).map(String).filter(Boolean);
  return {
    key: `${id || 'row'}-${index}`,
    mod_id: id,
    title: str(raw.title || raw.summary || id) || 'Unknown mod',
    why: str(raw.why ?? raw.narrative ?? raw.message ?? raw.reason ?? raw.detail),
    severity: str(raw.severity, 'warning'),
    category: str(raw.category ?? raw.kind),
    fix: str(raw.fix),
    fix_steps: steps,
    action: str(raw.action),
    action_detail: str(raw.action_detail),
    sample_line: str(raw.sample_line),
    modrinth_url: str(raw.modrinth_url),
    doc_url: str(raw.doc_url),
    count: typeof raw.count === 'number' ? raw.count : Number(raw.count) || 0,
  };
}

export function DeskConflictsPlate({
  rows,
  onOpenMod,
}: {
  rows: Record<string, unknown>[];
  onOpenMod?: (id: string) => void;
}) {
  const [search, setSearch] = useState('');
  const [openKey, setOpenKey] = useState<string | null>(null);
  const normalized = useMemo(
    () => rows.map((row, i) => normalizeRow(row, i)),
    [rows],
  );
  const filtered = useMemo(() => {
    const q = search.trim().toLowerCase();
    if (!q) return normalized;
    return normalized.filter(
      (r) =>
        r.title.toLowerCase().includes(q) ||
        r.mod_id.toLowerCase().includes(q) ||
        r.why.toLowerCase().includes(q),
    );
  }, [normalized, search]);
  const selected = filtered.find((r) => r.key === openKey) ?? filtered[0] ?? null;

  if (!rows.length) {
    return (
      <Plate className="p-6">
        <p className="m-0 font-mono text-xs text-muted-foreground">No conflicts in this pack.</p>
      </Plate>
    );
  }

  return (
    <Plate className="overflow-hidden bg-[color:var(--wt-bg1)] flex flex-col">
      <div className={`${HEAD} justify-between gap-3`}>
        <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)] uppercase font-bold">Conflicts</p>
        <div className="relative min-w-[12rem] max-w-xs flex-1">
          <Search size={13} className="absolute left-3 top-1/2 -translate-y-1/2 text-muted-foreground" />
          <Label className="sr-only" htmlFor="conflict-search">
            Search conflicts
          </Label>
          <Input
            id="conflict-search"
            type="search"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            placeholder="Filter by name or id..."
            className="h-8 pl-8.5 text-xs font-mono bg-[color:var(--wt-bg0)] border-[color:var(--wt-line)] rounded-none"
          />
        </div>
      </div>
      <div className="grid grid-cols-1 md:grid-cols-[minmax(0,20rem)_minmax(0,1fr)] min-h-[22rem]">
        <div className="divide-y divide-[color:var(--wt-line)] border-r border-[color:var(--wt-line)]">
          {filtered.map((row) => (
            <button
              key={row.key}
              type="button"
              onClick={() => setOpenKey(row.key)}
              className={cn(
                'w-full text-left p-3 space-y-1 cursor-pointer',
                selected?.key === row.key
                  ? 'bg-primary/10 border-l-2 border-primary'
                  : 'hover:bg-[color:var(--wt-bg0)]',
              )}
            >
              <div className="flex items-center gap-2 flex-wrap">
                <span className="font-bold text-sm text-foreground">{row.title}</span>
                <Badge
                  variant="outline"
                  className={cn(
                    'text-[0.62rem] uppercase font-bold font-mono px-1.5 py-0 rounded-none',
                    wtSeverityBadge(severityOf(row.severity)),
                  )}
                >
                  {severityLabel(row.severity)}
                </Badge>
              </div>
              {row.why ? (
                <p className="m-0 font-sans text-xs text-muted-foreground truncate">{row.why}</p>
              ) : null}
            </button>
          ))}
        </div>
        <div className="p-4 space-y-3">
          {selected ? (
            <>
              <div>
                <p className="m-0 font-mono text-[0.62rem] uppercase text-[color:var(--wt-text-low)]">
                  {categoryLabel(selected.category)}
                </p>
                <h2 className="m-0 mt-1 text-base font-bold">{selected.title}</h2>
                {selected.mod_id ? (
                  <p className="m-0 mt-0.5 font-mono text-xs text-muted-foreground">{selected.mod_id}</p>
                ) : null}
              </div>
              {selected.why ? (
                <div>
                  <h3 className="m-0 font-mono text-xs font-bold uppercase text-[color:var(--wt-text-low)]">
                    What happened
                  </h3>
                  <p className="m-0 mt-1 font-sans text-sm text-foreground">{selected.why}</p>
                </div>
              ) : null}
              {selected.fix || selected.fix_steps.length ? (
                <div>
                  <h3 className="m-0 font-mono text-xs font-bold uppercase text-[color:var(--wt-text-low)]">
                    Next steps
                  </h3>
                  {selected.fix ? (
                    <p className="m-0 mt-1 font-sans text-sm">{selected.fix}</p>
                  ) : null}
                  {selected.fix_steps.filter((step) => step !== selected.fix).length ? (
                    <ol className="m-0 mt-2 pl-4 list-decimal space-y-1 font-sans text-sm">
                      {selected.fix_steps
                        .filter((step) => step !== selected.fix)
                        .map((step) => (
                          <li key={step}>{step}</li>
                        ))}
                    </ol>
                  ) : null}
                </div>
              ) : null}
              {selected.sample_line ? (
                <code className="block text-[0.7rem] font-mono text-muted-foreground whitespace-pre-wrap break-all">
                  {selected.sample_line}
                </code>
              ) : null}
              <div className="flex flex-wrap gap-2">
                {selected.mod_id && onOpenMod ? (
                  <MetaButton
                    type="button"
                    onClick={() => onOpenMod(selected.mod_id)}
                    className="text-xs py-1 px-3 font-bold"
                  >
                    Open in library
                  </MetaButton>
                ) : null}
                {selected.modrinth_url || selected.doc_url ? (
                  <a
                    href={selected.modrinth_url || selected.doc_url}
                    target="_blank"
                    rel="noreferrer"
                    className="inline-flex items-center border border-[color:var(--wt-line)] px-3 py-1 font-mono text-xs text-primary"
                  >
                    Docs / Modrinth
                  </a>
                ) : null}
              </div>
            </>
          ) : (
            <p className="m-0 font-mono text-xs text-muted-foreground">Pick a row to see the next step.</p>
          )}
        </div>
      </div>
    </Plate>
  );
}
