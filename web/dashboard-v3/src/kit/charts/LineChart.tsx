import { CartesianGrid, Line, LineChart as RLineChart, ReferenceLine, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import { ChartFrame, useFirstDraw } from './frame';
import type { ChartProps } from './frame';
import { AXIS, CHANNEL, CURSOR, TOOLTIP, domainLow } from './theme';

export type LineSeries = {
  key: string;
  label: string;
  color?: string;
  dotted?: boolean;
};

type LineChartProps = ChartProps & {
  series?: LineSeries[];
};

export function LineChart({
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
  series,
}: LineChartProps) {
  const { animate: firstAnimate, onEnd } = useFirstDraw(data);
  const isAnimating = allowAnimate === false ? false : firstAnimate;
  const activeSeries: LineSeries[] = series && series.length > 0 ? series : [{ key: y, label: unit, color: CHANNEL[channel] }];
  const values: number[] = [];
  for (const row of data) {
    for (const s of activeSeries) {
      const n = Number(row[s.key]);
      if (Number.isFinite(n)) values.push(n);
    }
  }
  if (budget) values.push(budget.value);
  const low = domainLow(values, pinned);
  const columns =
    series && series.length > 0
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
        <RLineChart data={data} margin={{ top: 22, right: 8, bottom: 0, left: 0 }} accessibilityLayer={false}>
          <CartesianGrid vertical={false} stroke={AXIS.grid} />
          <XAxis dataKey={x} tick={AXIS.tick} tickLine={false} axisLine={{ stroke: AXIS.baseline }} minTickGap={32} />
          <YAxis
            tick={AXIS.tick}
            tickLine={false}
            axisLine={false}
            width={40}
            domain={[low, (dataMax: number) => Math.max(dataMax, budget?.value ?? dataMax)]}
          />
          {showTooltip ? <Tooltip contentStyle={TOOLTIP} cursor={CURSOR.line} /> : null}
          {budget ? (
            <ReferenceLine
              y={budget.value}
              stroke={AXIS.budget}
              strokeDasharray="6 5"
              label={{ value: budget.label, position: 'insideTopRight', fill: 'var(--mute)', fontSize: 12, fontFamily: 'var(--font-mono)' }}
            />
          ) : null}
          {activeSeries.map((s) => (
            <Line
              key={s.key}
              name={s.label}
              type="monotone"
              dataKey={s.key}
              stroke={s.color ?? CHANNEL[channel]}
              strokeWidth={2}
              strokeDasharray={s.dotted ? '4 4' : undefined}
              dot={false}
              activeDot={{ r: 4, strokeWidth: 2, fill: 'var(--s1)', stroke: s.color ?? CHANNEL[channel] }}
              isAnimationActive={isAnimating}
              onAnimationEnd={onEnd}
            />
          ))}
        </RLineChart>
      </ResponsiveContainer>
    </ChartFrame>
  );
}
