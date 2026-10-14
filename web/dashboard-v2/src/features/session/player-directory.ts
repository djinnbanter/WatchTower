import { asArray, asRecord, num, str } from '@/lib/utils';

export type PlayerRow = {
  id: string;
  name: string;
  uuid: string;
  online: boolean;
  ping: number | null;
  dimension: string | null;
  playtime_seconds: number | null;
  last_seen: string | null;
};

export type WindowStats = {
  peak_concurrent: number | null;
  unique_players: number | null;
  player_hours: number | null;
  sessions: { player: string; minutes: number; join: string | null; leave: string | null }[];
};

function playtimeSeconds(info: Record<string, unknown>) {
  if (info.playtime_seconds != null) return num(info.playtime_seconds);
  if (info.total_seconds != null) return num(info.total_seconds);
  if (info.playtime_ticks != null) return num(info.playtime_ticks) / 20;
  if (info.playtime_hours != null) return num(info.playtime_hours) * 3600;
  return null;
}

function toPlayerRow(name: string, info: Record<string, unknown>): PlayerRow {
  const rawUuid = str(info.uuid);
  const uuid = rawUuid.startsWith('online:') ? '' : rawUuid;
  const displayName = str(info.name, name || '—');
  return {
    id: uuid || displayName,
    name: displayName,
    uuid,
    online: info.online === true,
    ping: info.ping == null ? null : num(info.ping),
    dimension: info.dimension == null ? null : str(info.dimension),
    playtime_seconds: playtimeSeconds(info),
    last_seen: info.last_seen == null ? null : str(info.last_seen),
  };
}

export function normalizePlayers(directory: unknown): PlayerRow[] {
  const dir = asRecord(directory);
  if (Array.isArray(dir.players)) {
    return asArray<Record<string, unknown>>(dir.players).map((p) =>
      toPlayerRow(str(p.name, '—'), p),
    );
  }

  return Object.entries(dir)
    .filter(([, info]) => info && typeof info === 'object' && !Array.isArray(info))
    .map(([name, info]) => toPlayerRow(name, asRecord(info)))
    .filter(
      (p) =>
        p.name &&
        p.name !== 'players' &&
        p.name !== 'window_stats' &&
        p.name !== 'scanned_at' &&
        p.name !== 'world_name' &&
        p.name !== 'online_count' &&
        p.name !== 'known_count',
    );
}

export function extractWindowStats(directory: unknown): WindowStats {
  const dir = asRecord(directory);
  const ws = asRecord(dir.window_stats);
  const sessions = asArray<Record<string, unknown>>(ws.sessions)
    .map((s) => ({
      player: str(s.player, '—'),
      minutes: num(s.minutes, 0),
      join: s.join == null ? null : str(s.join),
      leave: s.leave == null ? null : str(s.leave),
    }))
    .filter((s) => s.player && s.minutes > 0);
  return {
    peak_concurrent: ws.peak_concurrent == null ? null : num(ws.peak_concurrent),
    unique_players: ws.unique_players == null ? null : num(ws.unique_players),
    player_hours: ws.player_hours == null ? null : num(ws.player_hours),
    sessions,
  };
}

export function samplePoints(samples: Record<string, unknown>, key: string): { t: number; v: number }[] {
  return asArray<Record<string, unknown>>(samples[key])
    .map((p) => {
      const t = Date.parse(str(p.t));
      const v = num(p.v, NaN);
      if (!Number.isFinite(t) || !Number.isFinite(v)) return null;
      return { t, v };
    })
    .filter((p): p is { t: number; v: number } => p != null);
}

export function dailyPlayerAverages(
  points: { t: number; v: number }[],
  days = 14,
): { date: string; players_avg: number; players_peak: number }[] {
  if (!points.length) return [];
  const lastT = points[points.length - 1]!.t;
  const cutoff = lastT - days * 86_400_000;
  const buckets = new Map<string, { sum: number; n: number; peak: number; dayStart: number }>();
  for (const p of points) {
    if (p.t < cutoff) continue;
    const d = new Date(p.t);
    const key = `${d.getUTCFullYear()}-${String(d.getUTCMonth() + 1).padStart(2, '0')}-${String(
      d.getUTCDate(),
    ).padStart(2, '0')}`;
    const dayStart = Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate());
    const cur = buckets.get(key) ?? { sum: 0, n: 0, peak: 0, dayStart };
    cur.sum += p.v;
    cur.n += 1;
    cur.peak = Math.max(cur.peak, p.v);
    buckets.set(key, cur);
  }
  return [...buckets.entries()]
    .sort((a, b) => a[1].dayStart - b[1].dayStart)
    .map(([date, b]) => ({
      date,
      players_avg: b.n > 0 ? Math.round((b.sum / b.n) * 10) / 10 : 0,
      players_peak: Math.round(b.peak),
    }));
}
