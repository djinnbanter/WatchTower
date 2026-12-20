import { Table } from '../../kit/Table';
import { Tag } from '../../kit/Tag';
import type { EventRow } from './view';

/** "Joins and leaves today": the newest joins and leaves from the week ledger. */
export function JoinsLeaves({ rows, since, total }: { rows: EventRow[]; since: string | null; total: number }) {
  if (rows.length === 0) return <p className="pl-quiet">No joins or leaves yet today.</p>;
  const foot =
    total > rows.length
      ? `The last ${rows.length} joins and leaves since ${since}. Older ones are on each player's row.`
      : `All ${rows.length} joins and leaves today, since ${since}.`;
  return (
    <>
      <Table
        caption="Joins and leaves today"
        rows={rows}
        rowKey={(e) => e.id}
        columns={[
          { key: 'time', header: 'Time', render: (e) => e.clock },
          { key: 'event', header: 'Event', render: (e) => <Tag tone={e.tone}>{e.tag}</Tag> },
          {
            key: 'who',
            header: 'Player and reason',
            render: (e) => (
              <>
                <b>{e.who}</b>
                {e.why ? <span className="pl-mute"> {e.why}</span> : null}
              </>
            ),
          },
          { key: 'stayed', header: 'Stayed', render: (e) => e.stayed, numeric: true },
        ]}
      />
      <p className="pl-foot">{foot}</p>
    </>
  );
}
