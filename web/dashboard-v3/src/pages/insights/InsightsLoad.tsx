import { useMemo, useState } from 'react';
import { Button } from '../../kit/Button';
import { EmptyState } from '../../kit/States';
import { Card, KpiBand, WordTag } from './Card';
import { lagBandRows, quietStretch, typicalDayBars } from './boardTabs';
import type { HeatmapCellView, InsightsViewModel, KpiItem, RankedHourView } from './view';

type HeatMetric = 'players' | 'tick' | 'tps';

const METRICS: Array<{ id: HeatMetric; label: string }> = [
  { id: 'players', label: 'Players' },
  { id: 'tick', label: 'Tick time' },
  { id: 'tps', label: 'TPS' },
];

const HEAT_CAPTION: Record<HeatMetric, string> = {
  players: 'How many players are on, hour by hour.',
  tick: 'How long a tick takes, hour by hour.',
  tps: 'How close the server holds to a full 20 TPS, hour by hour.',
};

const HEAT_LEGEND: Record<HeatMetric, Array<{ bg: string; label: string; ring?: boolean }>> = {
  players: [
    { bg: 'rgb(var(--ink-rgb) / 0.04)', label: 'none', ring: true },
    { bg: 'rgb(var(--ink-rgb) / 0.14)', label: '1 to 4' },
    { bg: 'rgb(var(--ink-rgb) / 0.3)', label: '5 to 10' },
    { bg: 'rgb(var(--ink-rgb) / 0.6)', label: '11 to 20' },
    { bg: 'rgb(var(--ink-rgb) / 0.9)', label: '21 or more' },
  ],
  tick: [
    { bg: 'rgb(var(--ink-rgb) / 0.12)', label: 'under 20 ms' },
    { bg: 'rgb(var(--ink-rgb) / 0.3)', label: '20 to 35 ms' },
    { bg: 'rgb(var(--ink-rgb) / 0.6)', label: '35 ms to budget' },
    { bg: 'var(--needs-fill)', label: 'over budget' },
  ],
  tps: [
    { bg: 'rgb(var(--ink-rgb) / 0.06)', label: 'a full 20', ring: true },
    { bg: 'rgb(var(--ink-rgb) / 0.3)', label: 'a little under 20' },
    { bg: 'var(--needs-fill)', label: 'under the TPS target' },
  ],
};

export function heatTone(cell: HeatmapCellView, metric: HeatMetric, budget: number, tpsTarget: number): string {
  if (metric === 'players') {
    const n = cell.avgPlayers;
    if (n === undefined) return 'rgb(var(--ink-rgb) / 0.03)';
    return `rgb(var(--ink-rgb) / ${n === 0 ? 0.04 : n <= 4 ? 0.14 : n <= 10 ? 0.3 : n <= 20 ? 0.6 : 0.9})`;
  }
  if (metric === 'tick') {
    const ms = cell.avgMspt;
    if (ms === undefined) return 'rgb(var(--ink-rgb) / 0.03)';
    if (ms > budget) return 'var(--needs-fill)';
    return `rgb(var(--ink-rgb) / ${ms < 20 ? 0.12 : ms < 35 ? 0.3 : 0.6})`;
  }
  const tps = cell.avgTps;
  if (tps === undefined) return 'rgb(var(--ink-rgb) / 0.03)';
  if (tps < tpsTarget) return 'var(--needs-fill)';
  if (tps < 19.95) return 'rgb(var(--ink-rgb) / 0.3)';
  return 'rgb(var(--ink-rgb) / 0.06)';
}

function HourList({ title, note, rows }: { title: string; note: string; rows: RankedHourView[] }) {
  return (
    <Card title={title} note={note}>
      {rows.length === 0 ? (
        <EmptyState title="No schedule hours yet" />
      ) : (
        <>
          <p aria-hidden="true" className="in-rank in-rank-head">
            <span />
            <span>Hour</span>
            <span>Players</span>
            <span className="in-right">Tick</span>
          </p>
          <ol className="in-ranks">
            {rows.map((h) => (
              <li key={`${h.rank}-${h.hourLabel}`} className="in-rank">
                <span className="in-faint">{h.rank}</span>
                <strong>{h.hourLabel}</strong>
                <span className="in-mono">{h.playersText}</span>
                <span className={`in-mono in-right${h.overBudget ? ' in-over' : ' in-mute'}`}>{h.msptText}</span>
              </li>
            ))}
          </ol>
        </>
      )}
    </Card>
  );
}

type Props = {
  vm: InsightsViewModel;
  onDownloadCsv: () => void;
};

/** Insights Load tab: tick time by players online, every number by band, what moves together. Every number comes from the view model. */
export function InsightsLoad({ vm, onDownloadCsv }: Props) {
  const { load, msptBudget } = vm;

  const bands = useMemo(() => lagBandRows(load.playerBins, msptBudget), [load.playerBins, msptBudget]);
  const firstOver = load.playerBins.find((b) => b.overBudget);


  return (
    <div className="in-stack">
      <KpiBand items={load.loadKpis} size="small" label="Load summary" />

      <Card
        title="Tick time by players online"
        note={firstOver ? `Over budget from the ${firstOver.bandLabel} band` : 'Under budget in every band'}
      >
        {bands.rows.length === 0 ? (
          <EmptyState title="No player load bands recorded yet" />
        ) : (
          <>
            <p aria-hidden="true" className="in-legend-line">
              <span><i className="in-sw in-sw-ink" />Average tick time</span>
              <span><i className="in-dashed-key" />{`${msptBudget} ms budget`}</span>
            </p>
            <div aria-hidden="true" className="in-lag in-lag-head">
              <span>Players online</span>
              <span className="in-lag-axis">
                <span>0 ms</span>
                <span className="in-lag-axis-budget" style={{ left: `${bands.budgetPct}%` }}>{`${msptBudget} ms`}</span>
              </span>
              <span className="in-right">Average</span>
              <span className="in-right">Of the time</span>
            </div>
            <ul className="in-lag-rows">
              {bands.rows.map((r) => (
                <li key={r.band} className="in-lag" aria-label={r.aria}>
                  <span className={r.over ? 'in-over' : undefined}>{r.label}</span>
                  <span aria-hidden="true" className="in-lag-track">
                    <span className={`in-lag-bar${r.over ? ' in-lag-over' : ''}`} style={{ width: `${r.avgPct}%` }} />
                    <span className="in-lag-budget" style={{ left: `${bands.budgetPct}%` }} />
                  </span>
                  <span aria-hidden="true" className={`in-mono in-right${r.over ? ' in-over' : ''}`}>{r.avgText}</span>
                  <span aria-hidden="true" className="in-mono in-right in-mute">{r.shareText}</span>
                </li>
              ))}
            </ul>
            <p className="in-note-line">
              {firstOver
                ? `Average tick time goes over the ${msptBudget} ms budget in the ${firstOver.bandLabel} band.`
                : `Average tick time stays under the ${msptBudget} ms budget at every player count.`}
            </p>
          </>
        )}
      </Card>

      <Card title="Every number by band" note="The full table, and a CSV">
        {load.playerBins.length === 0 ? (
          <EmptyState title="No band data yet" />
        ) : (
          <>
            <div className="k-table-wrap">
              <table className="k-table">
                <thead>
                  <tr>
                    <th scope="col">Players</th>
                    <th scope="col" className="k-num">Time</th>
                    <th scope="col" className="k-num">Share</th>
                    <th scope="col" className="k-num">Avg tick</th>
                    <th scope="col" className="k-num">Avg TPS</th>
                  </tr>
                </thead>
                <tbody>
                  {load.playerBins.map((b) => (
                    <tr key={b.band}>
                      <td>{b.bandLabel}</td>
                      <td className="k-num">{b.timeText}</td>
                      <td className="k-num">{b.shareText}</td>
                      <td className={`k-num${b.overBudget ? ' in-over' : ''}`}>{b.msptText}</td>
                      <td className="k-num">{b.tpsText}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <div className="in-actions">
              <Button kind="ghost" small onClick={onDownloadCsv}>Download as CSV</Button>
            </div>
          </>
        )}
      </Card>

      {load.correlations.length > 0 ? (
        <Card title="What moves together" note="Patterns noticed in the rollups">
          <ul className="in-ep in-ep-2">
            {load.correlations.map((c) => (
              <li key={c.id}>
                <strong>{c.title}</strong>
                <span className="in-row-split">
                  <span className="in-mute">{c.detail}</span>
                  <WordTag tone={c.tone === 'needs' ? 'needs' : 'neutral'}>{c.tone === 'needs' ? 'Worth a look' : 'Note'}</WordTag>
                </span>
              </li>
            ))}
          </ul>
        </Card>
      ) : null}
    </div>
  );
}

/** Insights Schedule tab: quietest and busiest hours, a typical day and the week heatmap. */
export function InsightsSchedule({ vm }: { vm: InsightsViewModel }) {
  const { load, msptBudget, tpsTarget, timeZone } = vm;
  const [metric, setMetric] = useState<HeatMetric>('players');
  const [picked, setPicked] = useState<string | null>(null);
  const day = useMemo(() => typicalDayBars(load.typicalDay, msptBudget), [load.typicalDay, msptBudget]);

  const pickedCell = useMemo(() => {
    if (!picked) return null;
    for (const row of load.heatmap.rows) for (const c of row.cells) if (`${c.dow}:${c.hour}` === picked) return c;
    return null;
  }, [picked, load.heatmap.rows]);

  const quiet = day.quiet;
  const quietPlayers = quiet ? load.typicalDay.filter((d) => d.hour >= quiet.from && d.hour < quiet.to).map((d) => d.avgPlayers) : [];
  const hh = (h: number) => `${String(h).padStart(2, '0')}:00`;
  const quietKpi: KpiItem = quiet
    ? {
        label: 'Quiet every night',
        value: `${hh(quiet.from)} to ${hh(quiet.to)}`,
        note: (() => {
          const lo = Math.round(Math.min(...quietPlayers));
          const hi = Math.ceil(Math.max(...quietPlayers));
          return lo === hi ? `About ${lo} ${lo === 1 ? 'player' : 'players'}` : `${lo} to ${hi} players`;
        })(),
      }
    : { label: 'Quiet every night', value: 'No clear stretch', note: 'Player counts do not drop for long' };
  const scheduleBand = [load.scheduleKpis[0], load.scheduleKpis[1], quietKpi].filter((k): k is KpiItem => Boolean(k));
  const peakHour = [...load.typicalDay].sort((a, b) => b.avgPlayers - a.avgPlayers)[0];

  return (
    <div className="in-stack">

      <KpiBand items={scheduleBand} size="small" label="Schedule summary" />
      <p className="in-note-line">{`Times in ${timeZone}, your browser's zone`}</p>

      <div className="in-grid-2">
        <HourList title="Quietest hours" note="Average of every day" rows={load.quietHours.slice(0, 4)} />
        <HourList title="Busiest hours" note="Average of every day" rows={load.busyHours.slice(0, 4)} />
      </div>

      <Card title="A typical day" note="Players and tick time, hour by hour">
        {load.typicalDay.length === 0 || !load.heatmap.hasData ? (
          <EmptyState title="No hourly pattern recorded yet" />
        ) : (
          <>
            <p className="in-note-line">
              {`Each hour averaged over the ${vm.windowRange === '30d' ? 'last 30 days' : 'last 7 days'}.${
                peakHour ? ` Players peak around ${hh(peakHour.hour)} with ${Math.round(peakHour.avgPlayers)} on average.` : ''
              }`}
            </p>
            <span className="sr-only">
              {`A typical day. Players peak around ${peakHour ? hh(peakHour.hour) : 'the evening'}.${
                quiet ? ` The quiet stretch is ${hh(quiet.from)} to ${hh(quiet.to)}.` : ''
              }`}
            </span>
            <div aria-hidden="true" className="in-hday">
              <span className="in-hday-lab">Players<small>{`0 to ${day.playersMax}`}</small></span>
              <div className="in-hday-plot" style={{ height: 90 }}>
                {quiet ? <span className="in-quiet" style={{ left: `${(quiet.from / 24) * 100}%`, width: `${((quiet.to - quiet.from) / 24) * 100}%` }} /> : null}
                <div className="in-hday-cols">
                  {day.bars.map((b) => (
                    <span key={b.hour}>
                      <span className={`in-hday-b${b.quiet ? ' in-hday-quiet' : ''}`} style={{ height: `${b.playersPct}%` }} />
                    </span>
                  ))}
                </div>
              </div>
              <span className="in-hday-lab">Tick time<small>{`0 to ${day.msptAxis} ms`}</small></span>
              <div className="in-hday-plot" style={{ height: 70 }}>
                {quiet ? <span className="in-quiet" style={{ left: `${(quiet.from / 24) * 100}%`, width: `${((quiet.to - quiet.from) / 24) * 100}%` }} /> : null}
                <span className="in-hday-line" style={{ bottom: `${(msptBudget / day.msptAxis) * 100}%` }} />
                <span className="in-hday-linelab" style={{ bottom: `calc(${(msptBudget / day.msptAxis) * 100}% + 3px)` }}>{`${msptBudget} ms budget`}</span>
                <div className="in-hday-cols">
                  {day.bars.map((b) => (
                    <span key={b.hour}>
                      <span className={`in-hday-b in-hday-t${b.over ? ' in-hday-over' : ''}`} style={{ height: `${b.msptPct}%` }} />
                    </span>
                  ))}
                </div>
              </div>
              <span />
              <div className="in-hday-hours">
                {day.bars.map((b) => <span key={b.hour}>{b.label}</span>)}
              </div>
            </div>
            <p aria-hidden="true" className="in-legend-line">
              {quiet ? <span><i className="in-quiet-key" />{`Quiet stretch, ${hh(quiet.from)} to ${hh(quiet.to)}`}</span> : null}
              <span><i className="in-sw in-sw-ink" />Players</span>
              {quiet ? <span><i className="in-sw in-sw-amber" />Players in the quiet stretch</span> : null}
              <span><i className="in-sw in-sw-faint" />Tick time</span>
              <span><i className="in-sw in-sw-needs" />Over the budget</span>
            </p>
          </>
        )}
      </Card>

      <Card title="Every hour of the week" note={`${METRICS.find((m) => m.id === metric)?.label ?? ''}, every hour of the week`}>
        {!load.heatmap.hasData ? (
          <EmptyState title="No week heatmap recorded yet" />
        ) : (
          <>
            <div className="in-heat-top">
              <p className="in-note-line">{HEAT_CAPTION[metric]}</p>
              <div role="group" aria-label="Show" className="in-chips">
                {METRICS.map((m) => (
                  <button key={m.id} type="button" className="in-chip" aria-pressed={metric === m.id} onClick={() => setMetric(m.id)}>
                    {m.label}
                  </button>
                ))}
              </div>
            </div>
            <div className="in-heat-scroll">
            <div className="in-heat">
              <div className="in-heat-line">
                <span />
                <span aria-hidden="true" className="in-heat-row in-heat-hours">
                  {load.heatmap.hours.map((h, i) => <span key={h}>{i % 3 === 0 ? h.slice(0, 2) : ''}</span>)}
                </span>
              </div>
              {load.heatmap.rows.map((row) => (
                <div key={row.dow} className="in-heat-line">
                  <span className="in-heat-day">{row.day}</span>
                  <span role="group" aria-label={row.day} className="in-heat-row">
                    {row.cells.map((cell) => {
                      const key = `${cell.dow}:${cell.hour}`;
                      const tip = `${cell.dayLabel} ${cell.hourLabel}: ${
                        cell.avgPlayers !== undefined ? `${cell.avgPlayers} players` : 'no player data'
                      } on average, ${cell.avgMspt !== undefined ? `${cell.avgMspt} ms tick time` : 'no tick data'}, ${
                        cell.avgTps !== undefined ? `${cell.avgTps} TPS` : 'no TPS data'
                      }.`;
                      return (
                        <button
                          key={key}
                          type="button"
                          className="in-heat-cell"
                          aria-label={tip}
                          aria-pressed={picked === key}
                          style={{ background: heatTone(cell, metric, msptBudget, tpsTarget) }}
                          onClick={() => setPicked(picked === key ? null : key)}
                        />
                      );
                    })}
                  </span>
                </div>
              ))}
            </div>
            </div>
            <p aria-hidden="true" className="in-legend-line">
              {HEAT_LEGEND[metric].map((l) => (
                <span key={l.label}><i className={`in-sw in-sw-sq${l.ring ? ' in-sw-ring' : ''}`} style={{ background: l.bg }} />{l.label}</span>
              ))}
            </p>
            <p className={`in-pick${pickedCell ? ' in-pick-on' : ''}`} aria-live="polite">
              {pickedCell
                ? `${pickedCell.dayLabel} ${pickedCell.hourLabel}: ${
                    pickedCell.avgPlayers !== undefined ? `${pickedCell.avgPlayers} players` : 'players not reported'
                  } on average, ${pickedCell.avgMspt !== undefined ? `${pickedCell.avgMspt} ms tick time` : 'tick time not reported'}, ${
                    pickedCell.avgTps !== undefined ? `${pickedCell.avgTps} TPS` : 'TPS not reported'
                  }.`
                : 'Pick a square to see that hour’s players, tick time and TPS together.'}
            </p>
          </>
        )}
      </Card>
    </div>
  );
}
