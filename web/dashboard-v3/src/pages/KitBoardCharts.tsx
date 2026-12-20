import { useState } from 'react';
import { AreaLine, DayColumns, SegmentBar, TickBars } from '../kit/charts/boardCharts';
import type { DayColumn } from '../kit/charts/boardCharts';
import { ariaSegments } from '../kit/charts';
import type { Segment } from '../kit/charts';

// Sample numbers match the boards: DeskOverview start (142 s), tick per day with a Friday crash,
// DeskActivity week, DeskLive tick time.
const START: Segment[] = [
  { label: 'Mod construct', value: 41.6, tone: 'ink' },
  { label: 'Registry freeze', value: 27.3, tone: 'ch-disk' },
  { label: 'Common setup', value: 22.8, tone: 'ch-sand' },
  { label: 'Datapack and loot load', value: 33.1, tone: 'ch-cpu' },
  { label: 'Server start', value: 17.2, tone: 'faint' },
];

const DISK: Segment[] = [
  { label: 'Backups', value: 182, tone: 'ch-disk' },
  { label: 'World', value: 261, tone: 'ink' },
  { label: 'Rest of the server', value: 74, tone: 'ch-cpu' },
  { label: 'Other files', value: 58, tone: 'wash-disk-other' },
  { label: 'Free', value: 425, tone: 'faint' },
];

const TICKS = [
  { label: 'Sun', value: 28 },
  { label: 'Mon', value: 30 },
  { label: 'Tue', value: 29 },
  { label: 'Wed', value: 31 },
  { label: 'Thu', value: 33 },
  { label: 'Fri', value: 29, flag: 'Crash on Friday', mark: 'crash' },
  { label: 'Sat', value: 37 },
];

const OVER = TICKS.map((p, i) => (i === 4 ? { ...p, value: 54 } : p));

const DAYS: DayColumn[] = [
  { id: 'sun', label: 'Sun 25', parts: [{ id: 'player', value: 6, tone: 'act-player' }, { id: 'server', value: 1, tone: 'act-server' }] },
  { id: 'mon', label: 'Mon 26', parts: [{ id: 'player', value: 9, tone: 'act-player' }, { id: 'change', value: 2, tone: 'act-change' }] },
  { id: 'tue', label: 'Tue 27', parts: [] },
  { id: 'wed', label: 'Wed 28', parts: [{ id: 'player', value: 7, tone: 'act-player' }, { id: 'problem', value: 2, tone: 'act-problem' }, { id: 'backup', value: 1, tone: 'act-backup' }] },
  { id: 'thu', label: 'Thu 29', parts: [{ id: 'player', value: 5, tone: 'act-player' }, { id: 'change', value: 1, tone: 'act-change' }] },
  { id: 'fri', label: 'Fri 30', parts: [{ id: 'crash', value: 1, tone: 'act-crash' }, { id: 'player', value: 8, tone: 'act-player' }, { id: 'server', value: 2, tone: 'act-server' }] },
  { id: 'sat', label: 'Sat 31', parts: [{ id: 'player', value: 11, tone: 'act-player' }, { id: 'command', value: 3, tone: 'act-command' }] },
];

const WAVE = Array.from({ length: 60 }, (_, i) => Math.round(30 + 9 * Math.sin(i / 6) + (i % 7 === 3 ? 6 : 0) + (i > 44 ? (i - 44) * 0.8 : 0)));
const PLAYERS = Array.from({ length: 60 }, (_, i) => Math.round(4 + 3 * Math.sin(i / 9) + i / 20));

export default function KitBoardCharts() {
  const [picked, setPicked] = useState<string | null>('fri');
  return (
    <div className="ks-stack">
      <p className="ks-label">Where the 142 s went</p>
      <SegmentBar segments={START} unit="s" aria={ariaSegments('Start took 142 seconds', START)} />
      <p className="ks-label">Disk of 1,000 GB</p>
      <SegmentBar segments={DISK} unit="GB" aria={ariaSegments('Disk of 1,000 GB', DISK)} />
      <p className="ks-label">Average tick time per day, ms, with a crash on Friday</p>
      <TickBars points={TICKS} label="Average tick time per day in ms" budget={{ value: 50, unit: 'ms' }} table />
      <p className="ks-label">The same week with Thursday over budget</p>
      <TickBars points={OVER} label="Average tick time per day in ms" budget={{ value: 50, unit: 'ms' }} />
      <p className="ks-label">Events per day, pick a day</p>
      <DayColumns days={DAYS} label="Events per day, oldest first" selectedId={picked} onPick={(id) => setPicked(picked === id ? null : id)} />
      <p className="ks-label">Tick time, 60 samples with the 50 ms budget</p>
      <AreaLine values={WAVE} ariaLabel="Tick time over the last hour, between 21 and 45 ms. The budget is 50 ms." unit="ms" budget={{ value: 50, label: '50 ms budget' }} />
      <p className="ks-label">Players online, soft fill</p>
      <AreaLine values={PLAYERS} ariaLabel="Players online over the last hour, between 1 and 9." unit="players" channel="players" fill height={110} max={12} />
    </div>
  );
}
