import { useEffect, useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import { useCanWrite, VIEW_ONLY_TITLE } from '@/app/permissions';
import { Badge } from '@/components/ui/badge';
import { Input } from '@/components/ui/input';
import { Label } from '@/components/ui/label';
import { MetaButton } from '@/components/ui/desk';
import { Search } from 'lucide-react';
import { acksMapFromResponse, isIssueAcked } from '@/features/issues/helpers';
import { mergeLogErrorRows } from '@/features/mods/log-errors';
import type { LogErrorRow } from '@/features/mods/types';
import { cn, str } from '@/lib/utils';
import { wtSeverityBadge } from '@/lib/desk-chrome';
import { Plate } from '../Plate';

const HEAD =
  'flex h-11 shrink-0 items-center border-b border-[color:var(--wt-line)] px-4 bg-[color:var(--wt-bg3)]';

function modAckKey(modId: string): string {
  return `mod:${modId}`;
}

export function DeskLogErrorsPlate({
  opsBlock,
  factsErrors,
  recommendations,
  modIssues,
  hasReport,
}: {
  opsBlock: Record<string, unknown>;
  factsErrors: unknown;
  recommendations: Record<string, unknown>[];
  modIssues: Record<string, unknown>[];
  hasReport: boolean;
}) {
  const canWrite = useCanWrite();
  const qc = useQueryClient();
  const acksQ = useQuery({ queryKey: keys.issuesAcks, queryFn: api.issuesAcks });
  const [band, setBand] = useState<'active' | 'reviewed'>('active');
  const [search, setSearch] = useState('');
  const [openId, setOpenId] = useState<string | null>(null);

  const ackedModIds = useMemo(() => {
    const acks = acksMapFromResponse(acksQ.data);
    const ids: string[] = [];
    for (const key of Object.keys(acks)) {
      if (key.startsWith('mod:') && isIssueAcked(acks, key)) ids.push(key.slice(4));
    }
    for (const iss of modIssues) {
      if (iss.resolved && str(iss.mod_id)) ids.push(str(iss.mod_id));
    }
    return ids;
  }, [acksQ.data, modIssues]);

  const mergeInput = useMemo(
    () => ({
      opsBlock,
      factsErrors,
      recommendations,
      modIssues,
      hasReport,
      ackedModIds,
    }),
    [opsBlock, factsErrors, recommendations, modIssues, hasReport, ackedModIds],
  );
  const activeRows = useMemo(
    () => mergeLogErrorRows({ ...mergeInput, band: 'active' }),
    [mergeInput],
  );
  const reviewedRows = useMemo(
    () => mergeLogErrorRows({ ...mergeInput, band: 'reviewed' }),
    [mergeInput],
  );
  const rows = band === 'reviewed' ? reviewedRows : activeRows;
  const filtered = useMemo(() => {
    const q = search.trim().toLowerCase();
    if (!q) return rows;
    return rows.filter((r) =>
      [r.display_name, r.mod_id, r.explanation, r.why, r.category_label, ...(r.sample_lines || [])]
        .map((x) => str(x).toLowerCase())
        .join(' ')
        .includes(q),
    );
  }, [rows, search]);
  const selected = filtered.find((r) => r.mod_id === openId) ?? filtered[0] ?? null;

  useEffect(() => {
    setOpenId(null);
  }, [band]);

  const scanM = useMutation({
    mutationFn: () => api.modsScan(true),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: keys.opsCache });
    },
  });
  const ackM = useMutation({
    mutationFn: (payload: Record<string, unknown>) => api.ackIssue(payload),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: keys.issuesAcks });
      void qc.invalidateQueries({ queryKey: keys.opsCache });
      void qc.invalidateQueries({ queryKey: keys.issuesPeek });
    },
  });

  function markReviewed(modId: string) {
    ackM.mutate({ id: modAckKey(modId), key: modAckKey(modId), reviewed: true, ack: true });
  }

  if (!activeRows.length && !reviewedRows.length) {
    return (
      <Plate className="p-6 space-y-3">
        <p className="m-0 font-mono text-xs text-muted-foreground">No log errors in this pack.</p>
        <MetaButton
          type="button"
          disabled={!canWrite || scanM.isPending}
          title={canWrite ? undefined : VIEW_ONLY_TITLE}
          onClick={() => scanM.mutate()}
          className="text-xs py-1 px-3 font-bold"
        >
          {scanM.isPending ? 'Scanning…' : 'Scan now'}
        </MetaButton>
      </Plate>
    );
  }

  return (
    <Plate className="overflow-hidden bg-[color:var(--wt-bg1)] flex flex-col">
      <div className={`${HEAD} justify-between gap-3 flex-wrap`}>
        <div className="flex items-center gap-2">
          <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)] uppercase font-bold">Log errors</p>
          <div className="flex border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-0.5">
            {(['active', 'reviewed'] as const).map((id) => (
              <button
                key={id}
                type="button"
                onClick={() => setBand(id)}
                className={cn(
                  'px-2.5 py-1 text-xs font-mono cursor-pointer',
                  band === id ? 'bg-primary/20 text-primary font-bold' : 'text-muted-foreground',
                )}
              >
                {id === 'active' ? `Active (${activeRows.length})` : `Reviewed (${reviewedRows.length})`}
              </button>
            ))}
          </div>
        </div>
        <div className="flex items-center gap-2">
          <div className="relative min-w-[12rem] max-w-xs">
            <Search size={13} className="absolute left-3 top-1/2 -translate-y-1/2 text-muted-foreground" />
            <Label className="sr-only" htmlFor="log-error-search">
              Search log errors
            </Label>
            <Input
              id="log-error-search"
              type="search"
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              placeholder="Filter by name or id..."
              className="h-8 pl-8.5 text-xs font-mono bg-[color:var(--wt-bg0)] border-[color:var(--wt-line)] rounded-none"
            />
          </div>
          <MetaButton
            type="button"
            disabled={!canWrite || scanM.isPending}
            title={canWrite ? undefined : VIEW_ONLY_TITLE}
            onClick={() => scanM.mutate()}
            className="text-xs py-1 px-3 font-bold"
          >
            {scanM.isPending ? 'Scanning…' : 'Rescan'}
          </MetaButton>
        </div>
      </div>
      <div className="grid grid-cols-1 md:grid-cols-[minmax(0,20rem)_minmax(0,1fr)] min-h-[22rem]">
        <div className="divide-y divide-[color:var(--wt-line)] border-r border-[color:var(--wt-line)]">
          {filtered.map((row) => (
            <button
              key={row.mod_id}
              type="button"
              onClick={() => setOpenId(row.mod_id)}
              className={cn(
                'w-full text-left p-3 space-y-1 cursor-pointer',
                selected?.mod_id === row.mod_id
                  ? 'bg-primary/10 border-l-2 border-primary'
                  : 'hover:bg-[color:var(--wt-bg0)]',
              )}
            >
              <div className="flex items-center gap-2">
                <span className="font-bold text-sm text-foreground">
                  {str(row.display_name || row.mod_id)}
                </span>
                {Number.isFinite(row.total) ? (
                  <span className="text-xs font-mono tabular-nums text-[color:var(--wt-text-low)]">
                    {row.total}
                  </span>
                ) : null}
              </div>
            </button>
          ))}
        </div>
        <LogErrorDetail
          row={selected}
          band={band}
          canWrite={canWrite}
          busy={ackM.isPending}
          onMarkReviewed={markReviewed}
        />
      </div>
    </Plate>
  );
}

function LogErrorDetail({
  row,
  band,
  canWrite,
  busy,
  onMarkReviewed,
}: {
  row: LogErrorRow | null;
  band: 'active' | 'reviewed';
  canWrite: boolean;
  busy: boolean;
  onMarkReviewed: (id: string) => void;
}) {
  if (!row) {
    return (
      <div className="p-4">
        <p className="m-0 font-mono text-xs text-muted-foreground">Pick a row to see the next step.</p>
      </div>
    );
  }
  const steps = (row.fix_steps || []).map(String).filter(Boolean);
  const worry = str(row.worry_level || row.severity);
  return (
    <div className="p-4 space-y-3">
      <div className="flex items-center gap-2 flex-wrap">
        <h2 className="m-0 text-base font-bold">{str(row.display_name || row.mod_id)}</h2>
        {worry ? (
          <Badge
            variant="outline"
            className={cn('rounded-none text-[0.62rem] uppercase font-bold', wtSeverityBadge('warn'))}
          >
            {worry}
          </Badge>
        ) : null}
      </div>
      {row.explanation || row.why ? (
        <p className="m-0 font-sans text-sm">{str(row.explanation || row.why)}</p>
      ) : null}
      {steps.length ? (
        <ol className="m-0 pl-4 list-decimal space-y-1 font-sans text-sm">
          {steps.map((s) => (
            <li key={s}>{s}</li>
          ))}
        </ol>
      ) : null}
      {(row.sample_lines || []).map((line, i) => (
        <code
          key={`${row.mod_id}-${i}`}
          className="block text-[0.7rem] font-mono text-muted-foreground whitespace-pre-wrap break-all"
        >
          {line}
        </code>
      ))}
      {row.doc_url ? (
        <a
          href={row.doc_url}
          target="_blank"
          rel="noreferrer"
          className="inline-flex font-mono text-xs text-primary"
        >
          Docs
        </a>
      ) : null}
      {band === 'active' ? (
        <MetaButton
          type="button"
          disabled={!canWrite || busy}
          title={canWrite ? undefined : VIEW_ONLY_TITLE}
          onClick={() => onMarkReviewed(row.mod_id)}
          className="text-xs py-1 px-3 font-bold"
        >
          Mark reviewed
        </MetaButton>
      ) : null}
    </div>
  );
}
