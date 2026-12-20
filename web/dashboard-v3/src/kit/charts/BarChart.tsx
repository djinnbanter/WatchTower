import { Bar, BarChart as RBarChart, CartesianGrid, Cell, ReferenceLine, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import { ChartFrame, useFirstDraw } from './frame';
import type { ChartProps, ChartRow } from './frame';
import { AXIS, CHANNEL, CURSOR, TOOLTIP, domainLow } from './theme';

export type BarSeries = {
  key: string;
  label: string;
  color: string;
  stackId?: string;
  activeKey?: string;
};

type BarChartProps = ChartProps & {
  barColor?: (row: ChartRow, index: number) => string;
  series?: BarSeries[];
  onBarClick?: (row: ChartRow, index: number) => void;
};

/** Bars grow from the axis floor, which is zero unless the values sit in a tight band. The caption says so. */
export function BarChart({
  data,
  x,
  xLabel,
  y,
  channel,
  budget,
  floor: pinned,
  unit,
  ariaLabel,
  height = 220,
  animate: allowAnimate,
  showTooltip,
  barColor,
  series,
  onBarClick,
}: BarChartProps) {
  const { animate: firstAnimate, onEnd } = useFirstDraw(data);
  const isAnimating = allowAnimate === false ? false : firstAnimate;
  const hasSeries = Boolean(series && series.length > 0);
  const values: number[] = [];
  if (hasSeries && series) {
    for (const row of data) {
      const stackSums = new Map<string, number>();
      for (const s of series) {
        const n = Number(row[s.key]);
        if (!Number.isFinite(n)) continue;
        if (s.stackId) stackSums.set(s.stackId, (stackSums.get(s.stackId) ?? 0) + n);
        else values.push(n);
      }
      for (const sum of stackSums.values()) values.push(sum);
    }
  } else {
    for (const r of data) values.push(Number(r[y]));
  }
  if (budget) values.push(budget.value);
  const low = domainLow(values, pinned);
  const columns =
    hasSeries && series
      ? [{ key: x, header: xLabel ?? x }, ...series.map((s) => ({ key: s.key, header: s.label, numeric: true }))]
      : undefined;

  return (
    <ChartFrame
      ariaLabel={ariaLabel}
      unit={unit}
      x={x}
      xLabel={xLabel}
      y={y}
      columns={columns}
      data={data}
      floor={low === 'auto' ? 0 : low}
      height={height}
    >
      <ResponsiveContainer width="100%" height="100%">
        <RBarChart data={data} margin={{ top: 22, right: 8, bottom: 0, left: 0 }} accessibilityLayer={false}>
          <CartesianGrid vertical={false} stroke={AXIS.grid} />
          <XAxis dataKey={x} tick={AXIS.tick} tickLine={false} axisLine={{ stroke: AXIS.baseline }} minTickGap={16} />
          <YAxis
            tick={AXIS.tick}
            tickLine={false}
            axisLine={false}
            width={40}
            domain={[low, (dataMax: number) => Math.max(dataMax, budget?.value ?? dataMax)]}
          />
          {showTooltip ? <Tooltip contentStyle={TOOLTIP} cursor={CURSOR.bar} /> : null}
          {budget ? (
            <ReferenceLine
              y={budget.value}
              stroke={AXIS.budget}
              strokeDasharray="6 5"
              label={{ value: budget.label, position: 'insideTopRight', fill: 'var(--mute)', fontSize: 12, fontFamily: 'var(--font-mono)' }}
            />
          ) : null}
          {hasSeries && series ? (
            series.map((s, idx) => (
              <Bar
                key={s.key}
                name={s.label}
                dataKey={s.key}
                fill={s.color}
                stackId={s.stackId}
                radius={idx === series.length - 1 ? [3, 3, 0, 0] : [0, 0, 0, 0]}
                maxBarSize={28}
                isAnimationActive={isAnimating}
                onAnimationEnd={onEnd}
                style={onBarClick ? { cursor: 'pointer' } : undefined}
                onClick={
                  onBarClick
                    ? (_barData, index) => {
                        const row = data[index];
                        if (row) onBarClick(row, index);
                      }
                    : undefined
                }
              />
            ))
          ) : (
            <Bar
              dataKey={y}
              fill={CHANNEL[channel]}
              radius={[3, 3, 0, 0]}
              maxBarSize={28}
              isAnimationActive={isAnimating}
              onAnimationEnd={onEnd}
              style={onBarClick ? { cursor: 'pointer' } : undefined}
              onClick={
                onBarClick
                  ? (_barData, index) => {
                      const row = data[index];
                      if (row) onBarClick(row, index);
                    }
                  : undefined
              }
            >
              {barColor ? data.map((row, i) => <Cell key={i} fill={barColor(row, i)} />) : null}
            </Bar>
          )}
        </RBarChart>
      </ResponsiveContainer>
    </ChartFrame>
  );
}
