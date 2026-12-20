import { Line, LineChart as RLineChart, ReferenceLine, ResponsiveContainer, YAxis } from 'recharts';
import { useFirstDraw } from './frame';
import type { ChartProps } from './frame';
import { AXIS, CHANNEL, budgetAria, domainLow } from './theme';

/** No axes and no table toggle: a sparkline sits beside a number that already states the value. */
export function Sparkline({ data, y, channel, budget, floor: pinned, ariaLabel, height = 32 }: ChartProps) {
  const { animate, onEnd } = useFirstDraw(data);
  const values = data.map((r) => Number(r[y]));
  if (budget) values.push(budget.value);
  const low = domainLow(values, pinned);
  return (
    <div role="img" aria-label={budgetAria(ariaLabel, budget)} style={{ width: '100%', height }}>
      <ResponsiveContainer width="100%" height="100%">
        <RLineChart data={data} margin={{ top: 2, right: 2, bottom: 2, left: 2 }} accessibilityLayer={false}>
          <YAxis hide domain={[low, (dataMax: number) => Math.max(dataMax, budget?.value ?? dataMax)]} />
          {budget ? <ReferenceLine y={budget.value} stroke={AXIS.budget} strokeDasharray="4 4" /> : null}
          <Line
            type="monotone"
            dataKey={y}
            stroke={CHANNEL[channel]}
            strokeWidth={2}
            dot={false}
            isAnimationActive={animate}
            onAnimationEnd={onEnd}
          />
        </RLineChart>
      </ResponsiveContainer>
    </div>
  );
}
