import { useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { getJson } from '../../api/client';
import { Button } from '../../kit/Button';
import { Dialog } from '../../kit/Dialog';
import { copyText } from '../../lib/copyText';
import { ErrorPanel } from '../../kit/ErrorPanel';
import { Table, type Column } from '../../kit/Table';
import type { PointRow } from './problemDetail';
import {
  filterPointLines,
  olderLogsNote,
  pointLinesCopy,
  pointLinesQuery,
  pointLinesSub,
  pointLinesTitle,
  readPointLines,
  type PointLine,
  type PointLinesAnswer,
} from './problemLines';
import type { ProblemCard } from './problemsView';
import './mods-problems.css';

const PARSED: Column<PointLine>[] = [
  { key: 'file', header: 'Recipe file', render: (l) => <span className="md-mono mp-pl-cell">{l.file}</span> },
  { key: 'missing', header: 'Missing item', render: (l) => <span className="md-mono mp-pl-cell">{l.missing}</span> },
];

const RAW: Column<PointLine>[] = [
  { key: 'text', header: 'Line', render: (l) => <span className="md-mono mp-pl-cell">{l.text}</span> },
];

type Props = {
  card: ProblemCard;
  row: PointRow | null;
  onClose: () => void;
};

/** Every recipe of one problem mod that points at one mod, with a filter and a copy button. */
export function ProblemLinesDialog({ card, row, onClose }: Props) {
  const open = row !== null;
  const [filter, setFilter] = useState('');
  const [copied, setCopied] = useState<'' | 'done' | 'failed'>('');
  const q = useQuery({
    queryKey: ['mod-log-lines', card.modId, row?.key ?? ''],
    queryFn: () => getJson<PointLinesAnswer>('/api/mods/log-lines', pointLinesQuery(card, row!)),
    enabled: open,
    staleTime: 30_000,
    retry: false,
  });
  const view = useMemo(() => (q.data ? readPointLines(q.data, card.displayName) : null), [q.data, card.displayName]);
  const shown = useMemo(() => (view ? filterPointLines(view.lines, filter) : []), [view, filter]);

  function close() {
    setFilter('');
    setCopied('');
    onClose();
  }

  async function copy() {
    const outcome = await copyText(pointLinesCopy(shown));
    setCopied(outcome === 'copied' ? 'done' : '');
  }

  return (
    <Dialog
      open={open}
      title={row ? pointLinesTitle(card, row) : ''}
      subtitle={row ? pointLinesSub(row, q.data?.total) : undefined}
      onClose={close}
    >
      <div className="mp-pl">
        {q.isPending && open ? <p className="mp-pl-note">Loading the recipes.</p> : null}
        {q.isError ? (
          <ErrorPanel what="These recipes" asked="the log lines for this mod" error={q.error} onRetry={() => void q.refetch()} />
        ) : null}
        {view ? (
          <>
            {view.lines.length > 0 ? (
              <div className="mp-pl-tools">
                <input
                  type="search"
                  className="mp-pl-filter"
                  value={filter}
                  onChange={(e) => setFilter(e.target.value)}
                  placeholder="Filter by file or item"
                  aria-label="Filter the recipes"
                />
                <Button kind="ghost" small onClick={() => void copy()} disabled={shown.length === 0}>
                  {copied === 'done' ? 'Copied' : 'Copy list'}
                </Button>
                {copied === 'failed' ? (
                  <span className="md-inline-error" role="alert">
                    This browser blocked the copy.
                  </span>
                ) : null}
              </div>
            ) : null}
            <p className="mp-pl-note">
              {view.note}
              {filter.trim() && view.lines.length > 0 ? ` ${shown.length.toLocaleString('en-US')} match the filter.` : ''}
            </p>
            {view.unsorted ? <p className="mp-pl-note">{view.unsorted}</p> : null}
            {row && q.data && !q.data.log_missing && olderLogsNote(row, q.data.total) ? (
              <p className="mp-pl-note">{olderLogsNote(row, q.data.total)}</p>
            ) : null}
            {shown.length > 0 ? (
              <Table
                caption={view.parsed ? 'Recipe files and the items they miss' : 'Log lines'}
                columns={view.parsed ? PARSED : RAW}
                rows={shown}
                rowKey={(l) => l.key}
              />
            ) : null}
          </>
        ) : null}
      </div>
    </Dialog>
  );
}
