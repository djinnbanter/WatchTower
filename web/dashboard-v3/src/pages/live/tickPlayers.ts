// Pure helpers for the Tick time and players chart.

export type TickPlayersPoint = {
  t: string;
  /** Epoch ms. The chart's x axis is time, so a point sits where its time is. */
  ms: number;
  mspt: number | null;
  players: number | null;
  /** Peak tick time inside a server bucket, when the server sends one. */
  msptMax: number | null;
  /** [average, peak] for the faint band, or null when the point has no peak above its average. */
  msptBand: [number, number] | null;
};

/** Rows from the view model, with a missing reading as null so the line breaks instead of bridging. */
export function shapeTickPlayersRows(rows: ReadonlyArray<Record<string, string | number>>): TickPlayersPoint[] {
  const num = (v: unknown): number | null => (typeof v === 'number' && Number.isFinite(v) ? v : null);
  return rows.map((r) => {
    const mspt = num(r.mspt);
    const msptMax = num(r.mspt_max);
    return {
      t: String(r.t),
      ms: num(r.ms) ?? 0,
      mspt,
      players: num(r.players),
      msptMax,
      msptBand: mspt !== null && msptMax !== null && msptMax > mspt ? [mspt, msptMax] : null,
    };
  });
}

/** Top of the players axis: a whole number, never below 1. */
export function playersAxisMax(playersMax: number): number {
  return Math.max(1, Math.ceil(Number.isFinite(playersMax) ? playersMax : 1));
}

/** Whole-number ticks for the players axis, at most five of them. */
export function playersTicks(max: number): number[] {
  const top = playersAxisMax(max);
  const step = Math.max(1, Math.ceil(top / 4));
  const out: number[] = [];
  for (let v = 0; v < top; v += step) out.push(v);
  out.push(top);
  return out;
}

/** Hover text for one point. */
export function tooltipLines(p: TickPlayersPoint): { time: string; tick: string; players: string; peak: string | null } {
  return {
    time: p.t,
    tick: p.mspt === null ? 'Not reported' : `${p.mspt.toFixed(1)} ms`,
    players: p.players === null ? 'Not reported' : String(Math.round(p.players)),
    peak: p.msptMax !== null && p.msptBand !== null ? `${p.msptMax.toFixed(1)} ms` : null,
  };
}
