import { asArray, asRecord, get, str } from './utils.ts';
import { finiteNum } from './insights-map.ts';

export type LiveWindowId = '5m' | '15m' | '1h' | '6h' | '24h' | '7d' | '30d';
export type LiveWindowSelection = LiveWindowId | 'custom';

export const LIVE_CHART_MAX_POINTS = 420;
export const LIVE_SLIDE_LEAD_MS = 12_000;
export const LIVE_LONG_WINDOW_QUANTIZE_MS = 60_000;
export const LIVE_VIEWPORT_TICK_MS = 1_000;

export const LIVE_PRESET_MS: Record<LiveWindowId, number> = {
  '5m': 5 * 60_000,
  '15m': 15 * 60_000,
  '1h': 60 * 60_000,
  '6h': 6 * 60 * 60_000,
  '24h': 24 * 60 * 60_000,
  '7d': 7 * 24 * 60 * 60_000,
  '30d': 30 * 24 * 60 * 60_000,
};

/**
 * Pixel-sized Live plots do not need 420 bars on a 6h–30d span.
 * Short windows stay dense; longer ones drop Recharts rect count.
 */
export function liveChartMaxPoints(windowMs: number): number {
  if (!(windowMs > 0) || windowMs <= LIVE_PRESET_MS['1h']) return LIVE_CHART_MAX_POINTS;
  if (windowMs <= LIVE_PRESET_MS['6h']) return 200;
  if (windowMs <= LIVE_PRESET_MS['24h']) return 180;
  return 160;
}

export const LIVE_PRESETS: { id: LiveWindowId; label: string; ms: number }[] = (
  ['5m', '15m', '1h', '6h', '24h', '7d', '30d'] as const
).map((id) => ({ id, label: id, ms: LIVE_PRESET_MS[id] }));

export const LIVE_SLIDE_IDS: readonly LiveWindowId[] = ['5m', '15m', '1h'];
export const LIVE_LONG_IDS: readonly LiveWindowId[] = ['6h', '24h', '7d', '30d'];

export function canSlideLive(windowId: LiveWindowSelection, liveOn: boolean): boolean {
  return liveOn && windowId !== 'custom' && (LIVE_SLIDE_IDS as readonly string[]).includes(windowId);
}

export type DatedRow = { date: Date };

export function downsampleTimeBuckets<T extends DatedRow>(
  data: T[],
  maxPoints: number,
  rangeStartMs: number,
  rangeEndMs: number,
): T[] {
  const len = data.length;
  if (len <= maxPoints || maxPoints < 2) {
    return data;
  }
  const span = rangeEndMs - rangeStartMs;
  if (!(span > 0)) {
    return data;
  }

  const bucketMs = span / (maxPoints - 1);
  const buckets = new Map<number, T>();
  let oldest: T | null = null;
  let oldestMs = Number.POSITIVE_INFINITY;
  let newest: T | null = null;
  let newestMs = Number.NEGATIVE_INFINITY;

  for (const row of data) {
    const t = row.date.getTime();
    if (t < rangeStartMs || t > rangeEndMs) {
      continue;
    }
    if (t < oldestMs) {
      oldestMs = t;
      oldest = row;
    }
    if (t >= newestMs) {
      newestMs = t;
      newest = row;
    }
    const id = Math.floor(t / bucketMs);
    if (!buckets.has(id)) {
      buckets.set(id, row);
    }
  }

  if (buckets.size === 0) {
    return data.slice(0, maxPoints);
  }

  if (oldest) {
    buckets.set(Math.floor(oldestMs / bucketMs), oldest);
  }
  if (newest) {
    buckets.set(Math.floor(newestMs / bucketMs), newest);
  }

  const out = [...buckets.entries()]
    .sort((a, b) => a[0] - b[0])
    .map(([, row]) => row);

  if (out.length > maxPoints && out.length >= 2) {
    const tip = out[out.length - 1]!;
    const head = out[0]!;
    const interior = out.slice(1, -1);
    const keep = maxPoints - 2;
    if (keep <= 0) {
      return [head, tip];
    }
    if (interior.length > keep) {
      const step = interior.length / keep;
      const picked: T[] = [];
      for (let i = 0; i < keep; i++) {
        picked.push(interior[Math.min(interior.length - 1, Math.floor(i * step))]!);
      }
      return [head, ...picked, tip];
    }
  }

  return out;
}

export type ChartWindow = { start: Date; end: Date };

export type ResolveChartWindowArgs<T extends DatedRow> = {
  rows: T[];
  windowId: LiveWindowSelection;
  customRange: ChartWindow | null;
  liveOn: boolean;
  clockMs: number;
};

export function resolveChartWindow<T extends DatedRow>(
  args: ResolveChartWindowArgs<T>,
): ChartWindow | null {
  const { rows, windowId, customRange, liveOn, clockMs } = args;
  if (rows.length < 1) return null;

  if (windowId === 'custom') {
    if (!customRange) return null;
    return { start: customRange.start, end: customRange.end };
  }

  const dataStart = rows[0]!.date.getTime();
  const dataEnd = rows[rows.length - 1]!.date.getTime();
  const windowMs = LIVE_PRESET_MS[windowId];
  let endMs = dataEnd;

  if (canSlideLive(windowId, liveOn)) {
    endMs = Math.min(Math.max(clockMs, dataEnd), dataEnd + LIVE_SLIDE_LEAD_MS);
  } else if ((LIVE_LONG_IDS as readonly string[]).includes(windowId)) {
    endMs = Math.floor(endMs / LIVE_LONG_WINDOW_QUANTIZE_MS) * LIVE_LONG_WINDOW_QUANTIZE_MS;
    if (endMs < dataEnd) endMs += LIVE_LONG_WINDOW_QUANTIZE_MS;
  }

  const startMs = Math.max(dataStart, endMs - windowMs);
  return { start: new Date(startMs), end: new Date(endMs) };
}

function lowerBoundDated<T extends DatedRow>(rows: T[], t: number): number {
  let lo = 0;
  let hi = rows.length;
  while (lo < hi) {
    const mid = (lo + hi) >>> 1;
    if (rows[mid]!.date.getTime() < t) lo = mid + 1;
    else hi = mid;
  }
  return lo;
}

function upperBoundDated<T extends DatedRow>(rows: T[], t: number): number {
  let lo = 0;
  let hi = rows.length;
  while (lo < hi) {
    const mid = (lo + hi) >>> 1;
    if (rows[mid]!.date.getTime() <= t) lo = mid + 1;
    else hi = mid;
  }
  return lo;
}

/** Inclusive [startMs, endMs]. Sorted rows use binary search; reversed rows fall back to filter. */
export function sliceDatedRows<T extends DatedRow>(
  rows: T[],
  startMs: number,
  endMs: number,
): T[] {
  const len = rows.length;
  if (len === 0) return rows;
  const first = rows[0]!.date.getTime();
  const last = rows[len - 1]!.date.getTime();
  if (first > last) {
    return rows.filter((row) => {
      const t = row.date.getTime();
      return t >= startMs && t <= endMs;
    });
  }
  const lo = lowerBoundDated(rows, startMs);
  const hi = upperBoundDated(rows, endMs);
  if (lo >= hi) return [];
  return rows.slice(lo, hi);
}

export function sliceAndBucket<T extends DatedRow>(
  rows: T[],
  window: ChartWindow,
  maxPoints: number = LIVE_CHART_MAX_POINTS,
): T[] {
  const startMs = window.start.getTime();
  const endMs = window.end.getTime();
  const sliced = sliceDatedRows(rows, startMs, endMs);
  if (sliced.length <= maxPoints) return sliced;
  return downsampleTimeBuckets(sliced, maxPoints, startMs, endMs);
}

export type MappedNum = { ok: true; value: number } | { ok: false };

export function mapGaugeField(latest: unknown, path: string): MappedNum {
  const parts = path.split('.').filter(Boolean);
  const raw = parts.length ? get(latest, ...parts) : undefined;
  const n = finiteNum(raw);
  return n == null ? { ok: false } : { ok: true, value: n };
}

export type MappedChannel = { ok: true; values: Array<number | null> } | { ok: false };

export function mapChannel<T extends DatedRow>(rows: T[], field: string): MappedChannel {
  const values: Array<number | null> = [];
  let any = false;
  for (const row of rows) {
    const n = finiteNum((row as Record<string, unknown>)[field]);
    if (n == null) {
      values.push(null);
    } else {
      any = true;
      values.push(n);
    }
  }
  return any ? { ok: true, values } : { ok: false };
}

export type OpsSignal = {
  id: string;
  title: string;
  detail: string;
  tone: 'warn' | 'danger' | 'info';
};

export function mapOpsSignals(ops: unknown): OpsSignal[] {
  const raw = asArray(asRecord(asRecord(ops).right_now).signals);
  if (raw.length === 0) return [];
  return raw.map((item, idx) => {
    const row = asRecord(item);
    const severity = str(row.severity);
    const tone: OpsSignal['tone'] =
      severity === 'warning' || severity === 'warn'
        ? 'warn'
        : severity === 'critical' || severity === 'danger'
          ? 'danger'
          : 'info';
    return {
      id: str(row.id, `sig_${idx}`),
      title: str(row.label) || str(row.title) || 'Signal',
      detail: str(row.detail),
      tone,
    };
  });
}
