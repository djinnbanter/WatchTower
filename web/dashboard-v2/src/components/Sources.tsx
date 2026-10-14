import { useState, useEffect, useMemo } from 'react';
import { useQuery } from '@tanstack/react-query';
import { DeskPage } from './layout/DeskPage';
import { PageHeader } from './PageHero';
import { Plate } from './Plate';
import { MetaButton } from '@/components/ui/desk';
import { Badge } from '@/components/ui/badge';
import { useNav } from '../nav';
import {
  RadioTower,
  Activity,
  Archive,
  Database,
  Layers,
  Settings,
  Shield,
  CheckCircle2,
  Clock,
  Cpu,
  Zap,
  Globe,
  HardDrive,
  ArrowRight,
  Wrench,
  ClipboardList,
  Gauge,
} from 'lucide-react';
import { cn, asRecord, get, num, str, timeAgo } from '@/lib/utils';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import { freshnessTone, pickIso, secondsUntil } from '@/features/sources/freshness';

const HEAD = 'flex h-11 shrink-0 items-center border-b border-[color:var(--wt-line)] px-4 bg-[color:var(--wt-bg3)]';
const FOOT = 'mt-auto flex h-11 shrink-0 items-center border-t border-[color:var(--wt-line)] px-4 bg-[color:var(--wt-bg3)]';

type PollerLayer = 'Ingestion' | 'Analysis' | 'Presentation';
type CountdownMode = 'countdown' | 'idle' | 'waiting' | 'on_request';

interface DeskPoller {
  id: string;
  name: string;
  layer: PollerLayer;
  cadenceLabel: string;
  updatedAt: string | null;
  warnMinutes: number;
  active: boolean | null;
  detail: string;
  countdownSec: number | null;
  countdownMode: CountdownMode;
}

function getPollerIcon(id: string) {
  switch (id) {
    case 'live':
      return <Activity size={16} className="text-primary" />;
    case 'ops-cache':
      return <Database size={16} className="text-emerald-400" />;
    case 'activity':
      return <Activity size={16} className="text-sky-400" />;
    case 'mods':
      return <Wrench size={16} className="text-amber-400" />;
    case 'backups':
      return <Archive size={16} className="text-indigo-400" />;
    case 'modrinth':
      return <Gauge size={16} className="text-teal-400" />;
    case 'issues':
      return <Shield size={16} className="text-rose-400" />;
    case 'support':
      return <ClipboardList size={16} className="text-purple-400" />;
    case 'world':
      return <Globe size={16} className="text-sky-400" />;
    case 'storage':
      return <HardDrive size={16} className="text-amber-400" />;
    case 'spark':
      return <Zap size={16} className="text-purple-400" />;
    default:
      return <RadioTower size={16} className="text-primary" />;
  }
}

function formatCadenceSeconds(sec: number | null | undefined, fallback = 'From server config'): string {
  if (sec == null || !Number.isFinite(sec) || sec <= 0) return fallback;
  if (sec < 60) return `~${Math.round(sec)}s`;
  if (sec % 60 === 0) return `~${sec / 60}m`;
  return `~${Math.round(sec)}s`;
}

function formatNextDue(sec: number | null, mode: CountdownMode): string {
  if (mode === 'idle') return 'Idle';
  if (mode === 'waiting') return 'Waiting';
  if (mode === 'on_request') return 'On request';
  if (sec == null || !Number.isFinite(sec)) return '—';
  if (sec <= 0) return 'Due now';
  if (sec < 60) return `Next in ${sec}s`;
  const m = Math.floor(sec / 60);
  const s = sec % 60;
  if (m < 60) return s ? `Next in ${m}m ${String(s).padStart(2, '0')}s` : `Next in ${m}m`;
  const h = Math.floor(m / 60);
  const rm = m % 60;
  return rm ? `Next in ${h}h ${rm}m` : `Next in ${h}h`;
}

function freshnessStatusLabel(tone: 'ok' | 'warn' | 'danger', connected: boolean): string {
  if (!connected) return 'stale';
  if (tone === 'ok') return 'active';
  if (tone === 'warn') return 'ready';
  return 'paused';
}

function buildDeskPollers(
  ds: Record<string, unknown>,
  meta: Record<string, unknown>,
  settings: Record<string, unknown>,
  ops: Record<string, unknown>,
  nowMs: number,
): DeskPoller[] {
  const modrinthScan = asRecord(ops.modrinth_scan);
  const lastRun = asRecord(modrinthScan.last_run ?? modrinthScan);

  const liveAt = pickIso(ds.live_at);
  const scanAt = pickIso(ds.ops_scan_at, meta.ops_cache_updated_at, ops.updated_at);
  const issuesAt = pickIso(ds.issues_live_at, ops.issues_live_updated_at, scanAt);
  const supportAt = pickIso(ds.support_compose_at, ops.last_support_compose_at);
  const activityAt = pickIso(meta.activity_scanned_at, get(ops, 'activity', 'scanned_at'));
  const modsAt = pickIso(meta.mods_scanned_at, get(ops, 'mods_inventory', 'scanned_at'));
  const backupsAt = pickIso(meta.backups_scanned_at, get(ops, 'backups_live', 'scanned_at'));
  const modrinthAt = pickIso(lastRun.finished_at, modrinthScan.finished_at);

  const liveSec =
    settings.live_sample_interval_seconds != null
      ? num(settings.live_sample_interval_seconds)
      : settings.live_sample_interval_sec != null
        ? num(settings.live_sample_interval_sec)
        : 1;
  const opsPollSec =
    ds.ops_poll_sec != null
      ? num(ds.ops_poll_sec)
      : settings.ops_poll_sec != null
        ? num(settings.ops_poll_sec)
        : 60;
  const opsLogScanSec =
    ds.ops_log_scan_sec != null
      ? num(ds.ops_log_scan_sec)
      : settings.ops_log_scan_sec != null
        ? num(settings.ops_log_scan_sec)
        : 60;
  const backupPollMin = settings.backup_poll_min != null ? num(settings.backup_poll_min) : null;
  const backupPollSec = backupPollMin != null && backupPollMin > 0 ? backupPollMin * 60 : null;

  const opsPollActive = meta.ops_poll_active === true;
  const opsLogScanActive = meta.ops_log_scan_active === true;
  const backupPollActive = meta.backup_poll_active === true;
  const modrinthRunning = modrinthScan.running === true;

  const liveCountdown = secondsUntil(liveAt, liveSec, nowMs);
  const logCountdown = opsLogScanActive
    ? secondsUntil(activityAt ?? scanAt, opsLogScanSec, nowMs)
    : null;
  const opsCountdown = opsPollActive ? secondsUntil(scanAt, opsPollSec, nowMs) : null;
  const backupCountdown =
    backupPollActive && backupPollSec != null ? secondsUntil(backupsAt, backupPollSec, nowMs) : null;

  const modCount = meta.running_mod_count ?? get(ops, 'running_mods', 'count') ?? 0;

  return [
    {
      id: 'live',
      name: 'Live telemetry',
      layer: 'Ingestion',
      cadenceLabel: formatCadenceSeconds(liveSec),
      updatedAt: liveAt,
      warnMinutes: 1,
      active: true,
      detail: `Sample every ${formatCadenceSeconds(liveSec)}`,
      countdownSec: liveCountdown,
      countdownMode: 'countdown',
    },
    {
      id: 'ops-cache',
      name: 'Ops cache',
      layer: 'Analysis',
      cadenceLabel: formatCadenceSeconds(opsPollSec),
      updatedAt: scanAt,
      warnMinutes: 5,
      active: opsPollActive,
      detail: opsPollActive
        ? `Session-gated poll every ${formatCadenceSeconds(opsPollSec)}`
        : 'Session-gated poller idle',
      countdownSec: opsCountdown,
      countdownMode: opsPollActive ? 'countdown' : 'idle',
    },
    {
      id: 'activity',
      name: 'Activity / log scan',
      layer: 'Ingestion',
      cadenceLabel: formatCadenceSeconds(opsLogScanSec),
      updatedAt: activityAt,
      warnMinutes: 5,
      active: opsLogScanActive,
      detail: `Always-on scan every ${formatCadenceSeconds(opsLogScanSec)}`,
      countdownSec: logCountdown,
      countdownMode: opsLogScanActive ? 'countdown' : 'idle',
    },
    {
      id: 'mods',
      name: 'Mod scan',
      layer: 'Analysis',
      cadenceLabel: 'On boot / change',
      updatedAt: modsAt,
      warnMinutes: 30,
      active: null,
      detail: `${modCount} mods indexed`,
      countdownSec: null,
      countdownMode: 'waiting',
    },
    {
      id: 'backups',
      name: 'Backup scan',
      layer: 'Analysis',
      cadenceLabel: backupPollSec ? formatCadenceSeconds(backupPollSec) : 'Watcher',
      updatedAt: backupsAt,
      warnMinutes: 60,
      active: backupPollActive,
      detail: backupPollSec
        ? `Folder poll every ${formatCadenceSeconds(backupPollSec)}`
        : 'Filesystem watcher for backup archives',
      countdownSec: backupCountdown,
      countdownMode: backupPollActive
        ? backupPollSec
          ? 'countdown'
          : 'waiting'
        : 'idle',
    },
    {
      id: 'modrinth',
      name: 'Modrinth lookup',
      layer: 'Analysis',
      cadenceLabel: 'On request',
      updatedAt: modrinthAt,
      warnMinutes: 24 * 60,
      active: modrinthRunning,
      detail: modrinthRunning
        ? `Scan in progress${modrinthScan.stage_label ? ` · ${str(modrinthScan.stage_label)}` : ''}`
        : lastRun.success === false
          ? 'Last scan failed'
          : 'On-demand / after mod changes',
      countdownSec: null,
      countdownMode: modrinthRunning ? 'waiting' : 'on_request',
    },
    {
      id: 'issues',
      name: 'Issues live',
      layer: 'Analysis',
      cadenceLabel: formatCadenceSeconds(opsLogScanSec || opsPollSec),
      updatedAt: issuesAt,
      warnMinutes: 5,
      active: opsLogScanActive || opsPollActive,
      detail: 'Continuous issue evaluation from ops scans',
      countdownSec: logCountdown ?? opsCountdown,
      countdownMode:
        opsLogScanActive || opsPollActive
          ? (logCountdown ?? opsCountdown) != null
            ? 'countdown'
            : 'waiting'
          : 'idle',
    },
    {
      id: 'support',
      name: 'Support compose',
      layer: 'Presentation',
      cadenceLabel: 'On request',
      updatedAt: supportAt,
      warnMinutes: 24 * 60,
      active: null,
      detail: 'Packaged when you build a support zip',
      countdownSec: null,
      countdownMode: 'on_request',
    },
  ];
}

export function Sources() {
  const { setPage } = useNav();
  const [nowMs, setNowMs] = useState(() => Date.now());
  const [selectedLayer, setSelectedLayer] = useState<PollerLayer | 'ALL'>('ALL');

  useEffect(() => {
    const timer = setInterval(() => setNowMs(Date.now()), 1000);
    return () => clearInterval(timer);
  }, []);

  const dsQ = useQuery({
    queryKey: keys.dataSources,
    queryFn: api.dataSources,
    refetchInterval: 10_000,
    retry: false,
  });
  const metaQ = useQuery({
    queryKey: keys.overviewMeta,
    queryFn: api.overviewMeta,
    refetchInterval: 10_000,
    retry: false,
  });
  const settingsQ = useQuery({
    queryKey: keys.settings,
    queryFn: api.settings,
    retry: false,
  });
  const opsQ = useQuery({
    queryKey: keys.opsCache,
    queryFn: api.opsCache,
    refetchInterval: 10_000,
    retry: false,
  });

  const pollers = useMemo(() => {
    if (!dsQ.data && !metaQ.data && !opsQ.data) return [];
    const ds = asRecord(dsQ.data);
    const meta = asRecord(metaQ.data);
    const settings = asRecord(settingsQ.data ?? {});
    const ops = asRecord(opsQ.data);
    return buildDeskPollers(ds, meta, settings, ops, nowMs);
  }, [dsQ.data, metaQ.data, settingsQ.data, opsQ.data, nowMs]);

  const filteredPollers = useMemo(() => {
    if (selectedLayer === 'ALL') return pollers;
    return pollers.filter((p) => p.layer === selectedLayer);
  }, [pollers, selectedLayer]);

  const activeCount = pollers.filter((p) => p.active === true).length;
  const schedulableCount = pollers.filter((p) => p.active != null).length;
  const freshCount = pollers.filter(
    (p) => p.updatedAt && freshnessTone(p.updatedAt, p.warnMinutes) === 'ok',
  ).length;
  const freshnessPct =
    pollers.length > 0 ? Math.round((freshCount / pollers.length) * 100) : null;

  const scanAt = useMemo(() => {
    const ds = asRecord(dsQ.data);
    const meta = asRecord(metaQ.data);
    const ops = asRecord(opsQ.data);
    return pickIso(ds.ops_scan_at, meta.ops_cache_updated_at, ops.updated_at);
  }, [dsQ.data, metaQ.data, opsQ.data]);

  const liveAt = useMemo(() => pickIso(asRecord(dsQ.data).live_at), [dsQ.data]);

  const loadError = dsQ.isError && metaQ.isError;
  const queriesReady = !dsQ.isLoading && !metaQ.isLoading && !opsQ.isLoading;
  const isEmpty = !loadError && queriesReady && pollers.length === 0;

  if (loadError) {
    return (
      <DeskPage>
        <PageHeader
          group="Ops"
          title="Telemetry Sources & Collectors"
          sub="Real-time status of WatchTower background collectors, cadence schedules, and persistent ops cache pipelines."
        />
        <Plate className="p-6 font-mono text-sm text-foreground">Could not load sources</Plate>
      </DeskPage>
    );
  }

  return (
    <DeskPage>
      <PageHeader
        group="Ops"
        title="Telemetry Sources & Collectors"
        sub="Real-time status of WatchTower background collectors, cadence schedules, and persistent ops cache pipelines."
        aside={
          <div className="text-right">
            <p className="font-mono text-xs text-foreground m-0">
              Collector Engine ·{' '}
              <span className="font-bold text-emerald-400">
                {schedulableCount > 0 ? `${activeCount} of ${schedulableCount} active` : '—'}
              </span>
            </p>
            <p className="font-sans text-[0.7rem] text-muted-foreground m-0 mt-0.5">
              Java 21 Virtual Threads · Zero main-thread stall
            </p>
          </div>
        }
      />

      <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3.5">
        <Plate className="bg-[color:var(--wt-bg1)] p-4 border border-[color:var(--wt-line)] flex items-center justify-between">
          <div className="space-y-1">
            <span className="text-[0.68rem] font-mono uppercase font-bold text-muted-foreground tracking-wider block">
              Active Collectors
            </span>
            <p className="text-2xl font-mono font-black text-emerald-400 m-0 tabular-nums">
              {schedulableCount > 0 ? (
                <>
                  {activeCount} / {schedulableCount}{' '}
                  <span className="text-xs font-sans font-normal text-muted-foreground">online</span>
                </>
              ) : (
                '—'
              )}
            </p>
            <span className="text-[0.72rem] font-sans text-muted-foreground block">
              {pollers.length > 0 ? `${pollers.length} background jobs tracked` : 'No collectors yet'}
            </span>
          </div>
          <RadioTower size={22} className="text-emerald-400/70 shrink-0" />
        </Plate>

        <Plate className="bg-[color:var(--wt-bg1)] p-4 border border-[color:var(--wt-line)] flex items-center justify-between">
          <div className="space-y-1">
            <span className="text-[0.68rem] font-mono uppercase font-bold text-muted-foreground tracking-wider block">
              Pipeline Freshness
            </span>
            <p className="text-2xl font-mono font-black text-foreground m-0 tabular-nums">
              {freshnessPct != null ? (
                <>
                  {freshnessPct}%{' '}
                  <span className="text-xs font-sans font-normal text-muted-foreground">fresh</span>
                </>
              ) : (
                '—'
              )}
            </p>
            <span className="text-[0.72rem] font-sans text-muted-foreground block">
              Based on last successful poll timestamps
            </span>
          </div>
          <CheckCircle2 size={22} className="text-emerald-400/70 shrink-0" />
        </Plate>

        <Plate className="bg-[color:var(--wt-bg1)] p-4 border border-[color:var(--wt-line)] flex items-center justify-between">
          <div className="space-y-1">
            <span className="text-[0.68rem] font-mono uppercase font-bold text-muted-foreground tracking-wider block">
              Main-Thread Overhead
            </span>
            <p className="text-2xl font-mono font-black text-primary m-0 tabular-nums">—</p>
            <span className="text-[0.72rem] font-sans text-muted-foreground block">
              Not reported by telemetry APIs
            </span>
          </div>
          <Cpu size={22} className="text-primary/70 shrink-0" />
        </Plate>

        <Plate className="bg-[color:var(--wt-bg1)] p-4 border border-[color:var(--wt-line)] flex items-center justify-between">
          <div className="space-y-1">
            <span className="text-[0.68rem] font-mono uppercase font-bold text-muted-foreground tracking-wider block">
              Ops Cache Storage
            </span>
            <p className="text-2xl font-mono font-black text-sky-400 m-0 tabular-nums">
              {scanAt ? timeAgo(scanAt) : '—'}
            </p>
            <span className="text-[0.72rem] font-sans text-muted-foreground block truncate max-w-[180px]">
              server/watchtower/ops-cache.json
            </span>
          </div>
          <Database size={22} className="text-sky-400/70 shrink-0" />
        </Plate>
      </div>

      <Plate className="overflow-hidden bg-[color:var(--wt-bg1)] flex flex-col border border-[color:var(--wt-line)]">
        <div className={`${HEAD} justify-between text-xs font-mono`}>
          <div className="flex items-center gap-2">
            <Layers size={13} className="text-primary" />
            <span className="font-bold uppercase tracking-wider text-foreground">
              3-Layer Telemetry Architecture
            </span>
          </div>
          <span className="font-sans text-xs text-muted-foreground">
            Zero-overhead Minecraft server telemetry pipeline
          </span>
        </div>

        <div className="p-4 grid grid-cols-1 lg:grid-cols-11 gap-3 items-stretch">
          <div className="lg:col-span-3 p-4 bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)] flex flex-col justify-between space-y-2">
            <div className="space-y-1.5">
              <div className="flex items-center justify-between">
                <span className="font-mono text-[0.65rem] uppercase font-bold text-primary">1. Ingestion Layer</span>
                <span className="font-mono text-[0.62rem] text-primary/80 bg-primary/10 px-1.5 py-0.5 border border-primary/20">
                  Game Hooks
                </span>
              </div>
              <h3 className="font-mono text-xs font-bold text-foreground m-0">Game Event Observers</h3>
              <p className="font-sans text-xs text-muted-foreground leading-relaxed m-0">
                Low-overhead tick listeners (<code className="text-foreground text-[0.7rem]">ServerTickEvent</code>), crash watchers, and memory MXBeans.
              </p>
            </div>
            <div className="pt-2 text-[0.68rem] font-mono text-muted-foreground flex items-center justify-between border-t border-[color:var(--wt-line)]">
              <span>
                Live: <strong className="text-foreground">{liveAt ? timeAgo(liveAt) : '—'}</strong>
              </span>
              <span>Thread: <strong className="text-foreground">ServerThread</strong></span>
            </div>
          </div>

          <div className="hidden lg:flex lg:col-span-1 items-center justify-center text-muted-foreground">
            <ArrowRight size={18} className="text-primary/60" />
          </div>

          <div className="lg:col-span-3 p-4 bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)] flex flex-col justify-between space-y-2">
            <div className="space-y-1.5">
              <div className="flex items-center justify-between">
                <span className="font-mono text-[0.65rem] uppercase font-bold text-sky-400">2. Analysis Layer</span>
                <span className="font-mono text-[0.62rem] text-sky-400 bg-sky-500/10 px-1.5 py-0.5 border border-sky-500/20">
                  Async
                </span>
              </div>
              <h3 className="font-mono text-xs font-bold text-foreground m-0">Async Pattern Detectors</h3>
              <p className="font-sans text-xs text-muted-foreground leading-relaxed m-0">
                Lag heuristic engine, recursive storage treemap sizing, Modrinth hash lookups, and reboot readiness state calculation.
              </p>
            </div>
            <div className="pt-2 text-[0.68rem] font-mono text-muted-foreground flex items-center justify-between border-t border-[color:var(--wt-line)]">
              <span>
                Scan: <strong className="text-foreground">{scanAt ? timeAgo(scanAt) : '—'}</strong>
              </span>
              <span>Thread: <strong className="text-foreground">Virtual Threads</strong></span>
            </div>
          </div>

          <div className="hidden lg:flex lg:col-span-1 items-center justify-center text-muted-foreground">
            <ArrowRight size={18} className="text-sky-400/60" />
          </div>

          <div className="lg:col-span-3 p-4 bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)] flex flex-col justify-between space-y-2">
            <div className="space-y-1.5">
              <div className="flex items-center justify-between">
                <span className="font-mono text-[0.65rem] uppercase font-bold text-emerald-400">3. Storage & Presentation</span>
                <span className="font-mono text-[0.62rem] text-emerald-400 bg-emerald-500/10 px-1.5 py-0.5 border border-emerald-500/20">
                  Local-First
                </span>
              </div>
              <h3 className="font-mono text-xs font-bold text-foreground m-0">Ops Cache & Web Desk</h3>
              <p className="font-sans text-xs text-muted-foreground leading-relaxed m-0">
                Compacted state in <code className="text-foreground text-[0.7rem]">ops-cache.json</code> and embedded React Dashboard on port 8787.
              </p>
            </div>
            <div className="pt-2 text-[0.68rem] font-mono text-muted-foreground flex items-center justify-between border-t border-[color:var(--wt-line)]">
              <span>
                Cache: <strong className="text-foreground">{scanAt ? timeAgo(scanAt) : '—'}</strong>
              </span>
              <span>Port: <strong className="text-foreground">8787</strong></span>
            </div>
          </div>
        </div>
      </Plate>

      <Plate className="overflow-hidden bg-[color:var(--wt-bg1)] flex flex-col border border-[color:var(--wt-line)]">
        <div className="border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)] p-3 px-4 flex flex-col sm:flex-row sm:items-center justify-between gap-3">
          <div className="flex items-center gap-2">
            <RadioTower size={14} className="text-primary" />
            <span className="font-mono text-xs uppercase font-bold text-foreground">
              Background Collectors & Poller Cadences ({filteredPollers.length})
            </span>
          </div>

          <div className="flex items-center border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-0.5 font-mono text-xs">
            {(
              [
                { id: 'ALL', label: 'All Layers' },
                { id: 'Ingestion', label: 'Ingestion' },
                { id: 'Analysis', label: 'Analysis' },
                { id: 'Presentation', label: 'Presentation' },
              ] as { id: PollerLayer | 'ALL'; label: string }[]
            ).map((tab) => (
              <button
                key={tab.id}
                type="button"
                onClick={() => setSelectedLayer(tab.id)}
                className={cn(
                  'px-2.5 py-1 transition-colors cursor-pointer active:scale-[0.98]',
                  selectedLayer === tab.id
                    ? 'bg-primary/20 text-primary font-bold'
                    : 'text-muted-foreground hover:text-foreground',
                )}
              >
                {tab.label}
              </button>
            ))}
          </div>
        </div>

        {isEmpty ? (
          <div className="p-6 font-mono text-sm text-muted-foreground">No telemetry sources connected yet.</div>
        ) : (
          <div className="p-4 grid grid-cols-1 md:grid-cols-2 gap-3.5 font-mono text-xs">
            {filteredPollers.map((poller) => {
              const tone = freshnessTone(poller.updatedAt, poller.warnMinutes);
              const connected = !!poller.updatedAt;
              const statusLabel = freshnessStatusLabel(tone, connected);
              const lastSuccess = poller.updatedAt ? timeAgo(poller.updatedAt) : '—';
              const nextDue = formatNextDue(poller.countdownSec, poller.countdownMode);

              return (
                <div
                  key={poller.id}
                  className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-4 flex flex-col justify-between space-y-3 hover:border-primary/40 transition-colors"
                >
                  <div className="space-y-1.5">
                    <div className="flex items-center justify-between gap-2">
                      <div className="flex items-center gap-2.5 min-w-0">
                        <div className="h-8 w-8 shrink-0 bg-[color:var(--wt-bg1)] border border-[color:var(--wt-line)] flex items-center justify-center">
                          {getPollerIcon(poller.id)}
                        </div>

                        <div className="min-w-0">
                          <span className="font-mono font-bold text-xs text-foreground block truncate">
                            {poller.name}
                          </span>
                          <div className="flex items-center gap-2 text-[0.68rem] text-muted-foreground">
                            <span>
                              Layer: <strong className="text-foreground">{poller.layer}</strong>
                            </span>
                            <span>·</span>
                            <span>
                              Cadence: <strong className="text-foreground">{poller.cadenceLabel}</strong>
                            </span>
                          </div>
                        </div>
                      </div>

                      <Badge
                        variant="outline"
                        className={cn(
                          'text-[0.62rem] uppercase font-bold font-mono rounded-none px-1.5 py-0',
                          tone === 'ok'
                            ? 'border-emerald-500/40 text-emerald-400 bg-emerald-500/10'
                            : tone === 'warn'
                              ? 'border-amber-500/40 text-amber-400 bg-amber-500/10'
                              : 'border-rose-500/40 text-rose-400 bg-rose-500/10',
                        )}
                      >
                        {statusLabel}
                      </Badge>
                    </div>

                    <p className="font-sans text-xs text-muted-foreground leading-relaxed m-0 pt-1">
                      {poller.detail}
                    </p>
                  </div>

                  <div className="pt-2 border-t border-[color:var(--wt-line)] space-y-2">
                    <div className="flex items-center justify-between text-[0.7rem]">
                      <div className="flex items-center gap-1.5 text-muted-foreground">
                        <Clock size={11} className="text-primary" />
                        <span>
                          Last success: <strong className="text-foreground">{lastSuccess}</strong>
                        </span>
                      </div>

                      <div className="flex items-center gap-1.5">
                        <span
                          className={cn(
                            'font-semibold',
                            poller.countdownMode === 'countdown' && (poller.countdownSec ?? 1) <= 0
                              ? 'text-amber-400'
                              : 'text-emerald-400',
                          )}
                        >
                          {nextDue}
                        </span>
                      </div>
                    </div>

                    <div className="flex items-center justify-end gap-2 pt-1">
                      <MetaButton
                        type="button"
                        onClick={() => setPage('settings')}
                        className="py-1 px-2 text-[0.68rem] text-muted-foreground hover:text-foreground active:scale-[0.98] transition-transform"
                        title="Configure collector cadence in Settings"
                      >
                        <Settings size={10} className="mr-1 inline" />
                        Cadence
                      </MetaButton>
                    </div>
                  </div>
                </div>
              );
            })}
          </div>
        )}

        <div className={`${FOOT} justify-between text-xs font-mono text-muted-foreground`}>
          <span>
            Telemetry Engine Status:{' '}
            <strong className="text-emerald-400">
              {schedulableCount > 0 ? `${activeCount} pollers active` : '—'}
            </strong>
          </span>
          <div className="flex items-center gap-4">
            <span>
              Jobs tracked: <strong className="text-foreground">{pollers.length}</strong>
            </span>
            <span className="text-muted-foreground">WatchTower Ingestion & Telemetry Bus</span>
          </div>
        </div>
      </Plate>
    </DeskPage>
  );
}
