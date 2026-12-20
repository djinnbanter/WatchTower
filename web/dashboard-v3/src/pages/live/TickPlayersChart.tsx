import { memo, useCallback, useMemo } from 'react';
import { Area, CartesianGrid, ComposedChart, Line, ReferenceLine, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import { AXIS, CHANNEL, CURSOR, TOOLTIP } from '../../kit/charts/theme';
import { useChartDomain } from './clock';
import { timeTicks, type TimeAxis } from './timeAxis';
import { formatAxisLabel } from './view';
import { playersAxisMax, playersTicks, shapeTickPlayersRows, tooltipLines, type TickPlayersPoint } from './tickPlayers';

type Props = {
  rows: Array<Record<string, string | number>>;
  tickMax: number;
  playersMax: number;
  budget: { value: number; label: string };
  ariaLabel: string;
  height?: number;
  axis: TimeAxis;
  timeZone?: string;
};

const TICK_COLOUR = CHANNEL.tps;
const PLAYERS_COLOUR = CHANNEL.players;

function HoverCard({ active, payload }: { active?: boolean; payload?: Array<{ payload?: TickPlayersPoint }> }) {
  const p = active ? payload?.[0]?.payload : undefined;
  if (!p) return null;
  const l = tooltipLines(p);
  return (
    <div style={{ ...TOOLTIP, padding: '8px 10px', display: 'grid', gap: 4 }}>
      <div style={{ color: 'var(--mute)' }}>{l.time}</div>
      <div>
        <span aria-hidden="true" style={{ color: TICK_COLOUR }}>{'● '}</span>
        Tick time {l.tick}
      </div>
      {l.peak ? <div style={{ color: 'var(--mute)' }}>Peak in this slice {l.peak}</div> : null}
      <div>
        <span aria-hidden="true" style={{ color: PLAYERS_COLOUR }}>{'● '}</span>
        Players {l.players}
      </div>
    </div>
  );
}

const MARGIN = { top: 8, right: 0, bottom: 0, left: 0 };
const HOVER = <HoverCard />;

/**
 * Tick time (line, left axis) and players (stepped area, right axis) in one chart with one hover.
 * The x axis is time: a new reading adds a point at its own time and moves nothing else. The right edge follows the
 * clock in steps, so the chart redraws once per step with the same data. Nothing animates on a data update.
 */
function TickPlayersView({ rows, tickMax, playersMax, budget, ariaLabel, height = 220, axis, timeZone }: Props) {
  const data = useMemo(() => shapeTickPlayersRows(rows), [rows]);
  const hasBand = useMemo(() => data.some((p) => p.msptBand !== null), [data]);
  const domain = useChartDomain(axis);
  const ticks = useMemo(() => timeTicks(domain, 5), [domain]);
  const fmtTick = useCallback((ms: number) => formatAxisLabel(ms, axis.spanMs, timeZone), [axis.spanMs, timeZone]);
  const pMax = playersAxisMax(playersMax);
  const pTicks = useMemo(() => playersTicks(pMax), [pMax]);
  return (
    <div className="lv-tp-chart" role="img" aria-label={ariaLabel} style={{ height }}>
      <ResponsiveContainer width="100%" height="100%">
        <ComposedChart data={data} margin={MARGIN} accessibilityLayer={false}>
          <CartesianGrid vertical={false} stroke={AXIS.grid} />
          <XAxis
            dataKey="ms"
            type="number"
            scale="time"
            domain={domain}
            ticks={ticks}
            tickFormatter={fmtTick}
            allowDataOverflow
            tick={AXIS.tick}
            tickLine={false}
            axisLine={{ stroke: AXIS.baseline }}
          />
          <YAxis
            yAxisId="tick"
            orientation="left"
            tick={AXIS.tick}
            tickLine={false}
            axisLine={false}
            width={36}
            domain={[0, tickMax]}
            allowDecimals={false}
          />
          <YAxis
            yAxisId="players"
            orientation="right"
            tick={AXIS.tick}
            tickLine={false}
            axisLine={false}
            width={28}
            domain={[0, pMax]}
            ticks={pTicks}
            allowDecimals={false}
          />
          <Tooltip content={HOVER} cursor={CURSOR.line} isAnimationActive={false} />
          <Area
            yAxisId="players"
            type="stepAfter"
            dataKey="players"
            name="Players"
            stroke={PLAYERS_COLOUR}
            strokeWidth={1}
            strokeOpacity={0.7}
            fill={PLAYERS_COLOUR}
            fillOpacity={0.18}
            connectNulls={false}
            dot={false}
            activeDot={false}
            isAnimationActive={false}
          />
          {hasBand ? (
            <Area
              yAxisId="tick"
              type="linear"
              dataKey="msptBand"
              name="Peak"
              stroke="none"
              fill={TICK_COLOUR}
              fillOpacity={0.12}
              connectNulls={false}
              dot={false}
              activeDot={false}
              isAnimationActive={false}
            />
          ) : null}
          <ReferenceLine
            yAxisId="tick"
            y={budget.value}
            stroke={AXIS.budget}
            strokeDasharray="6 5"
            label={{ value: budget.label, position: 'insideTopLeft', fill: 'var(--mute)', fontSize: 12, fontFamily: 'var(--font-mono)' }}
          />
          <Line
            yAxisId="tick"
            type="linear"
            dataKey="mspt"
            name="Tick time"
            stroke={TICK_COLOUR}
            strokeWidth={2}
            dot={false}
            activeDot={{ r: 4, strokeWidth: 2, fill: 'var(--s1)', stroke: TICK_COLOUR }}
            connectNulls={false}
            isAnimationActive={false}
          />
        </ComposedChart>
      </ResponsiveContainer>
    </div>
  );
}

export const TickPlayersChart = memo(TickPlayersView);
