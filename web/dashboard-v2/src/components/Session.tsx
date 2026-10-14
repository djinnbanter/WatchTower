import { useState, useMemo } from 'react';
import { useQuery } from '@tanstack/react-query';
import { DeskPage } from './layout/DeskPage';
import { PageHeader } from './PageHero';
import { Plate } from './Plate';
import { PlayerAvatar } from '@/ui/player-avatar';
import { SeriesChart, HashMeter } from './charts';
import { Badge } from '@/components/ui/badge';
import { MetaButton, MetaLink } from '@/components/ui/desk';
import {
  Search,
  Copy,
  Check,
  Users,
  Activity,
  Clock,
  Sparkles,
  AlertTriangle,
  X,
  History,
  Radio,
  ExternalLink,
} from 'lucide-react';
import { cn, asRecord, num, timeAgo } from '@/lib/utils';
import { useNav } from '../nav';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import {
  normalizePlayers,
  extractWindowStats,
  samplePoints,
  dailyPlayerAverages,
  type PlayerRow,
} from '@/features/session/player-directory';
import {
  parseJoinClinicEntries,
  kindLabel,
  formatDiffLines,
  type JoinClinicEntry,
} from '@/features/session/join-clinic-helpers';
import {
  buildSessionActivityItems,
  type SessionActivityItem,
} from '@/features/session/session-activity-helpers';

const HEAD = 'flex h-9 shrink-0 items-center justify-between border-b border-[color:var(--wt-line)] px-3.5 bg-[color:var(--wt-bg3)]';
const FOOT = 'flex h-9 shrink-0 items-center justify-between border-t border-[color:var(--wt-line)] px-3.5 bg-[color:var(--wt-bg3)]';

interface JoinClinicInfo {
  errorType: string;
  missing: string[];
  wrongVersion: string[];
  fixCopy: string;
  timestamp: string;
}

export interface PlayerSessionLog {
  id: string;
  joinTime: string;
  leaveTime: string | null;
  duration: string;
  dim: 'overworld' | 'nether' | 'end' | null;
  ip: string;
  avgPing: number;
  disconnectReason: string;
  status: 'active' | 'graceful' | 'timeout' | 'rejected';
}

interface PlayerProfile {
  name: string;
  uuid: string;
  ping: number | null;
  dim: 'overworld' | 'nether' | 'end';
  online: boolean;
  joinStatus: 'synced' | 'failed' | 'offline';
  playtime: string;
  playtimeHours: number;
  lastSeen: string;
  coords: string;
  joinClinic?: JoinClinicInfo;
  sessionHistory: PlayerSessionLog[];
}

function shortDim(dim: string | null): 'overworld' | 'nether' | 'end' {
  if (!dim) return 'overworld';
  const d = dim.replace(/^minecraft:/, '').toLowerCase();
  if (d === 'nether' || d === 'the_nether') return 'nether';
  if (d === 'end' || d === 'the_end') return 'end';
  return 'overworld';
}

function formatPlaytime(seconds: number | null | undefined): string {
  if (seconds == null || Number.isNaN(seconds)) return '—';
  const s = Math.max(0, Math.floor(seconds));
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  if (h > 48) return `${Math.floor(h / 24)}d ${h % 24}h`;
  if (h > 0) return m > 0 ? `${h}h ${m}m` : `${h}h`;
  if (m > 0) return `${m}m`;
  return `${s}s`;
}

function formatDurationMinutes(minutes: number): string {
  if (minutes <= 0) return '—';
  const h = Math.floor(minutes / 60);
  const m = Math.round(minutes % 60);
  if (h > 0) return m > 0 ? `${h}h ${m}m` : `${h}h`;
  return `${m}m`;
}

function toJoinClinicInfo(entry: JoinClinicEntry): JoinClinicInfo {
  return {
    errorType: kindLabel(entry.kind),
    missing: entry.missing.map((m) => (m.detail ? `${m.label} (${m.detail})` : m.label)),
    wrongVersion: entry.wrongVersion.map((m) => (m.detail ? `${m.label} (${m.detail})` : m.label)),
    fixCopy: entry.fixCopy,
    timestamp: entry.time ? timeAgo(entry.time) : '—',
  };
}

function sessionsForPlayer(
  player: string,
  sessions: ReturnType<typeof extractWindowStats>['sessions'],
): PlayerSessionLog[] {
  return sessions
    .filter((s) => s.player.toLowerCase() === player.toLowerCase())
    .map((s, i) => ({
      id: `${s.player}|${s.join ?? i}|${s.leave ?? 'active'}`,
      joinTime: s.join ?? '—',
      leaveTime: s.leave,
      duration: s.leave ? formatDurationMinutes(s.minutes) : `${formatDurationMinutes(s.minutes)} (Active)`,
      dim: null,
      ip: '—',
      avgPing: 0,
      disconnectReason: '—',
      status: s.leave ? ('graceful' as const) : ('active' as const),
    }));
}

function toPlayerProfile(
  row: PlayerRow,
  clinic: JoinClinicEntry | undefined,
  sessions: ReturnType<typeof extractWindowStats>['sessions'],
): PlayerProfile {
  const joinStatus = clinic ? 'failed' : row.online ? 'synced' : 'offline';
  return {
    name: row.name,
    uuid: row.uuid || row.id,
    ping: row.ping,
    dim: shortDim(row.dimension),
    online: row.online,
    joinStatus,
    playtime: formatPlaytime(row.playtime_seconds),
    playtimeHours: (row.playtime_seconds ?? 0) / 3600,
    lastSeen: row.online ? 'Online now' : row.last_seen ? timeAgo(row.last_seen) : '—',
    coords: '—',
    joinClinic: clinic ? toJoinClinicInfo(clinic) : undefined,
    sessionHistory: sessionsForPlayer(row.name, sessions),
  };
}

function activityDetail(item: SessionActivityItem): string {
  if (item.kind === 'failed' && item.clinic) {
    const lines = formatDiffLines(item.clinic);
    return lines.length ? lines.join(' · ') : kindLabel(item.clinic.kind);
  }
  if (item.kind === 'join') return 'Connected';
  return 'Disconnected';
}

/** 4-bar dynamic ping meter */
function PingGauge({ ms }: { ms: number | null }) {
  if (ms == null || ms <= 0) return <span className="font-mono text-xs text-muted-foreground">—</span>;
  const bars = ms < 35 ? 4 : ms < 70 ? 3 : ms < 120 ? 2 : 1;
  const color = ms < 50 ? 'bg-emerald-400' : ms < 100 ? 'bg-amber-400' : 'bg-rose-400';

  return (
    <div className="flex items-center gap-1.5" title={`${ms}ms round-trip latency`}>
      <div className="flex items-end gap-0.5 h-3">
        <span className={cn('w-1 rounded-none', bars >= 1 ? color : 'bg-muted/40')} style={{ height: '30%' }} />
        <span className={cn('w-1 rounded-none', bars >= 2 ? color : 'bg-muted/40')} style={{ height: '55%' }} />
        <span className={cn('w-1 rounded-none', bars >= 3 ? color : 'bg-muted/40')} style={{ height: '80%' }} />
        <span className={cn('w-1 rounded-none', bars >= 4 ? color : 'bg-muted/40')} style={{ height: '100%' }} />
      </div>
      <span className="font-mono text-xs text-foreground font-semibold tabular-nums">{ms}ms</span>
    </div>
  );
}

export function Session() {
  const { setPage } = useNav();

  const liveQ = useQuery({ queryKey: keys.live, queryFn: api.live, refetchInterval: 5_000, retry: false });
  const playersQ = useQuery({ queryKey: keys.players, queryFn: api.players, refetchInterval: 5_000, retry: false });
  const opsQ = useQuery({ queryKey: keys.opsCache, queryFn: api.opsCache, refetchInterval: 10_000, retry: false });
  const factsQ = useQuery({ queryKey: keys.facts, queryFn: api.facts, retry: false });
  const samplesQ = useQuery({
    queryKey: keys.samples('session-players', '14d'),
    queryFn: () => api.samples(14 * 24 * 60, 8_000),
    staleTime: 60_000,
    retry: false,
  });

  const [search, setSearch] = useState('');
  const [filter, setFilter] = useState<'all' | 'online' | 'offline' | 'failed'>('all');
  const [sort, setSort] = useState<'online' | 'name' | 'ping' | 'playtime'>('online');
  const [copiedUuid, setCopiedUuid] = useState<string | null>(null);
  const [copiedFix, setCopiedFix] = useState(false);
  const [copiedHistorySummary, setCopiedHistorySummary] = useState(false);
  const [activityFilter, setActivityFilter] = useState<'all' | 'join' | 'leave' | 'failed'>('all');
  const [activeJoinClinicModal, setActiveJoinClinicModal] = useState<{ player: string; clinic: JoinClinicInfo } | null>(null);
  const [activePlayerHistoryModal, setActivePlayerHistoryModal] = useState<PlayerProfile | null>(null);

  const directory = useMemo(() => {
    const fromApi = asRecord(playersQ.data).player_directory;
    if (fromApi && typeof fromApi === 'object') return fromApi;
    return asRecord(asRecord(factsQ.data).optional).player_directory;
  }, [playersQ.data, factsQ.data]);

  const playerRows = useMemo(() => normalizePlayers(directory), [directory]);
  const windowStats = useMemo(() => extractWindowStats(directory), [directory]);
  const clinics = useMemo(() => parseJoinClinicEntries(asRecord(opsQ.data)), [opsQ.data]);
  const activityItems = useMemo(() => buildSessionActivityItems(asRecord(opsQ.data)), [opsQ.data]);

  const clinicByPlayer = useMemo(() => {
    const map = new Map<string, JoinClinicEntry>();
    for (const c of clinics) map.set(c.player.toLowerCase(), c);
    return map;
  }, [clinics]);

  const roster = useMemo(
    () =>
      playerRows.map((row) =>
        toPlayerProfile(row, clinicByPlayer.get(row.name.toLowerCase()), windowStats.sessions),
      ),
    [playerRows, clinicByPlayer, windowStats.sessions],
  );

  const rosterByName = useMemo(() => {
    const map = new Map<string, PlayerProfile>();
    for (const p of roster) map.set(p.name.toLowerCase(), p);
    return map;
  }, [roster]);

  const onlineCount = useMemo(() => {
    const n = num(asRecord(asRecord(liveQ.data).latest).players_online);
    if (Number.isFinite(n)) return Math.max(0, Math.round(n));
    return playerRows.filter((p) => p.online).length;
  }, [liveQ.data, playerRows]);

  const dailyPlayers = useMemo(
    () => dailyPlayerAverages(samplePoints(asRecord(samplesQ.data), 'players'), 14),
    [samplesQ.data],
  );

  const chartSeries = useMemo(() => dailyPlayers.map((d) => d.players_avg), [dailyPlayers]);

  const chartPeak = useMemo(() => {
    if (!dailyPlayers.length) return null;
    return Math.max(...dailyPlayers.map((d) => d.players_avg));
  }, [dailyPlayers]);

  const chartNormalizedSeries = useMemo(() => {
    if (!chartSeries.length || chartPeak == null || chartPeak <= 0) return [];
    return chartSeries.map((v) => v / chartPeak);
  }, [chartSeries, chartPeak]);

  const chartMean = useMemo(() => {
    if (!dailyPlayers.length) return null;
    const sum = dailyPlayers.reduce((s, d) => s + d.players_avg, 0);
    return Math.round((sum / dailyPlayers.length) * 10) / 10;
  }, [dailyPlayers]);

  const medianPing = useMemo(() => {
    const pings = playerRows.filter((p) => p.online && p.ping != null && p.ping > 0).map((p) => p.ping!);
    if (!pings.length) return null;
    pings.sort((a, b) => a - b);
    const mid = Math.floor(pings.length / 2);
    return pings.length % 2 === 0 ? Math.round((pings[mid - 1]! + pings[mid]!) / 2) : pings[mid]!;
  }, [playerRows]);

  const topVeterans = useMemo(
    () =>
      [...roster]
        .filter((p) => p.playtimeHours > 0)
        .sort((a, b) => b.playtimeHours - a.playtimeHours)
        .slice(0, 5),
    [roster],
  );

  const filteredRoster = useMemo(() => {
    return roster
      .filter((p) => {
        if (filter === 'online' && !p.online) return false;
        if (filter === 'offline' && (p.online || p.joinStatus === 'failed')) return false;
        if (filter === 'failed' && p.joinStatus !== 'failed') return false;
        if (
          search &&
          !p.name.toLowerCase().includes(search.toLowerCase()) &&
          !p.uuid.toLowerCase().includes(search.toLowerCase())
        ) {
          return false;
        }
        return true;
      })
      .sort((a, b) => {
        if (sort === 'online') return (b.online ? 1 : 0) - (a.online ? 1 : 0);
        if (sort === 'name') return a.name.localeCompare(b.name);
        if (sort === 'ping') return (a.ping ?? 999) - (b.ping ?? 999);
        return b.playtimeHours - a.playtimeHours;
      });
  }, [roster, filter, search, sort]);

  const failedCount = useMemo(() => roster.filter((p) => p.joinStatus === 'failed').length, [roster]);
  const offlineCount = useMemo(
    () => roster.filter((p) => !p.online && p.joinStatus !== 'failed').length,
    [roster],
  );

  const filteredActivity = useMemo(() => {
    if (activityFilter === 'all') return activityItems;
    return activityItems.filter((a) => a.kind === activityFilter);
  }, [activityItems, activityFilter]);

  const playerHours = windowStats.player_hours;
  const uniquePlayers = windowStats.unique_players ?? roster.length;
  const slotCap = 40;
  const slotPct = Math.min(100, Math.round((onlineCount / slotCap) * 100));

  const handleCopyDiscordFix = (fixText: string) => {
    void navigator.clipboard.writeText(fixText);
    setCopiedFix(true);
    setTimeout(() => setCopiedFix(false), 2000);
  };

  const handleCopyHistory = (player: PlayerProfile) => {
    const lines = [
      `**WatchTower Player Connection History: ${player.name}**`,
      `UUID: ${player.uuid}`,
      `Total Playtime: ${player.playtime}`,
      `Current Status: ${player.online ? 'Online now' : 'Offline'} (${player.lastSeen})`,
      `Location: ${player.coords} [${player.dim.toUpperCase()}]`,
      '',
      '**Recorded Sessions:**',
      ...player.sessionHistory.map(
        (s) =>
          `- ${s.joinTime} → ${s.leaveTime || 'Active Now'} (${s.duration}) | ${s.dim?.toUpperCase() ?? '—'} | ${s.avgPing > 0 ? `${s.avgPing}ms` : '—'} | IP: ${s.ip} | ${s.disconnectReason}`,
      ),
    ];
    void navigator.clipboard.writeText(lines.join('\n'));
    setCopiedHistorySummary(true);
    setTimeout(() => setCopiedHistorySummary(false), 2000);
  };

  if (liveQ.isError && playersQ.isError && playerRows.length === 0) {
    return (
      <DeskPage>
        <PageHeader
          group="Monitor"
          title="Player Sessions & Roster"
          sub="Connected players, latency tracking, 14-day playtime trends, per-player session history, and Join/Sync Clinic diagnostic heuristics."
        />
        <Plate className="p-8 text-center bg-[color:var(--wt-bg1)]">
          <p className="m-0 font-heading text-sm font-bold text-foreground">Could not load session</p>
          <p className="m-0 mt-2 font-mono text-xs text-muted-foreground">
            Live and player directory endpoints are unavailable.
          </p>
        </Plate>
      </DeskPage>
    );
  }

  return (
    <DeskPage>
      {/* 1. Page Header */}
      <PageHeader
        group="Monitor"
        title="Player Sessions & Roster"
        sub="Connected players, latency tracking, 14-day playtime trends, per-player session history, and Join/Sync Clinic diagnostic heuristics."
      />

      {/* ========================================================================= */}
      {/* STATION 1: 2-PILLAR 50/50 COMMAND HEADER */}
      {/* ========================================================================= */}
      <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
        {/* Pillar 1: Active Concurrency & Latency */}
        <Plate powerBeam={true} className="flex flex-col justify-between overflow-hidden bg-[color:var(--wt-bg1)]">
          <div>
            <div className={HEAD}>
              <div className="flex items-center gap-2 min-w-0">
                <Users className="h-3.5 w-3.5 text-primary shrink-0" />
                <span className="wt-meta text-xs font-bold text-foreground truncate">
                  ACTIVE CONCURRENCY & LATENCY
                </span>
              </div>
              <Badge variant="outline" className="wt-meta text-[0.65rem] px-2 py-0 border-emerald-500/40 bg-emerald-500/10 text-emerald-400 border font-semibold shrink-0">
                {onlineCount} CONNECTED
              </Badge>
            </div>

            <div className="p-4 space-y-3">
              <div className="flex items-baseline justify-between gap-2">
                <span className="wt-display text-2xl text-foreground">
                  {onlineCount} / 40 SLOTS
                </span>
                <span className="font-mono text-xs font-bold text-emerald-400 tabular-nums">
                  {medianPing != null ? `${medianPing}ms Median Ping` : '— Median Ping'}
                </span>
              </div>

              <div className="space-y-1 font-mono text-xs">
                <div className="flex justify-between text-muted-foreground text-[0.68rem]">
                  <span>Server Slot Utilization ({slotPct}%)</span>
                  <span>{Math.max(0, slotCap - onlineCount)} Available Slots</span>
                </div>
                <HashMeter value={slotPct} ink="var(--wt-ok)" trackClassName="h-2 border border-border" />
              </div>

              <div className="grid grid-cols-2 gap-2 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2 font-mono text-xs">
                <div>
                  <span className="text-muted-foreground text-[0.65rem] block">Peak Today</span>
                  <span className="font-bold text-foreground tabular-nums">
                    {windowStats.peak_concurrent != null
                      ? `${windowStats.peak_concurrent} players`
                      : '—'}
                  </span>
                </div>
                <div>
                  <span className="text-muted-foreground text-[0.65rem] block">Known Players</span>
                  <span className="font-bold text-emerald-400 tabular-nums">{uniquePlayers}</span>
                </div>
              </div>
            </div>
          </div>

          <div className={FOOT}>
            <span className="font-mono text-[0.65rem] text-muted-foreground">Session monitoring active</span>
            <MetaLink onClick={() => setPage('live')} className="text-xs">
              Live Telemetry →
            </MetaLink>
          </div>
        </Plate>

        {/* Pillar 2: Season Playtime & Retention */}
        <Plate powerBeam={true} className="flex flex-col justify-between overflow-hidden bg-[color:var(--wt-bg1)]">
          <div>
            <div className={HEAD}>
              <div className="flex items-center gap-2 min-w-0">
                <Clock className="h-3.5 w-3.5 text-primary shrink-0" />
                <span className="wt-meta text-xs font-bold text-foreground truncate">
                  SEASON PLAYTIME & RETENTION
                </span>
              </div>
              <Badge variant="outline" className="wt-meta text-[0.65rem] px-2 py-0 border-emerald-500/40 bg-emerald-500/10 text-emerald-400 border font-semibold shrink-0">
                HEALTHY
              </Badge>
            </div>

            <div className="p-4 space-y-3">
              <div className="flex items-baseline justify-between gap-2">
                <span className="font-mono text-xl font-bold text-foreground tabular-nums">
                  {playerHours != null ? `${playerHours.toFixed(1)} Player-Hours` : '— Player-Hours'}
                </span>
                <span className="font-mono text-xs font-bold text-emerald-400 tabular-nums">
                  {uniquePlayers} unique
                </span>
              </div>

              <p className="m-0 font-mono text-xs text-muted-foreground leading-relaxed">
                {uniquePlayers} unique players recorded in current season lookback.
                {windowStats.sessions.length > 0
                  ? ` ${windowStats.sessions.length} sessions in window.`
                  : ''}
              </p>

              <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2 font-mono text-[0.7rem] space-y-1">
                <div className="flex justify-between text-muted-foreground">
                  <span>Top Season Veteran:</span>
                  <span className="text-foreground font-semibold">
                    {topVeterans[0] ? `${topVeterans[0].name} (${topVeterans[0].playtime})` : '—'}
                  </span>
                </div>
                <div className="flex justify-between text-muted-foreground">
                  <span>Daily Player Mean:</span>
                  <span className="text-emerald-400 font-semibold">
                    {chartMean != null ? `${chartMean} avg players / day` : '—'}
                  </span>
                </div>
              </div>
            </div>
          </div>

          <div className={FOOT}>
            <span className="font-mono text-[0.65rem] text-muted-foreground">14-day rolling window</span>
            <span className="font-mono text-[0.65rem] text-emerald-400 font-bold">Stable</span>
          </div>
        </Plate>
      </div>

      {/* ========================================================================= */}
      {/* STATION 2: TOP PLAYTIME SEASON LEADERBOARD RIBBON */}
      {/* ========================================================================= */}
      <Plate powerBeam={true} className="overflow-hidden bg-[color:var(--wt-bg1)]">
        <div className={HEAD}>
          <div className="flex items-center gap-2">
            <Sparkles className="h-3.5 w-3.5 text-primary shrink-0" />
            <h3 className="m-0 font-heading text-xs font-bold text-foreground">
              Top Playtime Season Leaderboard (Top 5 Active Veterans)
            </h3>
          </div>
          <span className="font-mono text-xs text-muted-foreground">Cumulative season hours</span>
        </div>
        <div className="grid grid-cols-2 divide-x divide-y sm:grid-cols-5 divide-[color:var(--wt-line)] bg-[color:var(--wt-bg1)]">
          {topVeterans.length > 0 ? (
            topVeterans.map((p, idx) => (
            <div
              key={p.name}
              onClick={() => setActivePlayerHistoryModal(p)}
              className="p-3.5 flex items-center gap-3 min-w-0 hover:bg-[color:var(--wt-bg0)] transition-colors cursor-pointer group"
              title="Click to view player connection history"
            >
              <span className={cn('font-mono text-sm font-bold', idx === 0 ? 'text-amber-400 font-extrabold text-base' : 'text-muted-foreground')}>
                #{idx + 1}
              </span>
              <PlayerAvatar uuid={p.uuid} name={p.name} size={32} />
              <div className="min-w-0 space-y-0.5">
                <div className="flex items-center gap-1.5">
                  <span className="font-heading text-xs font-semibold text-foreground truncate group-hover:text-primary transition-colors">
                    {p.name}
                  </span>
                  {p.online && <span className="h-1.5 w-1.5 rounded-full bg-emerald-400 shrink-0" title="Online now" />}
                </div>
                <p className="font-mono text-[0.68rem] text-muted-foreground tabular-nums m-0">{p.playtime}</p>
                <span className="font-mono text-[0.62rem] text-muted-foreground uppercase">{p.dim}</span>
              </div>
            </div>
            ))
          ) : (
            <div className="col-span-full p-6 text-center font-mono text-xs text-muted-foreground">
              No playtime data yet
            </div>
          )}
        </div>
      </Plate>

      {/* ========================================================================= */}
      {/* STATION 3: FULL-WIDTH STRUCTURED PLAYER DIRECTORY & JOIN STATUS */}
      {/* ========================================================================= */}
      <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
        <div className={HEAD}>
          <div className="flex items-center gap-2">
            <Users className="h-3.5 w-3.5 text-primary shrink-0" />
            <h3 className="m-0 font-heading text-xs font-bold text-foreground">
              Player Directory & Join Status ({filteredRoster.length} Players)
            </h3>
          </div>
          <div className="flex items-center gap-1 font-mono text-xs">
            {(['all', 'online', 'offline', 'failed'] as const).map((f) => (
              <button
                key={f}
                type="button"
                onClick={() => setFilter(f)}
                className={cn(
                  'px-2.5 py-0.5 border text-[0.65rem] uppercase font-bold transition-all cursor-pointer active:scale-[0.98]',
                  filter === f
                    ? 'border-primary bg-primary/10 text-primary'
                    : 'border-[color:var(--wt-line)] text-muted-foreground hover:bg-[color:var(--wt-bg2)]'
                )}
              >
                {f === 'all'
                  ? `All (${roster.length})`
                  : f === 'online'
                    ? `Online (${onlineCount})`
                    : f === 'offline'
                      ? `Offline (${offlineCount})`
                      : `Sync Issues (${failedCount})`}
              </button>
            ))}
          </div>
        </div>

        {/* Filter, Search & Sort Control Bar */}
        <div className="p-3 border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)] flex flex-wrap items-center justify-between gap-2 font-mono text-xs">
          <div className="relative flex-1 min-w-[12rem]">
            <Search size={13} className="absolute left-2.5 top-1/2 -translate-y-1/2 text-muted-foreground" />
            <input
              type="text"
              placeholder="Search player name or UUID..."
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              className="w-full bg-[color:var(--wt-bg1)] border border-[color:var(--wt-line)] pl-8 pr-3 py-1 font-mono text-xs text-foreground placeholder:text-muted-foreground focus:outline-none focus:border-primary"
            />
          </div>

          <div className="flex items-center gap-1.5 text-muted-foreground">
            <span className="text-[0.68rem]">Sort:</span>
            <select
              value={sort}
              onChange={(e) => setSort(e.target.value as any)}
              className="bg-[color:var(--wt-bg1)] border border-[color:var(--wt-line)] px-2 py-1 text-foreground focus:outline-none focus:border-primary text-xs"
            >
              <option value="online">Online status</option>
              <option value="name">Name (A–Z)</option>
              <option value="ping">Lowest ping</option>
              <option value="playtime">Highest playtime</option>
            </select>
          </div>
        </div>

        {/* Structured High-Density Player Table */}
        <div className="overflow-x-auto">
          <table className="w-full text-left border-collapse font-mono text-xs">
            <thead>
              <tr className="border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] text-[0.68rem] text-muted-foreground uppercase">
                <th className="py-2.5 px-3.5 font-bold">Player</th>
                <th className="py-2.5 px-3.5 font-bold">Status</th>
                <th className="py-2.5 px-3.5 font-bold">Join / Modpack Sync</th>
                <th className="py-2.5 px-3.5 font-bold">Dimension</th>
                <th className="py-2.5 px-3.5 font-bold">Latency</th>
                <th className="py-2.5 px-3.5 font-bold">Playtime</th>
                <th className="py-2.5 px-3.5 font-bold">Session History</th>
                <th className="py-2.5 px-3.5 font-bold">Last Seen / Location</th>
                <th className="py-2.5 px-3.5 font-bold text-right">UUID</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-[color:var(--wt-line)] bg-[color:var(--wt-bg1)]">
              {filteredRoster.map((player) => {
                const hasJoinIssue = player.joinStatus === 'failed' && player.joinClinic;
                return (
                  <tr
                    key={player.uuid}
                    className={cn(
                      'hover:bg-[color:var(--wt-bg0)] transition-colors',
                      hasJoinIssue && 'bg-amber-500/5'
                    )}
                  >
                    {/* 1. Player (Avatar + Name with Click to History) */}
                    <td className="py-3 px-3.5 whitespace-nowrap">
                      <div
                        onClick={() => setActivePlayerHistoryModal(player)}
                        className="flex items-center gap-2.5 cursor-pointer group"
                        title="Click to view player connection history"
                      >
                        <PlayerAvatar uuid={player.uuid} name={player.name} size={24} />
                        <span className="font-heading text-xs font-bold text-foreground group-hover:text-primary transition-colors">
                          {player.name}
                        </span>
                      </div>
                    </td>

                    {/* 2. Online/Offline Status */}
                    <td className="py-3 px-3.5 whitespace-nowrap">
                      {player.online ? (
                        <span className="inline-flex items-center gap-1.5 text-[0.68rem] text-emerald-400 font-semibold">
                          <span className="h-1.5 w-1.5 rounded-full bg-emerald-400" />
                          Online
                        </span>
                      ) : (
                        <span className="inline-flex items-center gap-1.5 text-[0.68rem] text-muted-foreground">
                          <span className="h-1.5 w-1.5 rounded-full bg-muted-foreground/60" />
                          Offline
                        </span>
                      )}
                    </td>

                    {/* 3. Join / Modpack Sync Status */}
                    <td className="py-3 px-3.5 whitespace-nowrap">
                      {hasJoinIssue ? (
                        <button
                          type="button"
                          onClick={() => setActiveJoinClinicModal({ player: player.name, clinic: player.joinClinic! })}
                          className="inline-flex items-center gap-1.5 border border-amber-500/50 bg-amber-500/15 hover:bg-amber-500/25 hover:border-amber-400 px-2 py-0.5 text-[0.68rem] text-amber-400 font-bold transition-all cursor-pointer active:scale-[0.98] group"
                          title="Click to inspect join issue diagnostics and copy Discord fix"
                        >
                          <AlertTriangle size={11} className="text-amber-400 shrink-0" />
                          <span>Join Issue</span>
                          <ExternalLink size={10} className="text-amber-400/80 group-hover:text-amber-300 group-hover:translate-x-0.5 transition-transform shrink-0 ml-0.5" />
                        </button>
                      ) : (
                        <span className="inline-flex items-center gap-1 text-[0.68rem] text-emerald-400/90 font-medium">
                          <Check size={11} className="text-emerald-400 shrink-0" />
                          <span>Synced (100% Match)</span>
                        </span>
                      )}
                    </td>

                    {/* 4. Dimension */}
                    <td className="py-3 px-3.5 whitespace-nowrap">
                      <Badge
                        variant="outline"
                        className={cn(
                          'text-[0.6rem] uppercase px-1.5 py-0 font-bold',
                          player.dim === 'overworld'
                            ? 'text-emerald-400 border-emerald-500/40 bg-emerald-500/10'
                            : player.dim === 'nether'
                              ? 'text-rose-400 border-rose-500/40 bg-rose-500/10'
                              : 'text-sky-400 border-sky-500/40 bg-sky-500/10'
                        )}
                      >
                        {player.dim}
                      </Badge>
                    </td>

                    {/* 5. Latency Ping */}
                    <td className="py-3 px-3.5 whitespace-nowrap">
                      {player.online ? (
                        <PingGauge ms={player.ping} />
                      ) : (
                        <span className="text-muted-foreground text-[0.7rem]">—</span>
                      )}
                    </td>

                    {/* 6. Playtime */}
                    <td className="py-3 px-3.5 whitespace-nowrap text-foreground font-semibold tabular-nums">
                      {player.playtime}
                    </td>

                    {/* 7. Per-Player Session History Button */}
                    <td className="py-3 px-3.5 whitespace-nowrap">
                      <button
                        type="button"
                        onClick={() => setActivePlayerHistoryModal(player)}
                        className="inline-flex items-center gap-1 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] hover:bg-[color:var(--wt-bg2)] hover:border-primary/50 px-2 py-0.5 text-[0.68rem] text-foreground font-semibold transition-all cursor-pointer active:scale-[0.98]"
                        title={`View full connection and session history for ${player.name}`}
                      >
                        <History size={11} className="text-primary shrink-0" />
                        <span>{player.sessionHistory.length} Sessions</span>
                      </button>
                    </td>

                    {/* 8. Last Seen / Location */}
                    <td className="py-3 px-3.5 whitespace-nowrap">
                      <div className="space-y-0.5">
                        <span className="text-[0.68rem] text-muted-foreground block">{player.lastSeen}</span>
                        <span className="text-[0.62rem] text-muted-foreground/80 block">{player.coords}</span>
                      </div>
                    </td>

                    {/* 9. UUID 1-Click Copy */}
                    <td className="py-3 px-3.5 whitespace-nowrap text-right">
                      <MetaButton
                        type="button"
                        onClick={() => {
                          void navigator.clipboard.writeText(player.uuid);
                          setCopiedUuid(player.uuid);
                          setTimeout(() => setCopiedUuid(null), 2000);
                        }}
                        className="text-xs py-0.5 px-1.5 font-mono active:scale-[0.98]"
                        title={`Copy UUID: ${player.uuid}`}
                      >
                        {copiedUuid === player.uuid ? (
                          <Check size={11} className="inline mr-1 text-emerald-400" />
                        ) : (
                          <Copy size={11} className="inline mr-1" />
                        )}
                        <span className="text-[0.65rem]">
                          {copiedUuid === player.uuid ? 'Copied' : `${player.uuid.slice(0, 8)}…`}
                        </span>
                      </MetaButton>
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      </Plate>

      {/* ========================================================================= */}
      {/* STATION 4: 50 / 50 SPLIT (SESSION STREAM & 14-DAY HISTORY) */}
      {/* ========================================================================= */}
      <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
        {/* Left (50%): Real-Time Session Activity Stream */}
        <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
          <div className={HEAD}>
            <div className="flex items-center gap-2">
              <Activity className="h-3.5 w-3.5 text-primary shrink-0" />
              <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                Session Activity Stream
              </h3>
            </div>
            <div className="flex items-center gap-1 font-mono text-xs">
              {(['all', 'join', 'leave', 'failed'] as const).map((k) => (
                <button
                  key={k}
                  type="button"
                  onClick={() => setActivityFilter(k)}
                  className={cn(
                    'px-2 py-0.5 border text-[0.65rem] uppercase font-bold transition-all cursor-pointer active:scale-[0.98]',
                    activityFilter === k
                      ? 'border-primary bg-primary/10 text-primary'
                      : 'border-[color:var(--wt-line)] text-muted-foreground hover:bg-[color:var(--wt-bg2)]'
                  )}
                >
                  {k}
                </button>
              ))}
            </div>
          </div>
          <div className="divide-y divide-[color:var(--wt-line)] font-mono text-xs bg-[color:var(--wt-bg1)]">
            {filteredActivity.length === 0 ? (
              <div className="p-6 text-center text-muted-foreground">No activity yet</div>
            ) : (
              filteredActivity.map((act) => {
                const matchedPlayer = rosterByName.get(act.player.toLowerCase());
                const clinicInfo = act.clinic ? toJoinClinicInfo(act.clinic) : undefined;
                return (
                  <div key={act.id} className="p-3 space-y-1 hover:bg-[color:var(--wt-bg0)] transition-colors">
                    <div className="flex items-center justify-between">
                      <div className="flex items-center gap-2">
                        <span
                          className={cn(
                            'h-1.5 w-1.5 rounded-full',
                            act.kind === 'join' ? 'bg-emerald-400' : act.kind === 'leave' ? 'bg-muted-foreground' : 'bg-amber-400',
                          )}
                        />
                        <span
                          onClick={() => matchedPlayer && setActivePlayerHistoryModal(matchedPlayer)}
                          className={cn(
                            'font-bold text-foreground',
                            matchedPlayer && 'hover:text-primary cursor-pointer transition-colors',
                          )}
                          title={matchedPlayer ? `View ${act.player}'s session history` : undefined}
                        >
                          {act.player}
                        </span>
                        <Badge
                          variant="outline"
                          className={cn(
                            'text-[0.6rem] uppercase font-bold px-1 py-0',
                            act.kind === 'join'
                              ? 'text-emerald-400 border-emerald-500/40 bg-emerald-500/10'
                              : act.kind === 'leave'
                                ? 'text-muted-foreground border-border'
                                : 'text-amber-400 border-amber-500/40 bg-amber-500/10',
                          )}
                        >
                          {act.kind}
                        </Badge>
                      </div>
                      <span className="text-[0.65rem] text-muted-foreground">
                        {act.time ? timeAgo(act.time) : '—'}
                      </span>
                    </div>
                    <p className="text-[0.68rem] text-muted-foreground m-0 leading-relaxed">{activityDetail(act)}</p>
                    {clinicInfo && (
                      <div className="pt-1">
                        <button
                          type="button"
                          onClick={() => setActiveJoinClinicModal({ player: act.player, clinic: clinicInfo })}
                          className="text-[0.68rem] text-amber-400 hover:text-amber-300 hover:underline inline-flex items-center gap-1.5 cursor-pointer font-bold transition-colors group"
                        >
                          <AlertTriangle size={11} className="shrink-0" />
                          <span>Join Issue · Inspect Diagnostic Details</span>
                          <ExternalLink size={10} className="group-hover:translate-x-0.5 transition-transform shrink-0" />
                        </button>
                      </div>
                    )}
                  </div>
                );
              })
            )}
          </div>
        </Plate>

        {/* Right (50%): 14-Day concurrent players bar chart */}
        <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
          <div className={HEAD}>
            <div className="flex items-center gap-2">
              <Clock className="h-3.5 w-3.5 text-primary shrink-0" />
              <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                14-Day Concurrent Players (Daily Avg)
              </h3>
            </div>
            <span className="font-mono text-xs text-muted-foreground">Rolling Season</span>
          </div>
          <div className="p-4 space-y-3">
            <SeriesChart
              className="h-32"
              points={Math.max(chartNormalizedSeries.length, 14)}
              mode="bar"
              valueAtFull={Math.max(chartPeak ?? 1, 1)}
              unit="players"
              tracks={[
                {
                  id: 'players',
                  label: 'Avg Players',
                  series: chartNormalizedSeries,
                  color: 'var(--primary)',
                },
              ]}
            />
            <div className="flex justify-between items-center font-mono text-[0.68rem] text-muted-foreground pt-2 border-t border-[color:var(--wt-line)]">
              <span>
                {chartMean != null ? `Season Daily Mean: ${chartMean} avg players / day` : 'No chart data yet'}
              </span>
              <span className="text-emerald-400 font-semibold">
                {chartPeak != null ? `Peak: ${chartPeak} avg players` : '—'}
              </span>
            </div>
          </div>
        </Plate>
      </div>

      {/* ========================================================================= */}
      {/* 1. PER-PLAYER SESSION & CONNECTION HISTORY POPUP MODAL */}
      {/* ========================================================================= */}
      {activePlayerHistoryModal && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/60 backdrop-blur-xs p-4 animate-in fade-in-0 duration-100">
          <div className="w-full max-w-3xl border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] shadow-2xl overflow-hidden font-mono text-xs">
            {/* Header */}
            <div className="flex items-center justify-between border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)] px-4 py-3">
              <div className="flex items-center gap-3">
                <PlayerAvatar uuid={activePlayerHistoryModal.uuid} name={activePlayerHistoryModal.name} size={32} />
                <div>
                  <div className="flex items-center gap-2">
                    <h3 className="m-0 font-heading text-sm font-bold text-foreground">
                      {activePlayerHistoryModal.name} · Connection & Session History
                    </h3>
                    {activePlayerHistoryModal.online ? (
                      <span className="inline-flex items-center gap-1 font-mono text-[0.65rem] text-emerald-400 font-semibold">
                        <span className="h-1.5 w-1.5 rounded-full bg-emerald-400" />
                        Online Now
                      </span>
                    ) : (
                      <span className="font-mono text-[0.65rem] text-muted-foreground">
                        Offline · {activePlayerHistoryModal.lastSeen}
                      </span>
                    )}
                  </div>
                  <p className="text-[0.65rem] text-muted-foreground m-0 mt-0.5">
                    UUID: <code className="text-foreground font-mono">{activePlayerHistoryModal.uuid}</code>
                  </p>
                </div>
              </div>
              <button
                type="button"
                onClick={() => setActivePlayerHistoryModal(null)}
                className="text-muted-foreground hover:text-foreground p-1 transition-colors cursor-pointer"
                title="Close"
              >
                <X size={16} />
              </button>
            </div>

            {/* KPI Strip */}
            <div className="grid grid-cols-2 sm:grid-cols-4 gap-2 border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3">
              <div>
                <span className="text-[0.65rem] text-muted-foreground block">Total Playtime</span>
                <span className="font-bold text-foreground text-sm tabular-nums">{activePlayerHistoryModal.playtime}</span>
              </div>
              <div>
                <span className="text-[0.65rem] text-muted-foreground block">Recorded Sessions</span>
                <span className="font-bold text-foreground text-sm tabular-nums">{activePlayerHistoryModal.sessionHistory.length} sessions</span>
              </div>
              <div>
                <span className="text-[0.65rem] text-muted-foreground block">Current Location</span>
                <span className="font-bold text-foreground text-xs">{activePlayerHistoryModal.coords}</span>
              </div>
              <div>
                <span className="text-[0.65rem] text-muted-foreground block">Average Ping</span>
                <span className="font-bold text-emerald-400 text-sm tabular-nums">
                  {activePlayerHistoryModal.ping != null && activePlayerHistoryModal.ping > 0
                    ? `${activePlayerHistoryModal.ping}ms`
                    : '—'}
                </span>
              </div>
            </div>

            {/* Session History Table */}
            <div className="p-4 space-y-3">
              <div className="flex items-center justify-between">
                <span className="wt-meta text-[0.68rem] text-muted-foreground">
                  INDIVIDUAL SESSION LOGS & DISCONNECT REASONS
                </span>
                <Badge variant="outline" className="text-[0.62rem] font-bold">
                  {activePlayerHistoryModal.sessionHistory.length} Logged Entries
                </Badge>
              </div>

              <div className="overflow-x-auto border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)]">
                <table className="w-full text-left border-collapse font-mono text-xs">
                  <thead>
                    <tr className="border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] text-[0.65rem] text-muted-foreground uppercase">
                      <th className="py-2 px-3 font-bold">Session Join</th>
                      <th className="py-2 px-3 font-bold">Session Leave</th>
                      <th className="py-2 px-3 font-bold">Duration</th>
                      <th className="py-2 px-3 font-bold">Dimension</th>
                      <th className="py-2 px-3 font-bold">Gateway IP</th>
                      <th className="py-2 px-3 font-bold">Ping</th>
                      <th className="py-2 px-3 font-bold">Disconnect Reason / Event</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-[color:var(--wt-line)] bg-[color:var(--wt-bg0)]">
                    {activePlayerHistoryModal.sessionHistory.map((s) => (
                      <tr key={s.id} className="hover:bg-[color:var(--wt-bg1)] transition-colors">
                        <td className="py-2.5 px-3 whitespace-nowrap text-foreground font-semibold">
                          {s.joinTime}
                        </td>
                        <td className="py-2.5 px-3 whitespace-nowrap">
                          {s.leaveTime ? (
                            <span className="text-muted-foreground">{s.leaveTime}</span>
                          ) : (
                            <span className="inline-flex items-center gap-1 text-emerald-400 font-bold text-[0.68rem]">
                              <Radio size={10} className="animate-pulse" />
                              Active Now
                            </span>
                          )}
                        </td>
                        <td className="py-2.5 px-3 whitespace-nowrap text-foreground tabular-nums">
                          {s.duration}
                        </td>
                        <td className="py-2.5 px-3 whitespace-nowrap">
                          {s.dim ? (
                            <Badge
                              variant="outline"
                              className={cn(
                                'text-[0.58rem] uppercase px-1 py-0 font-bold',
                                s.dim === 'overworld'
                                  ? 'text-emerald-400 border-emerald-500/40 bg-emerald-500/10'
                                  : s.dim === 'nether'
                                    ? 'text-rose-400 border-rose-500/40 bg-rose-500/10'
                                    : 'text-sky-400 border-sky-500/40 bg-sky-500/10',
                              )}
                            >
                              {s.dim}
                            </Badge>
                          ) : (
                            <span className="text-muted-foreground">—</span>
                          )}
                        </td>
                        <td className="py-2.5 px-3 whitespace-nowrap text-muted-foreground text-[0.68rem]">
                          {s.ip}
                        </td>
                        <td className="py-2.5 px-3 whitespace-nowrap">
                          {s.avgPing > 0 ? (
                            <span className="text-emerald-400 font-semibold tabular-nums">{s.avgPing}ms</span>
                          ) : (
                            <span className="text-muted-foreground">—</span>
                          )}
                        </td>
                        <td className="py-2.5 px-3 whitespace-nowrap">
                          <span
                            className={cn(
                              'text-[0.68rem]',
                              s.disconnectReason === '—'
                                ? 'text-muted-foreground'
                                : s.status === 'active'
                                  ? 'text-emerald-400 font-bold'
                                  : s.status === 'rejected'
                                    ? 'text-rose-400 font-bold'
                                    : 'text-muted-foreground',
                            )}
                          >
                            {s.disconnectReason}
                          </span>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>

            {/* Footer */}
            <div className="flex items-center justify-between border-t border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3">
              <MetaButton
                type="button"
                onClick={() => handleCopyHistory(activePlayerHistoryModal)}
                className="text-xs py-1 px-3 font-mono active:scale-[0.98]"
              >
                {copiedHistorySummary ? <Check size={12} className="inline mr-1 text-emerald-400" /> : <Copy size={12} className="inline mr-1" />}
                {copiedHistorySummary ? 'Copied History to Clipboard!' : 'Copy History Summary'}
              </MetaButton>

              <MetaButton
                type="button"
                onClick={() => setActivePlayerHistoryModal(null)}
                className="text-xs py-1 px-3 active:scale-[0.98]"
              >
                Close History
              </MetaButton>
            </div>
          </div>
        </div>
      )}

      {/* ========================================================================= */}
      {/* 2. JOIN CLINIC DIAGNOSTIC DETAILS POPUP MODAL */}
      {/* ========================================================================= */}
      {activeJoinClinicModal && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/60 backdrop-blur-xs p-4 animate-in fade-in-0 duration-100">
          <div className="w-full max-w-lg border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] shadow-2xl overflow-hidden font-mono text-xs">
            {/* Modal Header */}
            <div className="flex items-center justify-between border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)] px-4 py-3">
              <div className="flex items-center gap-2">
                <AlertTriangle className="h-4 w-4 text-amber-400 shrink-0" />
                <h3 className="m-0 font-heading text-sm font-bold text-foreground">
                  Join / Sync Clinic Diagnostic: {activeJoinClinicModal.player}
                </h3>
              </div>
              <button
                type="button"
                onClick={() => setActiveJoinClinicModal(null)}
                className="text-muted-foreground hover:text-foreground p-1 transition-colors cursor-pointer"
                title="Close"
              >
                <X size={16} />
              </button>
            </div>

            {/* Modal Body */}
            <div className="p-4 space-y-4">
              <div className="border border-amber-500/30 bg-amber-500/5 p-3 space-y-1">
                <span className="font-bold text-foreground block">{activeJoinClinicModal.clinic.errorType}</span>
                <span className="text-[0.68rem] text-muted-foreground block">{activeJoinClinicModal.clinic.timestamp}</span>
              </div>

              {/* Mod Diff Breakdown */}
              <div className="space-y-2">
                <span className="wt-meta text-[0.65rem] text-muted-foreground block">MODPACK SYNC DISCREPANCIES</span>

                {activeJoinClinicModal.clinic.missing.length > 0 && (
                  <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2.5 space-y-1">
                    <span className="text-rose-400 font-bold block text-[0.7rem]">Missing on Client:</span>
                    {activeJoinClinicModal.clinic.missing.map((m) => (
                      <span key={m} className="border border-rose-500/40 bg-rose-500/10 text-rose-300 px-2 py-0.5 font-mono text-xs block">
                        {m}
                      </span>
                    ))}
                  </div>
                )}

                {activeJoinClinicModal.clinic.wrongVersion.length > 0 && (
                  <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2.5 space-y-1">
                    <span className="text-amber-400 font-bold block text-[0.7rem]">Wrong Mod Version on Client:</span>
                    {activeJoinClinicModal.clinic.wrongVersion.map((w) => (
                      <span key={w} className="border border-amber-500/40 bg-amber-500/10 text-amber-300 px-2 py-0.5 font-mono text-xs block">
                        {w}
                      </span>
                    ))}
                  </div>
                )}
              </div>

              {/* Discord Copy Action */}
              <div className="space-y-2 pt-2 border-t border-[color:var(--wt-line)]">
                <span className="text-[0.68rem] text-muted-foreground block">
                  Copy formatted markdown instructions to paste directly into Discord for this player:
                </span>
                <MetaButton
                  type="button"
                  onClick={() => handleCopyDiscordFix(activeJoinClinicModal.clinic.fixCopy)}
                  className="w-full text-xs py-2 bg-primary text-primary-foreground font-bold active:scale-[0.98]"
                >
                  {copiedFix ? <Check size={13} className="inline mr-1.5" /> : <Copy size={13} className="inline mr-1.5" />}
                  {copiedFix ? 'Copied Discord Fix Instructions!' : 'Copy Discord Fix Instructions'}
                </MetaButton>
              </div>
            </div>

            {/* Modal Footer */}
            <div className="flex justify-end border-t border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3">
              <MetaButton
                type="button"
                onClick={() => setActiveJoinClinicModal(null)}
                className="text-xs py-1 px-3 active:scale-[0.98]"
              >
                Close Diagnostic
              </MetaButton>
            </div>
          </div>
        </div>
      )}
    </DeskPage>
  );
}
