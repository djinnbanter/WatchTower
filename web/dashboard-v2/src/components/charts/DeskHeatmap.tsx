import { useState } from 'react';
import { cn } from '@/lib/utils';

export type DeskHeatCell = { x: string; y: number };

export type DeskHeatSerie = {
  id: string;
  data: DeskHeatCell[];
};

const HOURS = ['00', '04', '08', '12', '16', '20'] as const;
const DAYS = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'] as const;

/** Evening-weighted MSPT schedule fixture (ms). */
export function demoScheduleHeatmap(): DeskHeatSerie[] {
  return DAYS.map((day, di) => ({
    id: day,
    data: HOURS.map((hour, hi) => {
      const weekend = di >= 5 ? 0.72 : 1;
      const evening = hi === 4 || hi === 5 ? 1.35 : hi === 3 ? 1.1 : 0.85;
      const base = 28 + ((di * 5 + hi * 9) % 17);
      const mspt = Math.round(base * weekend * evening);
      return { x: hour, y: mspt };
    }),
  }));
}

function getHeatCellBg(val: number): string {
  if (val <= 20) return 'rgba(56, 189, 248, 0.15)';
  if (val <= 35) return 'rgba(45, 212, 191, 0.25)';
  if (val <= 50) return 'rgba(251, 191, 36, 0.35)';
  return 'rgba(239, 68, 68, 0.45)';
}

/** Schedule / intensity heatmap — pure React/Tailwind desk-themed heatmap. */
export function DeskHeatmap({
  data,
  unit = 'ms',
  className,
  height,
}: {
  data?: DeskHeatSerie[];
  unit?: string;
  className?: string;
  height?: number;
}) {
  const series = data ?? demoScheduleHeatmap();
  const [hovered, setHovered] = useState<{ day: string; hour: string; val: number } | null>(null);

  const hours = series[0]?.data.map((d) => d.x) || HOURS;

  return (
    <div
      className={cn('w-full border border-border bg-card p-3 font-mono text-xs', className)}
      style={{ minHeight: height }}
      role="img"
      aria-label="Schedule heatmap"
    >
      <div className="overflow-x-auto">
        <div
          className="grid gap-1 min-w-[20rem]"
          style={{ gridTemplateColumns: `3rem repeat(${hours.length}, 1fr)` }}
        >
          {/* Top header row */}
          <div className="text-[0.65rem] text-muted-foreground font-semibold flex items-center justify-center">
            Day
          </div>
          {hours.map((h) => (
            <div key={h} className="text-center text-[0.65rem] text-muted-foreground font-medium py-1">
              {h}:00
            </div>
          ))}

          {/* Series rows */}
          {series.map((row) => (
            <div key={row.id} className="contents">
              <div className="text-[0.68rem] text-muted-foreground font-semibold flex items-center pr-2">
                {row.id}
              </div>
              {row.data.map((cell) => {
                const bg = getHeatCellBg(cell.y);
                const isHovered = hovered?.day === row.id && hovered?.hour === cell.x;
                return (
                  <div
                    key={cell.x}
                    onMouseEnter={() => setHovered({ day: row.id, hour: cell.x, val: cell.y })}
                    onMouseLeave={() => setHovered(null)}
                    style={{ backgroundColor: bg }}
                    className={cn(
                      'h-8 flex items-center justify-center text-[0.7rem] font-bold text-foreground transition-all cursor-pointer border',
                      isHovered ? 'border-primary ring-1 ring-primary/40' : 'border-border/30',
                    )}
                  >
                    {cell.y}
                  </div>
                );
              })}
            </div>
          ))}
        </div>
      </div>

      {/* Hover tooltip bar & legend */}
      <div className="mt-3 flex flex-wrap items-center justify-between gap-2 border-t border-border pt-2 text-[0.68rem] text-muted-foreground">
        <div>
          {hovered ? (
            <span>
              <strong className="text-foreground">{hovered.day}</strong> at{' '}
              <strong className="text-foreground">{hovered.hour}:00</strong>: {hovered.val} {unit}
            </span>
          ) : (
            <span>Hover over any block to view period load</span>
          )}
        </div>
        <div className="flex items-center gap-2">
          <span className="text-[0.62rem]">Intensity:</span>
          <span className="inline-block h-2 w-4 bg-sky-500/20 border border-sky-500/30" title="Low" />
          <span className="inline-block h-2 w-4 bg-teal-500/30 border border-teal-500/40" title="Normal" />
          <span className="inline-block h-2 w-4 bg-amber-500/40 border border-amber-500/50" title="Warm" />
          <span className="inline-block h-2 w-4 bg-red-500/50 border border-red-500/60" title="High" />
        </div>
      </div>
    </div>
  );
}
