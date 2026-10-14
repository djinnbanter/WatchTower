import { useState, useId } from 'react';
import { cn } from '@/lib/utils';

export interface DeskScheduleHeatmapProps {
  mode: 'mspt' | 'tps' | 'players';
  title?: string;
  values: Array<Array<number | null | undefined>>;
  days?: readonly string[];
  hours?: readonly string[];
  zoneLabel?: string;
  className?: string;
}

const DEFAULT_DAYS = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'] as const;
const DEFAULT_HOURS = Array.from({ length: 24 }, (_, h) => String(h).padStart(2, '0'));

function getCellColor(value: number, mode: 'mspt' | 'tps' | 'players'): { bg: string; text: string; status: string } {
  if (mode === 'mspt') {
    if (value <= 18) {
      return { bg: 'rgba(61, 155, 143, 0.22)', text: '#4EBAAA', status: 'Smooth (Budget < 20ms)' };
    }
    if (value <= 32) {
      return { bg: 'rgba(91, 143, 212, 0.28)', text: '#7EABEC', status: 'Normal load (20–35ms)' };
    }
    if (value <= 45) {
      return { bg: 'rgba(230, 180, 34, 0.32)', text: '#F0C746', status: 'Warm (35–45ms)' };
    }
    return { bg: 'rgba(224, 90, 60, 0.42)', text: '#FF7B60', status: 'Elevated / Lag (50ms+ budget)' };
  }

  if (mode === 'tps') {
    if (value >= 19.9) {
      return { bg: 'rgba(61, 155, 143, 0.25)', text: '#4EBAAA', status: 'Optimal 20.0 TPS (Full rate)' };
    }
    if (value >= 19.3) {
      return { bg: 'rgba(201, 162, 39, 0.28)', text: '#E5BF42', status: 'Minor tick drops (19.4+ TPS)' };
    }
    return { bg: 'rgba(224, 90, 60, 0.42)', text: '#FF7B60', status: 'Sustained TPS Dip (< 19.0 TPS)' };
  }

  // Players mode
  if (value === 0) {
    return { bg: 'rgba(255, 255, 255, 0.02)', text: 'var(--muted-foreground)', status: '0 players (Idle slot)' };
  }
  if (value <= 4) {
    return { bg: 'rgba(56, 189, 248, 0.18)', text: '#7DD3FC', status: `${value} players (Light concurrency)` };
  }
  if (value <= 10) {
    return { bg: 'rgba(96, 165, 250, 0.30)', text: '#93C5FD', status: `${value} players (Moderate concurrency)` };
  }
  return { bg: 'rgba(129, 140, 248, 0.45)', text: '#C7D2FE', status: `${value} players (Peak concurrency)` };
}

const UNPAINTED = {
  bg: 'rgba(255,255,255,0.02)',
  text: 'var(--muted-foreground)',
  status: 'No sample',
} as const;

export function DeskScheduleHeatmap({
  mode,
  values,
  days = DEFAULT_DAYS,
  hours = DEFAULT_HOURS,
  zoneLabel,
  className,
}: DeskScheduleHeatmapProps) {
  const [hoveredCell, setHoveredCell] = useState<{
    day: string;
    hour: string;
    val: number | null;
    status: string;
  } | null>(null);
  const chartId = useId();
  const zone = zoneLabel ?? 'UTC';

  return (
    <div className={cn('space-y-3 font-mono', className)}>
      <div className="overflow-x-auto border border-border bg-card p-3">
        <div
          className="grid gap-[2px]"
          style={{
            gridTemplateColumns: `3.5rem repeat(${hours.length}, minmax(1.5rem, 1fr))`,
          }}
        >
          {/* Header Row: Hours 00 to 23 */}
          <div className="text-[0.62rem] text-muted-foreground font-semibold flex items-center justify-center">
            {zone}
          </div>
          {hours.map((hour) => (
            <div
              key={hour}
              className="text-center font-mono text-[0.62rem] text-muted-foreground font-medium py-1"
            >
              {hour}
            </div>
          ))}

          {/* 7 Days Matrix */}
          {days.map((day, di) => (
            <div
              key={day}
              className="contents"
              style={{ animationDelay: `${di * 25}ms` }}
            >
              <div className="flex items-center text-[0.68rem] font-bold text-muted-foreground pr-2">
                {day}
              </div>
              {hours.map((hour, hi) => {
                const raw = values[di]?.[hi];
                const hasSample = raw != null && Number.isFinite(raw);
                const { bg, text, status } = hasSample ? getCellColor(raw, mode) : UNPAINTED;
                const isHovered = hoveredCell?.day === day && hoveredCell?.hour === hour;

                return (
                  <div
                    key={`${chartId}-${day}-${hour}`}
                    onMouseEnter={() =>
                      setHoveredCell({ day, hour, val: hasSample ? raw : null, status })
                    }
                    onMouseLeave={() => setHoveredCell(null)}
                    className={cn(
                      'relative flex h-7 items-center justify-center text-[0.62rem] font-bold tabular-nums transition-all cursor-crosshair select-none',
                      isHovered ? 'ring-2 ring-primary z-10 brightness-125' : 'hover:ring-1 hover:ring-border',
                    )}
                    style={{
                      backgroundColor: bg,
                      color: text,
                    }}
                  >
                    {hasSample
                      ? mode === 'mspt'
                        ? Math.round(raw)
                        : mode === 'tps'
                          ? raw.toFixed(1)
                          : Math.round(raw)
                      : null}
                  </div>
                );
              })}
            </div>
          ))}
        </div>
      </div>

      {/* Dynamic Hover Status & Legend Bar */}
      <div className="flex flex-col sm:flex-row items-start sm:items-center justify-between gap-2 text-xs border border-border bg-muted/20 px-3 py-2">
        <div className="font-mono text-[0.72rem]">
          {hoveredCell ? (
            <span className="flex items-center gap-2">
              <span className="font-bold text-foreground">{hoveredCell.day} {hoveredCell.hour}:00 {zone}:</span>
              {hoveredCell.val != null ? (
                <span className="font-bold text-primary">
                  {mode === 'mspt'
                    ? `${hoveredCell.val.toFixed(1)} ms`
                    : mode === 'tps'
                      ? `${hoveredCell.val.toFixed(1)} TPS`
                      : `${hoveredCell.val} players`}
                </span>
              ) : null}
              <span className="text-muted-foreground">· {hoveredCell.status}</span>
            </span>
          ) : (
            <span className="text-muted-foreground">Hover any matrix cell to inspect specific day and hour load</span>
          )}
        </div>

        {/* Legend */}
        <div className="flex items-center gap-2 font-mono text-[0.65rem] text-muted-foreground self-end sm:self-auto">
          {mode === 'mspt' && (
            <>
              <span className="text-[#4EBAAA]">Smooth (12ms)</span>
              <div className="h-2 w-20 bg-gradient-to-r from-[rgba(61,155,143,0.4)] via-[rgba(230,180,34,0.5)] to-[rgba(224,90,60,0.6)] border border-border" />
              <span className="text-[#FF7B60]">Laggy (50ms+)</span>
            </>
          )}
          {mode === 'tps' && (
            <>
              <span className="text-[#4EBAAA]">20.0 TPS</span>
              <div className="h-2 w-20 bg-gradient-to-r from-[rgba(61,155,143,0.4)] via-[rgba(201,162,39,0.5)] to-[rgba(224,90,60,0.6)] border border-border" />
              <span className="text-[#FF7B60]">Dropped (&lt;19.0)</span>
            </>
          )}
          {mode === 'players' && (
            <>
              <span className="text-muted-foreground">0 (Idle)</span>
              <div className="h-2 w-20 bg-gradient-to-r from-[rgba(56,189,248,0.2)] via-[rgba(96,165,250,0.5)] to-[rgba(129,140,248,0.7)] border border-border" />
              <span className="text-[#C7D2FE]">18+ (Peak)</span>
            </>
          )}
        </div>
      </div>
    </div>
  );
}
