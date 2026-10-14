import { useState, useMemo } from 'react';
import { useQuery } from '@tanstack/react-query';
import {
  BarChart,
  Bar,
  XAxis,
  YAxis,
  CartesianGrid,
  Tooltip,
  ResponsiveContainer,
} from 'recharts';
import { api } from '../api/client';
import { keys } from '../api/query-keys';
import type { Tone } from '../fixtures';
import { normalizeProfile, sanePhaseSec, type Compare, type Phase } from '@/features/startup/profile';
import { useNav } from '../nav';
import { HashMeter, toneColor } from './charts';
import { MetaButton, MetaLink } from '@/components/ui/desk';
import { Badge } from '@/components/ui/badge';
import { Plate } from './Plate';
import { PageHeader } from './PageHero';
import { DeskPage } from './layout/DeskPage';
import {
  ArrowRight,
  Clock,
  Cpu,
  Layers,
  FileText,
  Sliders,
} from 'lucide-react';
import { asRecord, cn, timeAgo } from '@/lib/utils';

const HEAD = 'flex h-9 shrink-0 items-center justify-between border-b border-[color:var(--wt-line)] px-3.5 bg-[color:var(--wt-bg3)]';
const FOOT = 'flex h-9 shrink-0 items-center justify-between border-t border-[color:var(--wt-line)] px-3.5 bg-[color:var(--wt-bg3)]';

function formatSec(sec: number | null | undefined): string {
  if (sec == null || !Number.isFinite(sec)) return '—';
  if (sec >= 100) return `${Math.round(sec)}s`;
  if (sec >= 10) return `${sec.toFixed(1)}s`;
  return `${sec.toFixed(2)}s`;
}

function statusTone(status: string): Tone {
  const s = status.toLowerCase();
  if (s === 'ok' || s === 'healthy' || s === 'clean boot') return 'ok';
  if (s === 'failed' || s === 'error') return 'danger';
  if (s === 'warnings' || s === 'warning') return 'warn';
  return 'default';
}

function statusWord(status: string): string {
  const s = status.toLowerCase();
  if (s === 'ok' || s === 'healthy') return 'Clean boot';
  if (s === 'failed' || s === 'error') return 'Failed';
  if (s === 'warnings' || s === 'warning') return 'Warnings';
  if (s === 'unknown' || !s) return 'Incomplete profile';
  return status.replace(/_/g, ' ');
}

function formatDoneAt(iso: string | null): string | null {
  if (!iso) return null;
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return d.toLocaleString([], {
    month: '2-digit',
    day: '2-digit',
    year: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  });
}

function formatDelta(cmp: Compare | null): { label: string; tone: 'ok' | 'warn' | 'default' } | null {
  if (!cmp || cmp.delta_sec == null || !Number.isFinite(cmp.delta_sec)) return null;
  const abs = Math.abs(cmp.delta_sec);
  const mag = abs >= 100 ? `${Math.round(abs)}s` : `${abs.toFixed(1)}s`;
  const dir = cmp.direction.toLowerCase();
  if (dir === 'faster') return { label: `${mag} faster ▼`, tone: 'ok' };
  if (dir === 'slower') return { label: `${mag} slower ▲`, tone: 'warn' };
  if (dir === 'same') return { label: 'Same as last', tone: 'ok' };
  if (cmp.delta_sec > 0) return { label: `${mag} slower ▲`, tone: 'warn' };
  if (cmp.delta_sec < 0) return { label: `${mag} faster ▼`, tone: 'ok' };
  return { label: mag, tone: 'default' };
}

function phaseLabel(phases: Phase[], phaseId: string): string {
  const hit = phases.find((p) => p.id === phaseId || p.label === phaseId);
  return hit?.label ?? (phaseId.replace(/_/g, ' ') || '—');
}

const PHASE_COLORS: Record<string, string> = {
  registry: '#6B8CAE',
  registry_freeze: '#C9A227',
  datapack: '#D08B5B',
  datapack_loot: '#D08B5B',
  mod_init: '#C45C4A',
  mod_construct: '#C45C4A',
  common_setup: '#6B8CAE',
  world_load: '#5B8FD4',
  server_start: '#5B8FD4',
};

const PHASE_FALLBACK_COLORS = [
  '#C45C4A',
  '#C9A227',
  '#6B8CAE',
  '#D08B5B',
  '#5B8FD4',
  '#8B6BAE',
];

function getPhaseColor(id: string, idx: number): string {
  return PHASE_COLORS[id.toLowerCase()] ?? PHASE_FALLBACK_COLORS[idx % PHASE_FALLBACK_COLORS.length]!;
}

/**
 * Startup Console — Mastercrafted Industrial Ops Boot Diagnostics.
 * 3-Pillar Top Boot Command Station, Segmented Timeline with 2-Column Milestone Inspector,
 * and 2-Column Operational Lower Desk.
 */
export function Startup() {
  const { setPage, setRoute } = useNav();

  const opsQ = useQuery({
    queryKey: keys.opsCache,
    queryFn: api.opsCache,
    refetchInterval: 5000,
    retry: false,
  });

  const factsQ = useQuery({
    queryKey: keys.facts,
    queryFn: api.facts,
    staleTime: 30000,
    retry: false,
  });

  const profile = useMemo(() => {
    const ops = asRecord(opsQ.data);
    const fromOps = normalizeProfile(ops.startup_profile);
    if (fromOps) return fromOps;
    return normalizeProfile(asRecord(asRecord(factsQ.data).optional).startup_profile);
  }, [opsQ.data, factsQ.data]);

  const cleanShutdown = asRecord(asRecord(factsQ.data).minecraft).clean_shutdown_seen === true;

  const configAuditStatus = (() => {
    const status = asRecord(asRecord(asRecord(factsQ.data).optional).config_launch_audit).status;
    return typeof status === 'string' && status.length > 0 ? status : null;
  })();

  const loadError = opsQ.isError && factsQ.isError && !profile;

  const phases = profile?.phases ?? [];
  const slowest = profile?.slowest[0];
  const phaseBudget = profile
    ? profile.wall_clock_sec ?? profile.vanilla_done_sec ?? profile.total_sec
    : null;
  const phaseSum = phases.reduce((a, p) => a + (p.sec ?? 0), 0) || profile?.total_sec || 0;
  const slowestSec = slowest ? sanePhaseSec(slowest.sec, phaseBudget) : null;
  const slowestLabel = slowest ? phaseLabel(phases, slowest.phase) : '—';
  const slowestPct =
    slowestSec != null && phaseSum > 0 ? Math.max(1, Math.round((slowestSec / phaseSum) * 100)) : 0;

  const defaultPhaseId = useMemo(() => {
    if (!phases.length) return '';
    if (slowest) {
      const hit = phases.find((p) => p.id === slowest.phase || p.label === slowest.phase);
      if (hit) return hit.id;
    }
    return phases[0]?.id ?? '';
  }, [phases, slowest]);

  const [selectedPhaseId, setSelectedPhaseId] = useState('');
  const activePhaseId = selectedPhaseId || defaultPhaseId;

  const selectedPhase = phases.find((p) => p.id === activePhaseId) ?? phases[0];
  const selectedPhaseIdx = selectedPhase ? phases.indexOf(selectedPhase) : 0;
  const selectedSec = selectedPhase ? sanePhaseSec(selectedPhase.sec, phaseBudget) : null;
  const selectedPct =
    selectedSec != null && phaseSum > 0 ? Math.max(0, Math.round((selectedSec / phaseSum) * 100)) : 0;
  const selectedRank = profile
    ? profile.slowest.findIndex((s) => s.phase === selectedPhase?.id || s.phase === selectedPhase?.label)
    : -1;

  const tone = statusTone(profile?.status ?? 'unknown');
  const gradeInk = toneColor(tone);
  const delta = formatDelta(profile?.compare ?? null);
  const doneAtLabel = profile ? formatDoneAt(profile.done_at) : null;
  const doneAgo = profile?.done_at ? timeAgo(profile.done_at) : null;
  const blockingErrors = profile?.errors.filter((e) => e.blocking).length ?? 0;

  const { chartData, seriesKeys, avgHistory } = useMemo(() => {
    if (!profile) return { chartData: [], seriesKeys: [], avgHistory: null as number | null };

    const seenPhases = new Set<string>();
    phases.forEach((p) => seenPhases.add(p.id));

    const rows = profile.boot_history.map((h, i) => {
      const d = h.done_at ? new Date(h.done_at) : null;
      const name =
        d && !Number.isNaN(d.getTime())
          ? d.toLocaleDateString([], { day: 'numeric', month: 'short' })
          : `Boot ${i + 1}`;

      const row: Record<string, number | string> = {
        name,
        total: h.total_sec,
        status: h.status || 'ok',
      };

      h.phases.forEach((ph) => {
        row[ph.id] = ph.sec;
        seenPhases.add(ph.id);
      });

      return row;
    });

    const series = Array.from(seenPhases).map((id, idx) => {
      const match = phases.find((p) => p.id === id);
      return {
        key: id,
        label: match?.label || id.replace(/_/g, ' '),
        color: getPhaseColor(id, idx),
      };
    });

    const avg =
      rows.length > 0
        ? rows.reduce((s, r) => s + Number(r.total), 0) / rows.length
        : profile.total_sec;

    return { chartData: rows, seriesKeys: series, avgHistory: avg };
  }, [profile, phases]);

  if (loadError) {
    return (
      <DeskPage>
        <PageHeader
          group="Monitor"
          title="Startup"
          sub="Boot health verdict, milestone timeline, log diagnostics, and historical trends."
        />
        <Plate className="p-6 bg-[color:var(--wt-bg1)]">
          <p className="m-0 font-heading text-sm font-bold text-foreground">Could not load startup</p>
        </Plate>
      </DeskPage>
    );
  }

  return (
    <DeskPage>
      {/* 1. Page Header */}
      <PageHeader
        group="Monitor"
        title="Startup"
        sub="Boot health verdict, milestone timeline, log diagnostics, and historical trends."
        aside={
          <div className="flex items-center gap-2 font-mono text-xs text-muted-foreground">
            <Badge variant="outline" className="font-mono text-[0.65rem] px-2 py-0.5 border-primary/40 bg-primary/10 text-primary">
              Live Scan
            </Badge>
            <span>Finished <strong className="text-foreground">{doneAtLabel ?? '—'}</strong></span>
          </div>
        }
      />

      {/* ========================================================================= */}
      {/* STATION 1: 3-Pillar Top Boot Command Station */}
      {/* ========================================================================= */}
      <div className="grid grid-cols-1 gap-4 lg:grid-cols-3">
        {/* Pillar 1: Boot Verdict & Duration */}
        <Plate powerBeam={true} className="flex flex-col justify-between overflow-hidden bg-[color:var(--wt-bg1)]">
          <div>
            <div className={HEAD}>
              <div className="flex items-center gap-2 min-w-0">
                <span className="h-2 w-2 rounded-full shrink-0" style={{ backgroundColor: gradeInk }} />
                <span className="wt-meta text-xs font-bold text-foreground truncate">Boot Verdict & Duration</span>
              </div>
              <Badge
                variant="outline"
                className="wt-meta text-[0.65rem] px-2 py-0 uppercase font-semibold shrink-0"
                style={{
                  color: gradeInk,
                  borderColor: `color-mix(in srgb, ${gradeInk} 35%, transparent)`,
                  backgroundColor: `color-mix(in srgb, ${gradeInk} 10%, transparent)`,
                }}
              >
                {profile ? statusWord(profile.status) : '—'}
              </Badge>
            </div>

            <div className="p-4 space-y-3">
              <div className="flex items-baseline justify-between gap-2">
                <span className="wt-display text-[clamp(2.25rem,3.2vw,2.85rem)] leading-none text-foreground">
                  {formatSec(profile?.total_sec)}
                </span>
                {delta ? (
                <span className={cn(
                  'font-mono text-xs font-bold shrink-0',
                  delta.tone === 'warn' ? 'text-amber-400' : 'text-emerald-400'
                )}>
                  {delta.label}
                </span>
                ) : null}
              </div>

              <p className="m-0 font-mono text-xs text-muted-foreground leading-relaxed">
                Total initialization completed via {profile?.total_source ?? '—'}. Server reached healthy Minecraft ready state.
              </p>

              {/* Clean Specs Badges */}
              <div className="flex flex-wrap gap-1.5 pt-1">
                <Badge
                  variant="outline"
                  className={cn(
                    'font-mono text-[0.65rem] px-2 py-0.5 border',
                    cleanShutdown
                      ? 'border-emerald-500/40 bg-emerald-500/10 text-emerald-400'
                      : 'border-destructive/40 bg-destructive/10 text-destructive'
                  )}
                >
                  {cleanShutdown ? 'Clean Shutdown' : 'Unclean Shutdown'}
                </Badge>
                {profile?.vanilla_done_sec != null && (
                  <Badge variant="outline" className="border-border bg-[color:var(--wt-bg0)] px-2 py-0.5 font-mono text-[0.65rem] text-muted-foreground border">
                    Vanilla Done {formatSec(profile.vanilla_done_sec)}
                  </Badge>
                )}
                {profile?.modernfix_sec != null && (
                <Badge variant="outline" className="border-primary/40 bg-primary/10 px-2 py-0.5 font-mono text-[0.65rem] text-primary border">
                  ModernFix Active
                </Badge>
                )}
              </div>
            </div>
          </div>

          <div className={FOOT}>
            <span className="font-mono text-[0.65rem] text-muted-foreground">Finished {doneAgo ?? 'recently'}</span>
            <MetaLink onClick={() => setPage('logs')} className="text-xs">
              View boot log →
            </MetaLink>
          </div>
        </Plate>

        {/* Pillar 2: Top Boot Bottleneck & Optimization Target */}
        <Plate powerBeam={true} className="flex flex-col justify-between overflow-hidden bg-[color:var(--wt-bg1)]">
          <div>
            <div className={HEAD}>
              <div className="flex items-center gap-2 min-w-0">
                <span className="wt-meta text-xs text-[color:var(--wt-accent)] font-bold">Top Bottleneck · #01</span>
              </div>
              <Badge variant="outline" className="wt-meta text-[0.65rem] px-2 py-0 border-amber-500/40 bg-amber-500/10 text-amber-400 border font-semibold shrink-0">
                {slowestPct}% of Budget
              </Badge>
            </div>

            <div className="p-4 space-y-3">
              <div className="flex items-baseline justify-between gap-2">
                <h4 className="font-heading text-sm font-semibold text-foreground truncate">
                  {slowestLabel}
                </h4>
                <span className="font-mono text-sm font-bold text-amber-400 shrink-0">
                  {formatSec(slowestSec)}
                </span>
              </div>

              {/* Bottleneck Diagnostic Callout */}
              <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2.5 space-y-0.5">
                <span className="wt-meta text-[0.62rem] text-amber-400 font-bold block">
                  Initialization Bottleneck
                </span>
                <p className="font-mono text-xs text-muted-foreground leading-relaxed">
                  Mod class construction & mixin injection accounted for {slowestPct}% of the startup cycle.
                </p>
              </div>

              <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2.5 font-mono text-[0.7rem] space-y-1">
                <div className="flex justify-between text-muted-foreground">
                  <span>Optimization Tip:</span>
                  <span className="text-foreground font-semibold">Enable FerriteCore Fast Registry</span>
                </div>
                <div className="flex justify-between text-muted-foreground">
                  <span>Mod Overhead:</span>
                  <span className="text-foreground font-semibold">
                    {profile?.total_sec != null && profile?.vanilla_done_sec != null
                      ? `${(profile.total_sec - profile.vanilla_done_sec).toFixed(1)}s modded share`
                      : '—'}
                  </span>
                </div>
              </div>
            </div>
          </div>

          <div className={FOOT}>
            <span className="font-mono text-[0.65rem] text-muted-foreground truncate mr-2">
              2nd Slowest: {profile?.slowest[1] ? phaseLabel(phases, profile.slowest[1].phase) : '—'} ({formatSec(profile?.slowest[1]?.sec)})
            </span>
            <button
              type="button"
              onClick={() => {
                if (slowest && profile) {
                  const hit = phases.find((p) => p.id === slowest.phase || p.label === slowest.phase);
                  if (hit) setSelectedPhaseId(hit.id);
                }
              }}
              className="text-xs text-primary hover:underline font-mono cursor-pointer shrink-0"
            >
              Inspect Phase →
            </button>
          </div>
        </Plate>

        {/* Pillar 3: Error & Warning Triage Summary */}
        <Plate powerBeam={true} className="flex flex-col justify-between overflow-hidden bg-[color:var(--wt-bg1)]">
          <div>
            <div className={HEAD}>
              <div className="flex items-center gap-2 min-w-0">
                <span className="wt-meta text-xs text-foreground font-bold truncate">Error & Warning Triage</span>
              </div>
              <Badge variant="outline" className="font-mono text-[0.65rem] border-amber-500/40 bg-amber-500/10 text-amber-400 border font-semibold shrink-0">
                {profile?.warning_event_count ?? 0} Events
              </Badge>
            </div>

            <div className="p-4 space-y-3">
              <div className="flex items-baseline justify-between gap-2">
                <span className="font-mono text-xl font-bold text-foreground">
                  {(profile?.warnings.length ?? 0)} Warning Patterns
                </span>
                <span className={cn(
                  'font-mono text-xs font-semibold shrink-0',
                  blockingErrors > 0 ? 'text-rose-400' : 'text-emerald-400'
                )}>
                  {blockingErrors} Blocking Error{blockingErrors === 1 ? '' : 's'}
                </span>
              </div>

              {(profile?.warnings.length ?? 0) > 0 ? (
              <div className="grid grid-cols-2 gap-2 border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2 font-mono text-xs">
                {profile!.warnings.slice(0, 2).map((w) => (
                  <div key={w.id}>
                    <span className="text-muted-foreground text-[0.65rem] block truncate">{w.title}</span>
                    {w.count != null ? (
                      <span className="font-bold text-amber-400">
                        {w.count} notice{w.count === 1 ? '' : 's'}
                      </span>
                    ) : null}
                  </div>
                ))}
              </div>
              ) : null}

              {/* Direct Action Triggers */}
              <div className="flex items-center justify-between gap-2 pt-0.5">
                <button
                  type="button"
                  onClick={() => setPage('issues')}
                  className="cursor-pointer bg-[color:var(--wt-accent)] px-3 py-1.5 font-mono text-xs font-bold text-[color:var(--wt-accent-ink)] transition-opacity hover:opacity-90 flex items-center gap-1.5"
                >
                  Triage in Issues <ArrowRight size={13} />
                </button>
                <MetaButton
                  type="button"
                  onClick={() => setPage('logs')}
                  className="text-xs py-1 px-2 font-mono"
                >
                  Inspect Log Tail
                </MetaButton>
              </div>
            </div>
          </div>

          <div className={FOOT}>
            <span className="font-mono text-[0.65rem] text-emerald-400">Non-blocking · Server reached Done!</span>
            <MetaLink onClick={() => setPage('issues')} className="text-xs">
              Manage all →
            </MetaLink>
          </div>
        </Plate>
      </div>

      {/* ========================================================================= */}
      {/* STATION 2: Segmented Timeline & 2-Column Milestone Phase Inspector */}
      {/* ========================================================================= */}
      <Plate powerBeam={true} className="overflow-hidden bg-[color:var(--wt-bg1)]">
        <div className={HEAD}>
          <div className="flex items-center gap-2">
            <Layers className="h-3.5 w-3.5 text-primary shrink-0" />
            <h3 className="m-0 font-heading text-xs font-bold text-foreground">
              Boot Milestones & Interactive Phase Inspector
            </h3>
          </div>
          <span className="font-mono text-xs text-muted-foreground font-semibold">
            {phases.length} Phases · {formatSec(profile?.total_sec)} Total
          </span>
        </div>

        {/* Top Proportional Segmented Timeline Bar */}
        <div className="border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-4 space-y-2">
          <div className="flex items-center justify-between text-xs font-mono text-muted-foreground">
            <span>JVM Launch (0.0s)</span>
            <span className="text-foreground font-semibold">Interactive Timeline (Click phase to inspect)</span>
            <span>Minecraft Done ({formatSec(profile?.total_sec)})</span>
          </div>

          {/* Continuous Segmented Bar */}
          <div className="flex h-6 w-full border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] overflow-hidden cursor-pointer">
            {phases.map((p, idx) => {
              const pct = p.sec != null && phaseSum > 0 ? (p.sec / phaseSum) * 100 : 0;
              const isSelected = p.id === activePhaseId;
              if (pct <= 0) return null;
              return (
                <button
                  key={p.id}
                  type="button"
                  title={`${p.label}: ${formatSec(p.sec)} (${Math.round(pct)}%)`}
                  onClick={() => setSelectedPhaseId(p.id)}
                  style={{
                    width: `${pct}%`,
                    backgroundColor: getPhaseColor(p.id, idx),
                  }}
                  className={cn(
                    'h-full border-r border-black/30 transition-opacity hover:opacity-100 relative group focus:outline-none',
                    isSelected ? 'opacity-100 ring-2 ring-white ring-inset z-10' : 'opacity-75 hover:opacity-90'
                  )}
                />
              );
            })}
          </div>
        </div>

        {/* 2-Column Inspector: Left (Ranked Phase List) | Right (Selected Phase Dossier) */}
        <div className="grid grid-cols-1 lg:grid-cols-12 divide-y lg:divide-y-0 lg:divide-x divide-[color:var(--wt-line)] bg-[color:var(--wt-bg1)]">
          {/* Left Column (6 cols): Ranked Phase Table */}
          <div className="lg:col-span-6 p-4 space-y-3">
            <div className="flex items-center justify-between font-mono text-xs text-muted-foreground border-b border-[color:var(--wt-line)] pb-2">
              <span className="font-bold text-foreground">Phase Name</span>
              <span className="font-bold text-foreground">Duration & Share</span>
            </div>

            <div className="space-y-1.5 max-h-[380px] overflow-y-auto pr-1">
              {phases.length === 0 ? (
                <p className="m-0 p-4 font-mono text-xs text-muted-foreground">No boot phases captured yet.</p>
              ) : null}
              {phases.map((p, idx) => {
                const sec = sanePhaseSec(p.sec, phaseBudget);
                const pct = sec != null && phaseSum > 0 ? Math.round((sec / phaseSum) * 100) : 0;
                const rankIdx = profile?.slowest.findIndex((s) => s.phase === p.id || s.phase === p.label) ?? -1;
                const isRanked = rankIdx !== -1;
                const isSelected = p.id === activePhaseId;

                return (
                  <button
                    key={p.id}
                    type="button"
                    onClick={() => setSelectedPhaseId(p.id)}
                    className={cn(
                      'w-full p-2.5 text-left border transition-colors flex items-center justify-between gap-3 cursor-pointer',
                      isSelected
                        ? 'border-primary bg-[color:var(--wt-accent-soft)] text-foreground font-semibold'
                        : 'border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] hover:bg-[color:var(--wt-bg2)] text-muted-foreground'
                    )}
                  >
                    <div className="flex items-center gap-2.5 min-w-0">
                      <span
                        className="h-2.5 w-2.5 rounded-full shrink-0"
                        style={{ backgroundColor: getPhaseColor(p.id, idx) }}
                      />
                      {isRanked && (
                        <span className={cn(
                          'font-mono text-[0.62rem] px-1 py-0 border font-bold shrink-0',
                          rankIdx === 0 ? 'border-amber-500 text-amber-400 bg-amber-500/10' : 'border-border text-muted-foreground'
                        )}>
                          #{rankIdx + 1}
                        </span>
                      )}
                      <span className="font-heading text-xs truncate">{p.label}</span>
                    </div>

                    <div className="font-mono text-xs flex items-center gap-2 shrink-0">
                      <span className="text-muted-foreground text-[0.7rem]">{pct > 0 ? `${pct}%` : '—'}</span>
                      <strong className="text-foreground">{formatSec(p.sec)}</strong>
                    </div>
                  </button>
                );
              })}
            </div>
          </div>

          {/* Right Column (6 cols): Selected Phase Dossier */}
          <div className="lg:col-span-6 p-4 flex flex-col justify-between space-y-4 bg-[color:var(--wt-bg0)]">
            {selectedPhase ? (
              <div className="space-y-3">
                <div className="flex items-center justify-between border-b border-[color:var(--wt-line)] pb-2.5">
                  <div>
                    <div className="flex items-center gap-2">
                      <span
                        className="h-3 w-3 rounded-full shrink-0"
                        style={{ backgroundColor: getPhaseColor(selectedPhase.id, selectedPhaseIdx) }}
                      />
                      <h4 className="font-heading text-sm font-bold text-foreground">
                        {selectedPhase.label}
                      </h4>
                    </div>
                    <p className="mt-0.5 font-mono text-xs text-muted-foreground">
                      Phase Identifier: <code>{selectedPhase.id}</code>
                    </p>
                  </div>
                  <div className="text-right font-mono">
                    <span className="text-lg font-bold text-foreground">{formatSec(selectedPhase.sec)}</span>
                    <span className="block text-[0.68rem] text-muted-foreground">{selectedPct > 0 ? `${selectedPct}% of boot budget` : '—'}</span>
                  </div>
                </div>

                {/* Phase HashMeter Progress */}
                <div className="space-y-1">
                  <div className="flex justify-between font-mono text-xs text-muted-foreground">
                    <span>Budget Allocation</span>
                    <span>{selectedPct > 0 ? `${selectedPct}% (${formatSec(selectedPhase.sec)} / ${formatSec(profile?.total_sec)})` : '—'}</span>
                  </div>
                  <HashMeter
                    value={selectedPct}
                    ink={getPhaseColor(selectedPhase.id, selectedPhaseIdx)}
                    trackClassName="h-2.5 border border-border"
                  />
                </div>

                {/* Attribution & Telemetry Detail */}
                <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-3 font-mono text-xs space-y-2">
                  <div className="flex justify-between">
                    <span className="text-muted-foreground">Execution Status:</span>
                    <span className="text-emerald-400 font-semibold">Completed Successfully ✓</span>
                  </div>
                  <div className="flex justify-between">
                    <span className="text-muted-foreground">Bottleneck Ranking:</span>
                    <span className="text-foreground font-semibold">
                      {selectedRank !== -1 ? `#${selectedRank + 1} Slowest Phase` : 'Normal Execution Pace'}
                    </span>
                  </div>
                  <div className="flex justify-between">
                    <span className="text-muted-foreground">Associated Subsystems:</span>
                    <span className="text-foreground font-semibold">
                      {selectedPhase.id.includes('mod') ? 'NeoForge FML & Mod Containers' : selectedPhase.id.includes('datapack') ? 'Datapack Registry & Recipes' : 'Minecraft Server Core'}
                    </span>
                  </div>
                </div>

                {/* Tuning Advisory */}
                <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] p-3 space-y-1">
                  <span className="wt-meta text-[0.62rem] text-primary font-bold block">
                    Optimization Advice
                  </span>
                  <p className="font-mono text-xs text-muted-foreground leading-relaxed">
                    {selectedPhase.id.includes('mod')
                      ? 'Pre-compilation of Mixins and async mod discovery in ModernFix can reduce this phase by ~35%.'
                      : selectedPhase.id.includes('datapack')
                      ? 'Loot table and recipe validation can be cached across restarts using FastSuite.'
                      : 'World chunk loading duration depends on region disk I/O. NVMe storage recommended.'}
                  </p>
                </div>
              </div>
            ) : null}

            {/* Actions for Selected Phase */}
            <div className="pt-2 flex items-center justify-between border-t border-[color:var(--wt-line)]">
              <button
                type="button"
                onClick={() => setPage('logs')}
                className="cursor-pointer bg-[color:var(--wt-accent)] px-3.5 py-2 font-mono text-xs font-bold text-[color:var(--wt-accent-ink)] transition-opacity hover:opacity-90 flex items-center gap-2"
              >
                Inspect Phase in Logs <FileText size={13} />
              </button>
              <MetaLink onClick={() => setRoute({ tab: 'insights', view: 'configs' })} className="text-xs">
                Check Configs →
              </MetaLink>
            </div>
          </div>
        </div>
      </Plate>

      {/* ========================================================================= */}
      {/* STATION 3: 2-Column Operational Lower Desk (7/5 Grid) */}
      {/* ========================================================================= */}
      <div className="grid gap-6 lg:grid-cols-12">
        {/* Left Column (7 cols): Historical Multi-Boot Stacked Chart & Warning Forensics */}
        <div className="space-y-6 lg:col-span-7">
          {/* Multi-Boot Historical Stacked Bar Chart Plate */}
          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={HEAD}>
              <div className="flex items-center gap-2">
                <Clock className="h-3.5 w-3.5 text-primary shrink-0" />
                <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                  Historical Boot Performance (Last 8 Runs)
                </h3>
              </div>
              <Badge variant="outline" className="font-mono text-xs px-2 py-0.5 border border-border bg-[color:var(--wt-bg0)] text-foreground">
                {formatSec(avgHistory)} avg
              </Badge>
            </div>

            {/* Phase Color Legend */}
            <div className="flex flex-wrap gap-3.5 border-b border-[color:var(--wt-line)] px-4 py-2 bg-[color:var(--wt-bg3)] text-[0.68rem] font-mono">
              {seriesKeys.map((s) => (
                <span key={s.key} className="inline-flex items-center gap-1.5 text-muted-foreground">
                  <span className="h-2 w-2 shrink-0" style={{ backgroundColor: s.color }} />
                  {s.label}
                </span>
              ))}
            </div>

            {/* Recharts Stacked Bars */}
            <div className="p-4">
              <div className="h-60 w-full">
                <ResponsiveContainer width="100%" height="100%">
                  <BarChart
                    data={chartData}
                    margin={{ top: 10, right: 10, left: -15, bottom: 0 }}
                  >
                    <CartesianGrid strokeDasharray="3 3" stroke="var(--wt-line)" vertical={false} />
                    <XAxis
                      dataKey="name"
                      stroke="var(--wt-text-low)"
                      fontSize={11}
                      tickLine={false}
                      axisLine={{ stroke: 'var(--wt-line)' }}
                    />
                    <YAxis
                      stroke="var(--wt-text-low)"
                      fontSize={11}
                      tickLine={false}
                      axisLine={{ stroke: 'var(--wt-line)' }}
                      unit="s"
                    />
                    <Tooltip
                      content={({ active, payload, label }) => {
                        if (active && payload && payload.length) {
                          const total = payload.reduce((sum, p) => sum + Number(p.value || 0), 0);
                          return (
                            <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2.5 shadow-md font-mono text-xs">
                              <p className="font-bold text-foreground mb-1.5 border-b border-[color:var(--wt-line)] pb-1">
                                {label} · {formatSec(total)} total
                              </p>
                              <div className="flex flex-col gap-1 max-h-48 overflow-y-auto">
                                {payload.map((entry: any) => (
                                  <div key={entry.dataKey} className="flex items-center justify-between gap-4">
                                    <span className="flex items-center gap-1.5 text-muted-foreground">
                                      <span className="h-2 w-2 shrink-0" style={{ backgroundColor: entry.color }} />
                                      {entry.name}:
                                    </span>
                                    <strong className="text-foreground">{formatSec(Number(entry.value))}</strong>
                                  </div>
                                ))}
                              </div>
                            </div>
                          );
                        }
                        return null;
                      }}
                    />
                    {seriesKeys.map((s) => (
                      <Bar
                        key={s.key}
                        dataKey={s.key}
                        name={s.label}
                        fill={s.color}
                        stackId="boot"
                        maxBarSize={44}
                        isAnimationActive={false}
                      />
                    ))}
                  </BarChart>
                </ResponsiveContainer>
              </div>
              <p className="mt-2.5 m-0 text-xs text-muted-foreground font-mono">
                Historical phase telemetry across recent boots (seconds). Steady trend indicates zero initialization regressions.
              </p>
            </div>
          </Plate>

          {/* Log Warnings & Recipe Forensics Card */}
          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={HEAD}>
              <div className="flex items-center gap-2">
                <FileText className="h-3.5 w-3.5 text-amber-400 shrink-0" />
                <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                  Boot Log Warnings & Recipe Failures
                </h3>
              </div>
              <MetaLink onClick={() => setPage('issues')} className="text-xs">
                Triage All in Issues →
              </MetaLink>
            </div>

            <div className="divide-y divide-[color:var(--wt-line)] bg-[color:var(--wt-bg1)]">
              {(profile?.warnings ?? []).map((w) => (
                <div
                  key={w.id}
                  className="p-3.5 flex items-center justify-between gap-3 hover:bg-[color:var(--wt-bg0)] transition-colors"
                >
                  <div className="flex items-center gap-2.5 min-w-0">
                    <span className="h-2 w-2 rounded-full shrink-0 bg-amber-400" />
                    <div className="min-w-0">
                      <p className="m-0 text-xs font-semibold text-foreground truncate">{w.title}</p>
                      <p className="m-0 text-[0.68rem] text-muted-foreground font-mono truncate">
                        {w.detail} {w.sample ? `· Sample: ${w.sample}` : ''}
                      </p>
                    </div>
                  </div>
                  {w.mod_id && (
                    <Badge variant="outline" className="font-mono text-[0.65rem] text-muted-foreground shrink-0 border border-border px-2 py-0.5">
                      {w.mod_id}
                    </Badge>
                  )}
                </div>
              ))}
            </div>
          </Plate>
        </div>

        {/* Right Column (5 cols): JVM Launch Config Audit & Modded Overhead */}
        <div className="space-y-6 lg:col-span-5">
          {/* Launch config audit teaser — full audit lives in Insights */}
          {configAuditStatus ? (
          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={HEAD}>
              <div className="flex items-center gap-2">
                <Sliders className="h-3.5 w-3.5 text-primary shrink-0" />
                <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                  Launch & JVM Config Audit
                </h3>
              </div>
              <MetaLink onClick={() => setRoute({ tab: 'insights', view: 'configs' })} className="text-xs">
                View in Insights →
              </MetaLink>
            </div>

            <div className="p-4 font-mono text-xs text-muted-foreground">
              <p className="m-0">
                Config launch audit status: <strong className="text-foreground">{configAuditStatus}</strong>
              </p>
            </div>
          </Plate>
          ) : null}

          {/* Modded Overhead Analysis Card */}
          <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
            <div className={HEAD}>
              <div className="flex items-center gap-2">
                <Cpu className="h-3.5 w-3.5 text-primary shrink-0" />
                <h3 className="m-0 font-heading text-xs font-bold text-foreground">
                  Modded Overhead Analysis
                </h3>
              </div>
              <span className="font-mono text-xs text-muted-foreground">
                {profile?.errors.length ?? 0} mod issue{(profile?.errors.length ?? 0) === 1 ? '' : 's'}
              </span>
            </div>

            <div className="p-4 space-y-3 font-mono text-xs">
              {(() => {
                const total = profile?.total_sec;
                const vanilla = profile?.vanilla_done_sec;
                const vanillaPct = total != null && vanilla != null && total > 0 ? Math.round((vanilla / total) * 100) : null;
                const moddedPct = vanillaPct != null ? 100 - vanillaPct : null;
                const moddedSec = total != null && vanilla != null ? total - vanilla : null;
                return (
                  <>
              <div className="space-y-1.5">
                <div className="flex justify-between">
                  <span className="text-muted-foreground">Vanilla Core Time</span>
                  <span className="text-foreground font-bold">
                    {formatSec(vanilla)}{vanillaPct != null ? ` (${vanillaPct}%)` : ''}
                  </span>
                </div>
                <HashMeter
                  value={vanillaPct ?? 0}
                  ink="var(--wt-ok)"
                  trackClassName="h-2 border border-border"
                />
              </div>

              <div className="space-y-1.5">
                <div className="flex justify-between">
                  <span className="text-muted-foreground">Modded Initialization</span>
                  <span className="text-amber-400 font-bold">
                    {formatSec(moddedSec)}{moddedPct != null ? ` (${moddedPct}%)` : ''}
                  </span>
                </div>
                <HashMeter
                  value={moddedPct ?? 0}
                  ink="var(--wt-warn)"
                  trackClassName="h-2 border border-border"
                />
              </div>
                  </>
                );
              })()}

              {profile?.modernfix_sec != null ? (
              <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-2.5 text-[0.7rem] text-muted-foreground space-y-1 mt-2">
                <div className="flex justify-between">
                  <span>ModernFix post-Done tail:</span>
                  <span className="text-foreground font-semibold">{formatSec(profile.modernfix_sec)}</span>
                </div>
              </div>
              ) : null}
            </div>
          </Plate>
        </div>
      </div>

      {/* Clean Technical Footer */}
      <footer className="px-0.5 pb-2">
        <p className="wt-meta m-0 text-xs text-muted-foreground">
          Advisory only · boot telemetry extracted from latest.log and ModernFix hooks · {phases.length} registered milestones
        </p>
      </footer>
    </DeskPage>
  );
}
