import { type PieSegment, type SparkTimelinePoint } from './model.ts';

export type DeskPieSlice = { name: string; value: number; fill: string };
export type DeskSeriesTrack = { id: string; label: string; series: number[]; color: string };
export type DeskTimelineChart = {
  tracks: DeskSeriesTrack[];
  xLabels: string[];
  points: number;
  valueAtFullByTrack: Record<string, number>;
};

export type DeskTimelineChartSet = {
  points: number;
  xLabels: string[];
  tps: DeskTimelineChart | null;
  ms: DeskTimelineChart | null;
  cpu: DeskTimelineChart | null;
};

const TIMELINE_METRICS: Array<{
  id: 'tps' | 'mspt' | 'msptMax' | 'cpu';
  label: string;
  color: string;
  value: (row: SparkTimelinePoint) => number;
}> = [
  { id: 'tps', label: 'TPS', color: 'var(--primary)', value: (row) => row.tps },
  { id: 'mspt', label: 'Typical ms', color: 'var(--wt-warn)', value: (row) => row.mspt },
  { id: 'msptMax', label: 'Peak ms', color: 'var(--wt-danger)', value: (row) => row.msptMax },
  { id: 'cpu', label: 'CPU', color: 'var(--muted-foreground)', value: (row) => row.cpu },
];

export function pieSlicesForDesk(segments: PieSegment[]): DeskPieSlice[] {
  return segments
    .filter((segment) => segment.value > 0 && segment.label)
    .map((segment) => ({
      name: segment.label,
      value: segment.value,
      fill: segment.color || 'var(--primary)',
    }));
}

export function timelineWindowLabel(row: SparkTimelinePoint, index: number): string {
  if (row.at) {
    const parsed = new Date(row.at);
    if (!Number.isNaN(parsed.getTime())) {
      return parsed.toLocaleString([], {
        month: 'short',
        day: 'numeric',
        hour: '2-digit',
        minute: '2-digit',
        hour12: false,
      });
    }
    return row.at;
  }
  return `Window ${index + 1}`;
}

export function timelineChartForDesk(rows: SparkTimelinePoint[]): DeskTimelineChart | null {
  return chartFromMetrics(rows, ['tps', 'mspt', 'msptMax', 'cpu']);
}

function chartFromMetrics(
  rows: SparkTimelinePoint[],
  ids: Array<(typeof TIMELINE_METRICS)[number]['id']>,
): DeskTimelineChart | null {
  const subset = TIMELINE_METRICS.filter((metric) => ids.includes(metric.id));
  const valueAtFullByTrack: Record<string, number> = {};
  const tracks: DeskSeriesTrack[] = [];
  for (const metric of subset) {
    const values = rows.map((row) => metric.value(row));
    const max = Math.max(0, ...values.filter((value) => Number.isFinite(value)));
    if (max <= 0) continue;
    valueAtFullByTrack[metric.id] = max;
    tracks.push({
      id: metric.id,
      label: metric.label,
      color: metric.color,
      series: values.map((value) => (Number.isFinite(value) ? value / max : 0)),
    });
  }
  if (!tracks.length) return null;
  return {
    tracks,
    points: rows.length,
    xLabels: rows.map((row, index) => timelineWindowLabel(row, index)),
    valueAtFullByTrack,
  };
}

export function timelineChartsForDesk(rows: SparkTimelinePoint[]): DeskTimelineChartSet | null {
  if (!rows.length) return null;
  const tps = chartFromMetrics(rows, ['tps']);
  const ms = chartFromMetrics(rows, ['mspt', 'msptMax']);
  const cpu = chartFromMetrics(rows, ['cpu']);
  if (!tps && !ms && !cpu) return null;
  return {
    points: rows.length,
    xLabels: rows.map((row, index) => timelineWindowLabel(row, index)),
    tps,
    ms,
    cpu,
  };
}
