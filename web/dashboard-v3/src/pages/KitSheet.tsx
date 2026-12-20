import { lazy, Suspense, useEffect, useRef, useState } from 'react';
import type { ComponentProps } from 'react';
import { ApiError } from '../api/client';
import { Button } from '../kit/Button';
import { Chip } from '../kit/Chip';
import { ErrorPanel } from '../kit/ErrorPanel';
import { Skeleton } from '../kit/Skeleton';
import { Disclosure } from '../kit/Disclosure';
import { Meter } from '../kit/Meter';
import { useToast } from '../kit/Toast';
import { Vital } from '../kit/Vital';
import { formatVital, meterAxisLabels } from '../kit/vitalFormat';
import { ConfirmDialog } from '../kit/ConfirmDialog';
import { formatAgo, formatBytes, formatValue } from '../kit/format';
import { Panel } from '../kit/Panel';
import { Segmented } from '../kit/Segmented';
import { EmptyState, ErrorState, LoadingState } from '../kit/States';
import { Table } from '../kit/Table';
import { NoAccess } from '../screens/States';
import { Tabs } from '../kit/Tabs';
import { Tag } from '../kit/Tag';
import type { Tone } from '../kit/Tag';
import { Toggle } from '../kit/Toggle';
import './kit-sheet.css';

const LineChart = lazy(() => import('../kit/charts').then((m) => ({ default: m.LineChart })));
const BarChart = lazy(() => import('../kit/charts').then((m) => ({ default: m.BarChart })));
const KitBoardCharts = lazy(() => import('./KitBoardCharts'));
const Sparkline = lazy(() => import('../kit/charts').then((m) => ({ default: m.Sparkline })));

type ChartRows = ComponentProps<typeof LineChart>['data'];

// One server on Saturday 31 October, 24 GB host, 14 GB heap.
const NOW = new Date('2026-10-31T21:46:00Z');

const TPS_WEEK: ChartRows = [
  { day: 'Sun', tps: 19.8 },
  { day: 'Mon', tps: 19.7 },
  { day: 'Tue', tps: 19.8 },
  { day: 'Wed', tps: 19.6 },
  { day: 'Thu', tps: 19.7 },
  { day: 'Fri', tps: 19.5 },
  { day: 'Sat', tps: 19.4 },
];

const TICK_SATURDAY: ChartRows = [
  { hour: '12:00', ms: 31 },
  { hour: '14:00', ms: 34 },
  { hour: '16:00', ms: 38 },
  { hour: '18:00', ms: 44 },
  { hour: '20:00', ms: 52 },
  { hour: '22:00', ms: 47 },
];

const HEAP_SATURDAY: ChartRows = [
  { hour: '12:00', gb: 8.1 },
  { hour: '14:00', gb: 9.6 },
  { hour: '16:00', gb: 11.2 },
  { hour: '18:00', gb: 12.4 },
  { hour: '20:00', gb: 13.6 },
  { hour: '22:00', gb: 12.9 },
];

type ModRow = { name: string; version: string; sizeBytes: number; tone: Tone; status: string; changed: string };

const MODS: ModRow[] = [
  { name: 'Create', version: '6.0.8', sizeBytes: 21.4 * 1024 ** 2, tone: 'neutral', status: 'Crash reviewed', changed: '2026-10-29T18:10:00Z' },
  { name: 'Mekanism', version: '10.7.14', sizeBytes: 9.8 * 1024 ** 2, tone: 'needs', status: 'Update available', changed: '2026-10-24T09:00:00Z' },
  { name: 'Spark', version: '1.10.124', sizeBytes: 1.2 * 1024 ** 2, tone: 'good', status: 'Running', changed: '2026-10-31T19:45:00Z' },
  { name: 'Farmer’s Delight', version: '1.2.6', sizeBytes: 0.6 * 1024 ** 2, tone: 'neutral', status: 'Up to date', changed: '2026-10-12T11:30:00Z' },
  { name: 'Ex Machina', version: '0.4.1', sizeBytes: 3.1 * 1024 ** 2, tone: 'alpha', status: 'Alpha', changed: '2026-10-30T22:05:00Z' },
  { name: 'Supplementaries', version: '3.1.10', sizeBytes: 5.2 * 1024 ** 2, tone: 'neutral', status: 'Updated Wed 28 Oct', changed: '2026-10-28T17:20:00Z' },
];

const MOD_COLUMNS = [
  { key: 'name', header: 'Mod', render: (r: ModRow) => r.name },
  { key: 'version', header: 'Version', render: (r: ModRow) => <span className="ks-mono">{r.version}</span> },
  { key: 'size', header: 'Size', numeric: true, render: (r: ModRow) => formatBytes(r.sizeBytes) },
  { key: 'status', header: 'Status', render: (r: ModRow) => <Tag tone={r.tone}>{r.status}</Tag> },
  { key: 'changed', header: 'File changed', render: (r: ModRow) => formatAgo(r.changed, NOW) },
];

const TONES: { tone: Tone; label: string }[] = [
  { tone: 'neutral', label: 'Neutral' },
  { tone: 'needs', label: 'Needs a look' },
  { tone: 'serious', label: 'Serious' },
  { tone: 'good', label: 'Healthy' },
  { tone: 'alpha', label: 'Alpha' },
  { tone: 'ink', label: 'Ink' },
];

function ChartFallback() {
  return <div className="ks-chart-fallback">Loading chart</div>;
}

function ChipRow() {
  const [pick, setPick] = useState('all');
  const [accent, setAccent] = useState('signal');
  return (
    <div className="ks-stack">
      <div className="ks-row">
        {['all', 'updates', 'problems'].map((id) => (
          <Chip key={id} selected={pick === id} onClick={() => setPick(id)}>
            {id === 'all' ? 'All' : id === 'updates' ? 'Updates' : 'Problems'}
          </Chip>
        ))}
      </div>
      <div className="ks-row">
        {['signal', 'amber', 'teal'].map((id) => (
          <Chip key={id} variant="choice" selected={accent === id} onClick={() => setAccent(id)}>
            {id}
          </Chip>
        ))}
      </div>
    </div>
  );
}

function NewParts() {
  const toast = useToast();
  const [folded, setFolded] = useState(false);
  const [reviewed, setReviewed] = useState(false);
  return (
    <div className="ks-stack">
      <div className="ks-grid">
        <Vital label="TPS" kind="tps" value={19.4} note="Steady all week" tone="good" />
        <Vital label="Tick time" kind="mspt" value={52} note="Over the 50 ms budget at 20:00" tone="needs" />
        <Vital label="Players" value={6} note="Most today: 9" />
        <Vital label="Heap" value={null} note={formatVital('heap', null)} />
        <Vital label="Open issues" value={2} href="#issues" note="See them" />
      </div>
      <div className="ks-grid">
        <Meter label="Heap in use" value={13.6} max={14} tone="serious" />
        <Meter label="Disk used" value={310} max={500} tone="good" />
        <Meter label="Last start" value={84} max={120} segments={[{ label: 'Mods', value: 52 }, { label: 'World', value: 22, tone: 'needs' }, { label: 'Other', value: 10 }]} />
        <Meter label="Backup size" value={null} max={null} />
      </div>
      <Meter
        bare
        label="18 hours 46 minutes old, late at 24 hours"
        value={18.77}
        max={24}
        axis={meterAxisLabels('03:00', '21:46', '03:00').map((text, i) => ({ text, emphasis: i === 1 }))}
      />
      <Meter thin bare label="Checking the backup, 64 percent" value={64} max={100} />
      <div className="ks-row">
        <Button
          kind="ghost"
          onClick={() => {
            setReviewed(true);
            toast.show({ id: 'reviewed', text: 'Crash marked reviewed.', undo: () => setReviewed(false) });
          }}
        >
          Mark crash reviewed
        </Button>
        <span className="ks-label">{reviewed ? 'Reviewed. Undo stays in the toast for 10 seconds.' : 'Not reviewed.'}</span>
      </div>
      <Disclosure summary="Show the 3 log files that were scanned" open={folded} onToggle={setFolded}>
        <p className="ks-label">latest.log, debug.log and the crash report from Friday.</p>
      </Disclosure>
    </div>
  );
}

export default function KitSheet() {
  const [tab, setTab] = useState('files');
  const [range, setRange] = useState('week');
  const [caution, setCaution] = useState(false);
  const [disableOpen, setDisableOpen] = useState(false);
  const [disableBusy, setDisableBusy] = useState(false);
  const [worldRisk, setWorldRisk] = useState(false);
  const [scanBusy, setScanBusy] = useState(false);
  const timer = useRef<number | undefined>(undefined);

  useEffect(() => () => window.clearTimeout(timer.current), []);

  function runDisable() {
    setDisableBusy(true);
    timer.current = window.setTimeout(() => {
      setDisableBusy(false);
      setDisableOpen(false);
      setWorldRisk(false);
    }, 2500);
  }

  return (
    <div className="ks">
      <header>
        <h1 className="t-title">Kit</h1>
        <p className="ks-lead">
          Every shared component in one place, with sample data from one server on Saturday 31 October at 21:46: a 24 GB host and a 14 GB heap.
          This page exists only in the dev build.
        </p>
      </header>

      <Panel title="Buttons" level={2}>
        <div className="ks-stack">
          <div className="ks-row">
            <Button kind="primary">Run a scan</Button>
            <Button kind="ghost">Download support pack</Button>
            <Button kind="danger">Disable mod</Button>
          </div>
          <div className="ks-row">
            <Button kind="primary" disabled>Run a scan</Button>
            <Button kind="ghost" disabled>Download support pack</Button>
            <Button kind="danger" disabled>Disable mod</Button>
          </div>
          <div className="ks-row">
            <Button kind="primary" small>Mark reviewed</Button>
            <Button kind="ghost" small>Scan the logs now</Button>
          </div>
        </div>
      </Panel>

      <Panel title="No access" level={2} note="Shown here only. No page uses it yet.">
        <NoAccess what="Settings" />
      </Panel>

      <Panel title="Tags" level={2} note="Alpha reads as neutral on purpose.">
        <div className="ks-row">
          {TONES.map((t) => (
            <Tag key={t.tone} tone={t.tone}>{t.label}</Tag>
          ))}
        </div>
      </Panel>

      <Panel title="Tabs and segmented control" level={2} note="Arrow keys, Home and End move the selection.">
        <div className="ks-stack">
          <Tabs
            label="Mod details"
            value={tab}
            onChange={setTab}
            idPrefix="ks-tabs"
            items={[
              { id: 'files', label: 'Files' },
              { id: 'deps', label: 'Needs' },
              { id: 'history', label: 'History' },
            ]}
          />
          <p className="ks-label">Selected tab: {tab}</p>
          <Segmented
            label="Chart range"
            value={range}
            onChange={setRange}
            items={[
              { id: 'day', label: 'Day' },
              { id: 'week', label: 'Week' },
              { id: 'month', label: 'Month' },
            ]}
          />
          <p className="ks-label">Selected range: {range}</p>
        </div>
      </Panel>

      <Panel title="Chips" level={2} note="Filter chips and choice chips.">
        <ChipRow />
      </Panel>

      <Panel title="Table" level={2}>
        <Table<ModRow> caption="Mods on this server" columns={MOD_COLUMNS} rows={MODS} rowKey={(r) => r.name} />
      </Panel>

      <Panel title="Toggle" level={2}>
        <div className="ks-row">
          <Toggle checked={caution} onChange={setCaution}>Include Caution or Break updates</Toggle>
          <Toggle checked={false} onChange={() => {}} disabled>Include Caution or Break updates</Toggle>
        </div>
      </Panel>

      <Panel title="Confirm dialog and busy button" level={2}>
        <div className="ks-row">
          <Button kind="danger" onClick={() => setDisableOpen(true)}>Disable mod</Button>
          <Button
            kind="primary"
            disabled={scanBusy}
            aria-busy={scanBusy}
            onClick={() => {
              setScanBusy(true);
              timer.current = window.setTimeout(() => setScanBusy(false), 2500);
            }}
          >
            {scanBusy ? 'Scanning' : 'Run a scan'}
          </Button>
        </div>
        <ConfirmDialog
          open={disableOpen}
          title="Disable mod"
          confirmLabel="Disable mod"
          cancelLabel="Cancel"
          destructive
          busy={disableBusy}
          onConfirm={runDisable}
          onCancel={() => setDisableOpen(false)}
        >
          <p>Mekanism 10.7.14 will be renamed to Mekanism-10.7.14.jar.disabled. The server is running. WatchTower will not restart it. Restart from your host panel when you are ready.</p>
          <Toggle checked={worldRisk} onChange={setWorldRisk}>I understand this jar is high world-risk</Toggle>
        </ConfirmDialog>
      </Panel>

      <Panel title="Empty, loading and error states" level={2}>
        <div className="ks-grid">
          <EmptyState title="No crashes found" action={<Button kind="ghost" small>Scan the logs now</Button>}>
            The last scan covered 3 log files and found nothing to report.
          </EmptyState>
          <LoadingState what="the mod list" />
          <Skeleton />
          <ErrorState error={new ApiError(403, '/api/crashes')} />
          <ErrorState error={new ApiError(0, '/api/overview')} action={<Button kind="ghost" small>Try again</Button>} />
          <ErrorState error={new ApiError(500, '/api/mods')} />
        </div>
      </Panel>

      <Panel title="Whole page failed" level={2} note="The Couldn’t load panel. Try again refetches every failed query.">
        <ErrorPanel what="Backups" asked="the backup list" error={new ApiError(500, '/api/backups/scan')} />
      </Panel>

      <Panel title="Number and time formats" level={2}>
        <dl className="ks-dl">
          <dt>formatValue(19.4, &quot;TPS&quot;)</dt>
          <dd>{formatValue(19.4, 'TPS')}</dd>
          <dt>formatValue(52, &quot;ms&quot;)</dt>
          <dd>{formatValue(52, 'ms')}</dd>
          <dt>formatValue(63.5, &quot;%&quot;)</dt>
          <dd>{formatValue(63.5, '%')}</dd>
          <dt>formatValue(null)</dt>
          <dd>{formatValue(null)}</dd>
          <dt>formatValue(&quot;&quot;)</dt>
          <dd>{formatValue('')}</dd>
          <dt>formatAgo, 20 minutes ago</dt>
          <dd>{formatAgo('2026-10-31T21:10:00Z', NOW)}</dd>
          <dt>formatAgo, 5 hours ago</dt>
          <dd>{formatAgo('2026-10-31T16:30:00Z', NOW)}</dd>
          <dt>formatAgo, 3 days ago</dt>
          <dd>{formatAgo('2026-10-28T21:30:00Z', NOW)}</dd>
          <dt>formatBytes, a mod jar</dt>
          <dd>{formatBytes(21.4 * 1024 ** 2)}</dd>
          <dt>formatBytes, a world backup</dt>
          <dd>{formatBytes(1.4 * 1024 ** 3)}</dd>
          <dt>formatBytes, bad input</dt>
          <dd>{formatBytes(-1)}</dd>
        </dl>
      </Panel>

      <Panel title="Vitals, meters, toast and fold" level={2} note="Sample server at 21:46 on Saturday.">
        <NewParts />
      </Panel>

      <Panel title="Board charts" level={2} note="Segment bar, tick bars, day columns and area line, as the boards draw them.">
        <Suspense fallback={<ChartFallback />}>
          <KitBoardCharts />
        </Suspense>
      </Panel>

      <Panel title="Charts" level={2} note="Each chart has a Show as table switch.">
        <div className="ks-stack">
          <div className="ks-spark">
            <span className="ks-spark-num">{formatValue(19.4, 'TPS')}</span>
            <div className="ks-spark-line">
              <Suspense fallback={<ChartFallback />}>
                <Sparkline
                  data={TPS_WEEK}
                  x="day"
                  y="tps"
                  channel="tps"
                  unit="TPS"
                  ariaLabel="TPS this week, falling from 19.8 to 19.4."
                />
              </Suspense>
            </div>
          </div>
          <div className="ks-grid">
            <Suspense fallback={<ChartFallback />}>
              <div>
                <h3 className="ks-label">TPS this week</h3>
                <LineChart
                  data={TPS_WEEK}
                  x="day"
                  xLabel="Day"
                  y="tps"
                  channel="tps"
                  unit="TPS"
                  ariaLabel="TPS each day this week, between 19.4 and 19.8."
                />
              </div>
            </Suspense>
            <Suspense fallback={<ChartFallback />}>
              <div>
                <h3 className="ks-label">Tick time on Saturday</h3>
                <BarChart
                  data={TICK_SATURDAY}
                  x="hour"
                  xLabel="Time"
                  y="ms"
                  channel="cpu"
                  unit="ms"
                  budget={{ value: 50, label: 'Budget 50 ms' }}
                  ariaLabel="Tick time on Saturday, between 31 and 52 ms."
                />
              </div>
            </Suspense>
            <Suspense fallback={<ChartFallback />}>
              <div>
                <h3 className="ks-label">Heap on Saturday</h3>
                <LineChart
                  data={HEAP_SATURDAY}
                  x="hour"
                  xLabel="Time"
                  y="gb"
                  channel="heap"
                  unit="GB"
                  floor={0}
                  budget={{ value: 14, label: 'Heap limit 14 GB' }}
                  ariaLabel="Heap in use on Saturday, peaking at 13.6 GB."
                />
              </div>
            </Suspense>
          </div>
        </div>
      </Panel>
    </div>
  );
}
