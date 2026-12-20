import { useId, useState } from 'react';
import { Table } from '../Table';
import { Toggle } from '../Toggle';

export type ChartColumn = { key: string; header: string; numeric?: boolean };
type Row = Record<string, string | number>;

type Props = {
  caption: string;
  columns: ChartColumn[];
  rows: Row[];
  defaultOpen?: boolean;
};

export function ChartTable({ caption, columns, rows, defaultOpen = false }: Props) {
  const [open, setOpen] = useState(defaultOpen);
  const id = useId();
  return (
    <div>
      <Toggle checked={open} onChange={setOpen} controls={id}>
        Show as table
      </Toggle>
      <div id={id}>
        {open ? (
          <Table<Row>
            caption={caption}
            columns={columns.map((c) => ({ key: c.key, header: c.header, numeric: c.numeric, render: (r: Row) => r[c.key] }))}
            rows={rows}
            rowKey={(r) => `${rows.indexOf(r)}-${String(r[columns[0].key])}`}
          />
        ) : null}
      </div>
    </div>
  );
}
