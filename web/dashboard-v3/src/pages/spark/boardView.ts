/**
 * Pure board maths for the Spark page (DeskSpark.dc.html): chunk cell colours and wording, and the timeline strip.
 * Kept free of React and CSS so `test/spark-board.test.ts` can run it.
 */

/** A chunk above this many entities turns yellow, as on the board. */
export const CHUNK_OVER = 500;
/** Count at which a chunk reaches its darkest ink shade. */
const CHUNK_FULL = 80;

export const CHUNK_LEGEND: ReadonlyArray<{ label: string; background: string }> = [
  { label: 'fewer', background: 'rgb(var(--ink-rgb) / 0.2)' },
  { label: 'more', background: 'rgb(var(--ink-rgb) / 0.76)' },
  { label: 'over 500', background: 'var(--needs-fill)' },
];

/** Cell fill: faint with nothing listed, ink from 0.06 up to 0.76 by count, yellow past 500. */
export function chunkFill(entities: number | null): string {
  if (entities === null || entities <= 0) return 'rgb(var(--ink-rgb) / 0.06)';
  if (entities > CHUNK_OVER) return 'var(--needs-fill)';
  const alpha = 0.06 + 0.7 * (Math.min(entities, CHUNK_FULL) / CHUNK_FULL);
  return `rgb(var(--ink-rgb) / ${Number(alpha.toFixed(2))})`;
}

const count = (n: number): string => Math.round(n).toLocaleString('en-US');

export function chunkAria(x: number, z: number, entities: number | null): string {
  return entities === null ? `Chunk ${x},${z}, no hotspot recorded` : `Chunk ${x},${z}, ${count(entities)} entities`;
}

export function chunkHeading(x: number, z: number, entities: number | null): string {
  return entities === null ? `Chunk ${x},${z}: no hotspot recorded` : `Chunk ${x},${z}: ${count(entities)} entities`;
}

// ---------- timeline strip ----------

export const SPARK_TL_PLOT_PX = 116;
const TL_BUDGET_MS = 50;
const TL_MIN_SCALE = 70;

export type TlInput = { msptMedian: number; startAt: string; endAt: string };

export function windowSeconds(rows: ReadonlyArray<TlInput>): number | null {
  const first = rows[0];
  if (!first) return null;
  const a = Date.parse(first.startAt);
  const b = Date.parse(first.endAt);
  if (Number.isNaN(a) || Number.isNaN(b) || b <= a) return null;
  return Math.round((b - a) / 1000);
}

export function windowPhrase(seconds: number | null): string {
  if (seconds === null || seconds <= 0) return 'capture window';
  if (seconds === 60) return 'minute';
  if (seconds > 60 && seconds % 60 === 0) return `${seconds / 60} minutes`;
  return `${seconds} seconds`;
}

function clock(iso: string, timeZone?: string): string {
  const ms = Date.parse(iso);
  if (Number.isNaN(ms)) return '';
  return new Intl.DateTimeFormat('en-GB', {
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false,
    ...(timeZone ? { timeZone } : {}),
  }).format(new Date(ms));
}

export type TimelineStrip = {
  bars: Array<{ heightPx: number; over: boolean; ms: number }>;
  scaleMax: number;
  budgetBottomPx: number;
  startLabel: string;
  endLabel: string;
  caption: string;
  aria: string;
};

export function timelineStrip(rows: ReadonlyArray<TlInput>, timeZone?: string): TimelineStrip {
  const tallest = rows.reduce((m, r) => Math.max(m, r.msptMedian), 0);
  const scaleMax = Math.max(TL_MIN_SCALE, Math.ceil(tallest / 10) * 10);
  const px = (v: number) => Math.round((v / scaleMax) * SPARK_TL_PLOT_PX);
  const bars = rows.map((r) => ({ heightPx: px(r.msptMedian), over: r.msptMedian > TL_BUDGET_MS, ms: r.msptMedian }));
  const every = windowPhrase(windowSeconds(rows));
  const caption = `Median tick time every ${every === 'minute' ? 'minute' : every}. The dashed line is ${TL_BUDGET_MS} ms.`;
  if (rows.length === 0) {
    return {
      bars,
      scaleMax,
      budgetBottomPx: px(TL_BUDGET_MS),
      startLabel: '',
      endLabel: '',
      caption,
      aria: 'No timeline windows recorded in this profile.',
    };
  }
  const last = rows[rows.length - 1]!;
  const startLabel = clock(rows[0]!.startAt, timeZone);
  const endLabel = clock(last.endAt || last.startAt, timeZone);
  const lo = Math.min(...rows.map((r) => r.msptMedian));
  const hi = Math.max(...rows.map((r) => r.msptMedian));
  const fmt = (n: number) => String(Math.round(n * 10) / 10);
  return {
    bars,
    scaleMax,
    budgetBottomPx: px(TL_BUDGET_MS),
    startLabel,
    endLabel,
    caption,
    aria: `Tick time every ${every} from ${startLabel} to ${endLabel}, between ${fmt(lo)} and ${fmt(hi)} ms.`,
  };
}
