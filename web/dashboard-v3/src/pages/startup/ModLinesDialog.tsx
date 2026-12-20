import { useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { getJson } from '../../api/client';
import { Button } from '../../kit/Button';
import { Dialog } from '../../kit/Dialog';
import { copyText } from '../../lib/copyText';
import { ErrorPanel } from '../../kit/ErrorPanel';
import { Table } from '../../kit/Table';
import type { Column } from '../../kit/Table';
import {
  filterModLines,
  modLinesCopy,
  modLinesEmpty,
  modLinesSub,
  stripLinePrefix,
  type ModLogLine,
  type ModLogLines,
} from './modLines';
import '../mods/mods-problems.css';

export type { ModLogLine, ModLogLines } from './modLines';

const COLUMNS: Column<ModLogLine>[] = [
  { key: 'time', header: 'Time', render: (l) => <span className="su-ll-time">{l.time}</span> },
  { key: 'level', header: 'Level', render: (l) => <span className="su-ll-level">{l.level}</span> },
  { key: 'text', header: 'Line', render: (l) => <span className="su-ll-text">{stripLinePrefix(l.text)}</span> },
];

type Props = {
  open: boolean;
  modId: string;
  modName: string;
  onClose: () => void;
};

/** Every log line one mod wrote during this start, with a filter and a copy button. Same frame as the recipe popup. */
export function ModLinesDialog({ open, modId, modName, onClose }: Props) {
  const [filter, setFilter] = useState('');
  const [copied, setCopied] = useState<'' | 'done' | 'failed'>('');
  const q = useQuery({
    queryKey: ['mod-log-lines', modId],
    queryFn: () => getJson<ModLogLines>('/api/mods/log-lines', { mod: modId }),
    enabled: open,
    staleTime: 30_000,
    retry: false,
  });
  const data = q.data;
  const shown = useMemo(() => (data ? filterModLines(data.lines, filter) : []), [data, filter]);
  const empty = data ? modLinesEmpty(data) : '';

  function close() {
    setFilter('');
    setCopied('');
    onClose();
  }

  async function copy() {
    const outcome = await copyText(modLinesCopy(shown));
    setCopied(outcome === 'copied' ? 'done' : '');
  }

  return (
    <Dialog open={open} title={`Log lines for ${modName}`} subtitle={data ? modLinesSub(data) || undefined : undefined} onClose={close}>
      <div className="su-ll">
        {q.isPending && open ? <p className="su-ll-note su-ll-pad">Loading the lines.</p> : null}
        {q.isError ? (
          <div className="su-ll-pad">
            <ErrorPanel what="These lines" asked="the log lines for this mod" error={q.error} onRetry={() => void q.refetch()} />
          </div>
        ) : null}
        {empty ? <p className="su-ll-note su-ll-pad">{empty}</p> : null}
        {data && data.lines.length > 0 ? (
          <>
            <div className="su-ll-tools">
              <input
                type="search"
                className="mp-pl-filter"
                value={filter}
                onChange={(e) => setFilter(e.target.value)}
                placeholder="Filter the lines"
                aria-label="Filter the lines"
              />
              <Button kind="ghost" small onClick={() => void copy()} disabled={shown.length === 0}>
                {copied === 'done' ? 'Copied' : 'Copy list'}
              </Button>
              {copied === 'failed' ? (
                <span className="md-inline-error" role="alert">
                  This browser blocked the copy.
                </span>
              ) : null}
              {filter.trim() ? <span className="su-ll-note">{shown.length.toLocaleString('en-US')} match the filter.</span> : null}
            </div>
            <div className="su-ll-body">
              {shown.length > 0 ? (
                <Table caption="Log lines" columns={COLUMNS} rows={shown} rowKey={(_l, i) => String(i)} />
              ) : (
                <p className="su-ll-note su-ll-pad">No line matches that filter.</p>
              )}
            </div>
          </>
        ) : null}
      </div>
    </Dialog>
  );
}
