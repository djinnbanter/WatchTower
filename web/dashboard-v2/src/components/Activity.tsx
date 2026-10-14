import { useState, useMemo, useCallback, type ComponentProps } from 'react';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { DeskPage } from './layout/DeskPage';
import { PageHeader } from './PageHero';
import { Plate } from './Plate';
import { MetaButton } from '@/components/ui/desk';
import { Badge } from '@/components/ui/badge';
import { Input } from '@/components/ui/input';
import { Label } from '@/components/ui/label';
import { ActivityEventDrawer } from './activity/ActivityEventDrawer';
import { useNav } from '../nav';
import type { PageId } from '../nav';
import {
  Activity as ActivityIcon,
  Search,
  RotateCcw,
  AlertTriangle,
  Package,
  FileCode,
  Archive,
  LogIn,
  Terminal,
  ShieldAlert,
  CheckCircle2,
  Clock,
  SlidersHorizontal,
  ChevronRight,
} from 'lucide-react';
import { cn, timeAgo, asRecord } from '@/lib/utils';
import { api } from '@/api/client';
import { invalidate, keys } from '@/api/query-keys';
import { useCanWrite, VIEW_ONLY_TITLE } from '@/app/permissions';
import {
  CHANGE_TYPES,
  activityHoursForRange,
  parseActivityPayload,
  type ActivityEvent,
} from '@/features/activity/events';

const HEAD = 'flex h-11 shrink-0 items-center border-b border-[color:var(--wt-line)] px-4 bg-[color:var(--wt-bg3)]';
const FOOT = 'mt-auto flex h-11 shrink-0 items-center border-t border-[color:var(--wt-line)] px-4 bg-[color:var(--wt-bg3)]';

type ActivityCategory = 'ALL' | 'CHANGES' | 'INCIDENTS' | 'BACKUPS' | 'SESSIONS' | 'COMMANDS';

type EventCategoryType =
  | 'MOD'
  | 'CONFIG'
  | 'RESTART'
  | 'CRASH'
  | 'INCIDENT'
  | 'BACKUP'
  | 'SESSION'
  | 'COMMAND'
  | 'SYSTEM';

type DeskActivityRow = NonNullable<ComponentProps<typeof ActivityEventDrawer>['event']>;

const INCIDENT_TYPES = new Set(['lag_incident', 'tick_lag', 'performance_spike']);
const SESSION_TYPES = new Set(['player_join', 'player_leave']);

function categoryForType(type: string): EventCategoryType {
  if (CHANGE_TYPES.has(type)) return type === 'config_changed' ? 'CONFIG' : 'MOD';
  if (type === 'restart_scheduled') return 'RESTART';
  if (type.includes('crash')) return 'CRASH';
  if (INCIDENT_TYPES.has(type)) return 'INCIDENT';
  if (type === 'backup_job') return 'BACKUP';
  if (SESSION_TYPES.has(type)) return 'SESSION';
  if (type === 'command') return 'COMMAND';
  return 'SYSTEM';
}

function severityForType(type: string): DeskActivityRow['severity'] {
  if (type === 'lag_incident' || type.includes('crash')) return 'danger';
  if (type === 'tick_lag' || type === 'performance_spike' || type === 'restart_scheduled') return 'warn';
  if (type === 'player_join' || type === 'mod_enabled') return 'ok';
  return 'info';
}

function titleFor(ev: ActivityEvent): string {
  if (ev.type === 'player_join') return `${ev.detail || 'Player'} joined`;
  if (ev.type === 'player_leave') return `${ev.detail || 'Player'} left`;
  if (ev.type === 'command') return ev.detail || 'Command run';
  if (ev.type === 'lag_incident') return ev.detail || 'Lag incident captured';
  if (ev.type === 'restart_scheduled') return ev.detail || 'Restart scheduled';
  if (ev.type === 'backup_job') return ev.detail || 'Backup job';
  if (ev.type === 'mod_jar_added') return `Added ${ev.detail || 'mod jar'}`;
  if (ev.type === 'mod_jar_removed') return `Removed ${ev.detail || 'mod jar'}`;
  if (ev.type === 'mod_jar_updated') return `Updated ${ev.detail || 'mod jar'}`;
  if (ev.type === 'mod_disabled') return ev.detail || 'Mod disabled';
  if (ev.type === 'mod_enabled') return ev.detail || 'Mod enabled';
  if (ev.type === 'config_changed') return `Config touched · ${ev.detail || 'config/…'}`;
  return ev.detail || ev.type.replace(/_/g, ' ');
}

function deepLinkFor(ev: ActivityEvent): { page: PageId; label: string } | undefined {
  if (INCIDENT_TYPES.has(ev.type)) return { page: 'issues', label: 'Open Issues' };
  if (ev.type === 'backup_job') return { page: 'backups', label: 'Open Backups' };
  if (ev.type === 'command') return { page: 'logs', label: 'Open Logs' };
  if (ev.type === 'restart_scheduled') return { page: 'overview', label: 'Open Overview' };
  if (CHANGE_TYPES.has(ev.type)) return { page: 'mods', label: 'Open Mods' };
  if (SESSION_TYPES.has(ev.type)) return { page: 'session', label: 'Open Session' };
  return undefined;
}

function dayGroupFor(iso: string | null): DeskActivityRow['dayGroup'] {
  if (!iso) return 'Earlier this week';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return 'Earlier this week';
  const today = new Date();
  const yesterday = new Date();
  yesterday.setDate(today.getDate() - 1);
  const sameDay = (a: Date, b: Date) =>
    a.getFullYear() === b.getFullYear() && a.getMonth() === b.getMonth() && a.getDate() === b.getDate();
  if (sameDay(d, today)) return 'Today';
  if (sameDay(d, yesterday)) return 'Yesterday';
  return 'Earlier this week';
}

function toDeskRow(ev: ActivityEvent): DeskActivityRow {
  const timestamp = ev.time || new Date(0).toISOString();
  const title = titleFor(ev);
  return {
    id: ev.id,
    timestamp,
    relativeTime: ev.time ? timeAgo(ev.time) : '—',
    dayGroup: dayGroupFor(ev.time),
    category: categoryForType(ev.type),
    severity: severityForType(ev.type),
    title,
    summary: ev.detail || title,
    actor: ev.player || 'system',
    source: ev.source || 'WatchTower',
    deepLink: deepLinkFor(ev),
    rawPayload: {
      type: ev.type,
      detail: ev.detail,
      time: ev.time,
      player: ev.player,
      source: ev.source,
      incident_id: ev.incidentId,
    },
  };
}

function getCategoryIcon(cat: string) {
  switch (cat) {
    case 'MOD':
      return <Package size={16} className="text-primary" />;
    case 'CONFIG':
      return <FileCode size={16} className="text-sky-400" />;
    case 'RESTART':
      return <RotateCcw size={16} className="text-teal-400" />;
    case 'CRASH':
      return <ShieldAlert size={16} className="text-rose-400" />;
    case 'INCIDENT':
      return <AlertTriangle size={16} className="text-amber-400" />;
    case 'BACKUP':
      return <Archive size={16} className="text-indigo-400" />;
    case 'SESSION':
      return <LogIn size={16} className="text-emerald-400" />;
    case 'COMMAND':
      return <Terminal size={16} className="text-purple-400" />;
    default:
      return <ActivityIcon size={16} className="text-primary" />;
  }
}

export function Activity() {
  const { setPage } = useNav();
  const queryClient = useQueryClient();
  const canWrite = useCanWrite();

  const [filter, setFilter] = useState<ActivityCategory>('ALL');
  const [search, setSearch] = useState('');
  const [selectedEvent, setSelectedEvent] = useState<DeskActivityRow | null>(null);
  const [drawerOpen, setDrawerOpen] = useState(false);
  const [timeRange, setTimeRange] = useState<'24h' | '7d' | 'all'>('7d');

  const hours = activityHoursForRange(timeRange);

  const activityQ = useQuery({
    queryKey: keys.activity(hours),
    queryFn: () => api.activity(hours),
    retry: false,
  });

  const scanMutation = useMutation({
    mutationFn: () => api.activityScan(),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.activityPrefix });
      for (const k of invalidate.afterActivityScan) {
        void queryClient.invalidateQueries({ queryKey: k });
      }
    },
  });

  const handlePin = useCallback(async () => {
    await api.incidentPin();
    void queryClient.invalidateQueries({ queryKey: keys.activityPrefix });
    for (const k of invalidate.afterActivityScan) {
      void queryClient.invalidateQueries({ queryKey: k });
    }
  }, [queryClient]);

  const events = useMemo(
    () => parseActivityPayload(asRecord(activityQ.data)),
    [activityQ.data],
  );

  const deskRows = useMemo(() => events.map(toDeskRow), [events]);

  const totalEventsCount = deskRows.length;
  const changesCount = useMemo(
    () => events.filter((e) => CHANGE_TYPES.has(e.type)).length,
    [events],
  );
  const incidentsCount = useMemo(
    () => events.filter((e) => INCIDENT_TYPES.has(e.type) || e.type.includes('crash')).length,
    [events],
  );
  const backupsCount = useMemo(
    () => events.filter((e) => e.type === 'backup_job').length,
    [events],
  );
  const sessionsCount = useMemo(
    () => events.filter((e) => SESSION_TYPES.has(e.type)).length,
    [events],
  );
  const commandsCount = useMemo(
    () => events.filter((e) => e.type === 'command').length,
    [events],
  );

  const filteredEvents = useMemo(() => {
    return deskRows.filter((e, idx) => {
      const type = events[idx]?.type ?? '';
      if (filter === 'CHANGES' && !CHANGE_TYPES.has(type)) return false;
      if (filter === 'INCIDENTS' && !INCIDENT_TYPES.has(type) && !type.includes('crash')) return false;
      if (filter === 'BACKUPS' && type !== 'backup_job') return false;
      if (filter === 'SESSIONS' && !SESSION_TYPES.has(type)) return false;
      if (filter === 'COMMANDS' && type !== 'command') return false;

      if (search) {
        const q = search.toLowerCase();
        const matchTitle = e.title.toLowerCase().includes(q);
        const matchSummary = e.summary.toLowerCase().includes(q);
        const matchActor = e.actor.toLowerCase().includes(q);
        const matchSource = e.source.toLowerCase().includes(q);
        const matchType = type.toLowerCase().includes(q);
        if (!matchTitle && !matchSummary && !matchActor && !matchSource && !matchType) return false;
      }

      return true;
    });
  }, [deskRows, events, filter, search]);

  const groupedByDay = useMemo(() => {
    const groups: { label: string; events: DeskActivityRow[] }[] = [
      { label: 'Today', events: [] },
      { label: 'Yesterday', events: [] },
      { label: 'Earlier this week', events: [] },
    ];

    filteredEvents.forEach((ev) => {
      const g = groups.find((grp) => grp.label === ev.dayGroup);
      if (g) g.events.push(ev);
    });

    return groups.filter((g) => g.events.length > 0);
  }, [filteredEvents]);

  const handleInspectEvent = (ev: DeskActivityRow) => {
    setSelectedEvent(ev);
    setDrawerOpen(true);
  };

  if (activityQ.isError) {
    return (
      <DeskPage>
        <PageHeader group="Ops" title="Activity & Audit Feed" sub="Ops diary from the latest scan." />
        <Plate className="p-6 font-mono text-sm text-foreground">Could not load activity</Plate>
      </DeskPage>
    );
  }

  return (
    <DeskPage>
      <PageHeader
        group="Ops"
        title="Activity & Audit Feed"
        sub="Chronological flight recorder of system events, mod updates, crash forensics, and player session milestones."
        aside={
          <div className="flex items-center gap-3">
            <div className="text-right">
              <p className="font-mono text-xs text-foreground m-0">
                Ops diary · <span className="font-bold text-foreground">{totalEventsCount} events</span>
              </p>
              <p className="font-sans text-[0.7rem] text-muted-foreground m-0 mt-0.5">
                From latest ops cache scan
              </p>
            </div>

            <MetaButton
              type="button"
              disabled={!canWrite || scanMutation.isPending}
              title={canWrite ? undefined : VIEW_ONLY_TITLE}
              onClick={() => scanMutation.mutate()}
              className="text-xs py-1.5 px-3 font-bold active:scale-[0.98] transition-transform"
            >
              {scanMutation.isPending ? 'Scanning…' : 'Scan Logs'}
            </MetaButton>

            <MetaButton
              type="button"
              onClick={() => {
                const dataStr =
                  'data:text/json;charset=utf-8,' +
                  encodeURIComponent(JSON.stringify(events, null, 2));
                const downloadAnchor = document.createElement('a');
                downloadAnchor.setAttribute('href', dataStr);
                downloadAnchor.setAttribute(
                  'download',
                  `watchtower-activity-${new Date().toISOString().slice(0, 10)}.json`,
                );
                document.body.appendChild(downloadAnchor);
                downloadAnchor.click();
                downloadAnchor.remove();
              }}
              className="text-xs py-1.5 px-3 font-bold active:scale-[0.98] transition-transform"
            >
              Export JSON
            </MetaButton>
          </div>
        }
      />

      <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-3.5">
        <Plate className="bg-[color:var(--wt-bg1)] p-4 border border-[color:var(--wt-line)] flex items-center justify-between">
          <div className="space-y-1">
            <span className="text-[0.68rem] font-mono uppercase font-bold text-muted-foreground tracking-wider block">
              Total Activity Volume
            </span>
            <p className="text-2xl font-mono font-black text-foreground m-0 tabular-nums">
              {totalEventsCount} <span className="text-xs font-sans font-normal text-muted-foreground">events</span>
            </p>
            <span className="text-[0.72rem] font-sans text-muted-foreground block">
              Ops diary entries
            </span>
          </div>
          <ActivityIcon size={22} className="text-primary/70 shrink-0" />
        </Plate>

        <Plate className="bg-[color:var(--wt-bg1)] p-4 border border-[color:var(--wt-line)] flex items-center justify-between">
          <div className="space-y-1">
            <span className="text-[0.68rem] font-mono uppercase font-bold text-muted-foreground tracking-wider block">
              Mod & Config Changes
            </span>
            <p className="text-2xl font-mono font-black text-primary m-0 tabular-nums">
              {changesCount} <span className="text-xs font-sans font-normal text-muted-foreground">recorded</span>
            </p>
            <span className="text-[0.72rem] font-sans text-muted-foreground block">
              Jars, soft-disable, configs
            </span>
          </div>
          <Package size={22} className="text-primary/70 shrink-0" />
        </Plate>

        <Plate className="bg-[color:var(--wt-bg1)] p-4 border border-[color:var(--wt-line)] flex items-center justify-between">
          <div className="space-y-1">
            <span className="text-[0.68rem] font-mono uppercase font-bold text-muted-foreground tracking-wider block">
              Incidents & Crashes
            </span>
            <p className="text-2xl font-mono font-black text-amber-400 m-0 tabular-nums">
              {incidentsCount} <span className="text-xs font-sans font-normal text-muted-foreground">triggers</span>
            </p>
            <span className="text-[0.72rem] font-sans text-muted-foreground block">
              Lag and performance spikes
            </span>
          </div>
          <AlertTriangle size={22} className="text-amber-400/70 shrink-0" />
        </Plate>

        <Plate className="bg-[color:var(--wt-bg1)] p-4 border border-[color:var(--wt-line)] flex items-center justify-between">
          <div className="space-y-1">
            <span className="text-[0.68rem] font-mono uppercase font-bold text-muted-foreground tracking-wider block">
              Backup Jobs
            </span>
            <p className="text-2xl font-mono font-black text-emerald-400 m-0 tabular-nums">
              {backupsCount} <span className="text-xs font-sans font-normal text-muted-foreground">logged</span>
            </p>
            <span className="text-[0.72rem] font-sans text-muted-foreground block">
              From ops scan timeline
            </span>
          </div>
          <CheckCircle2 size={22} className="text-emerald-400/70 shrink-0" />
        </Plate>
      </div>

      <Plate className="overflow-hidden bg-[color:var(--wt-bg1)] flex flex-col border border-[color:var(--wt-line)]">
        <div className="border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)] p-3 px-4 flex flex-col lg:flex-row lg:items-center justify-between gap-3">
          <div className="relative flex-1 min-w-[16rem] max-w-lg">
            <Search size={13} className="absolute left-3 top-1/2 -translate-y-1/2 text-muted-foreground" />
            <Label className="sr-only" htmlFor="activity-search">Search activity ledger</Label>
            <Input
              id="activity-search"
              type="search"
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              placeholder="Filter activity by title, actor, type, or source..."
              className="h-8.5 pl-8.5 text-xs font-sans bg-[color:var(--wt-bg0)] border-[color:var(--wt-line)] rounded-none"
            />
          </div>

          <div className="flex flex-wrap items-center gap-2.5">
            <div className="flex items-center border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-0.5 flex-wrap font-mono text-xs">
              {(
                [
                  { id: 'ALL', label: 'All', count: totalEventsCount },
                  { id: 'CHANGES', label: 'Changes', count: changesCount },
                  { id: 'INCIDENTS', label: 'Incidents & Crashes', count: incidentsCount },
                  { id: 'BACKUPS', label: 'Backups', count: backupsCount },
                  { id: 'SESSIONS', label: 'Sessions', count: sessionsCount },
                  { id: 'COMMANDS', label: 'Commands', count: commandsCount },
                ] as { id: ActivityCategory; label: string; count: number }[]
              ).map((tab) => (
                <button
                  key={tab.id}
                  type="button"
                  onClick={() => setFilter(tab.id)}
                  className={cn(
                    'px-2.5 py-1 transition-colors cursor-pointer active:scale-[0.98]',
                    filter === tab.id
                      ? 'bg-primary/20 text-primary font-bold'
                      : 'text-muted-foreground hover:text-foreground',
                  )}
                >
                  {tab.label}
                  <span className="ml-1 text-[0.68rem] tabular-nums">({tab.count})</span>
                </button>
              ))}
            </div>

            <div className="flex items-center gap-1.5 text-muted-foreground font-mono text-xs">
              <SlidersHorizontal size={13} />
              <select
                value={timeRange}
                onChange={(e) => setTimeRange(e.target.value as typeof timeRange)}
                className="h-8 bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)] px-2 text-xs font-mono text-foreground focus:outline-none cursor-pointer rounded-none"
              >
                <option value="24h">Lookback: 24 Hours</option>
                <option value="7d">Lookback: 7 Days</option>
                <option value="all">Lookback: All Time</option>
              </select>
            </div>
          </div>
        </div>

        <div className="divide-y divide-[color:var(--wt-line)]">
          {groupedByDay.length === 0 ? (
            <div className="p-16 text-center text-muted-foreground font-sans text-xs">
              <ActivityIcon size={28} className="mx-auto mb-2 opacity-40" />
              <p className="font-bold text-foreground m-0">
                {totalEventsCount === 0 ? 'No activity yet' : 'No matching audit events found'}
              </p>
              <p className="text-[0.72rem] mt-1 text-muted-foreground">
                {totalEventsCount === 0
                  ? 'Activity appears after the next ops log scan picks up commands, joins, lag, or jobs.'
                  : 'Try clearing your search query or switching active category filters.'}
              </p>
            </div>
          ) : (
            groupedByDay.map((group) => (
              <div key={group.label}>
                <div className={`${HEAD} justify-between text-xs font-mono`}>
                  <div className="flex items-center gap-2">
                    <Clock size={12} className="text-primary" />
                    <span className="font-bold uppercase tracking-wider text-foreground">
                      {group.label}
                    </span>
                  </div>

                  <span className="text-[0.68rem] text-muted-foreground">
                    {group.events.length} event(s) recorded
                  </span>
                </div>

                <div className="divide-y divide-[color:var(--wt-line)]">
                  {group.events.map((ev) => (
                    <div
                      key={ev.id}
                      onClick={() => handleInspectEvent(ev)}
                      className={cn(
                        'p-4 px-5 transition-all cursor-pointer group flex flex-col md:flex-row md:items-center justify-between gap-4 select-none',
                        'bg-[color:var(--wt-bg1)] hover:bg-[color:var(--wt-bg0)]',
                      )}
                    >
                      <div className="flex items-start gap-4 min-w-0 flex-1">
                        <div className="h-9 w-9 shrink-0 bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)] flex items-center justify-center group-hover:border-primary/40 transition-colors shadow-inner">
                          {getCategoryIcon(ev.category)}
                        </div>

                        <div className="min-w-0 space-y-1">
                          <div className="flex items-center gap-2 flex-wrap">
                            <span className="font-sans font-bold text-xs text-foreground group-hover:text-primary transition-colors">
                              {ev.title}
                            </span>
                            <Badge
                              variant="outline"
                              className={cn(
                                'text-[0.62rem] uppercase font-bold font-mono px-1.5 py-0 rounded-none',
                                ev.severity === 'ok'
                                  ? 'border-emerald-500/40 text-emerald-400 bg-emerald-500/10'
                                  : ev.severity === 'info'
                                    ? 'border-sky-500/40 text-sky-400 bg-sky-500/10'
                                    : ev.severity === 'warn'
                                      ? 'border-amber-500/40 text-amber-400 bg-amber-500/10'
                                      : 'border-rose-500/40 text-rose-400 bg-rose-500/10',
                              )}
                            >
                              {ev.category}
                            </Badge>
                            <span className="text-[0.68rem] font-mono text-muted-foreground">
                              {ev.relativeTime}
                            </span>
                          </div>

                          <p className="font-sans text-xs text-muted-foreground truncate max-w-3xl m-0 leading-relaxed">
                            {ev.summary}
                          </p>

                          <div className="flex flex-wrap items-center gap-x-3 gap-y-0.5 text-[0.7rem] text-muted-foreground pt-0.5">
                            <span>
                              Actor: <strong className="text-foreground font-mono">{ev.actor}</strong>
                            </span>
                            <span>·</span>
                            <code className="text-[0.68rem] text-muted-foreground truncate max-w-xs font-mono">
                              {ev.source}
                            </code>
                          </div>
                        </div>
                      </div>

                      <div
                        className="flex items-center gap-2.5 shrink-0 self-end md:self-center font-mono text-xs"
                        onClick={(e) => e.stopPropagation()}
                      >
                        <MetaButton
                          type="button"
                          onClick={() => handleInspectEvent(ev)}
                          className="py-1.5 px-2.5 text-xs active:scale-[0.98] transition-transform"
                        >
                          Forensics
                        </MetaButton>

                        {ev.deepLink && (
                          <MetaButton
                            type="button"
                            onClick={() => setPage(ev.deepLink!.page)}
                            className="py-1.5 px-2.5 text-xs font-bold border-primary/40 bg-primary/10 text-primary hover:bg-primary/20 active:scale-[0.98] transition-transform"
                          >
                            <span>{ev.deepLink.label}</span>
                            <ChevronRight size={12} className="ml-1 inline" />
                          </MetaButton>
                        )}
                      </div>
                    </div>
                  ))}
                </div>
              </div>
            ))
          )}
        </div>

        <div className={`${FOOT} justify-between text-xs font-mono text-muted-foreground`}>
          <span>
            Showing <strong className="text-foreground">{filteredEvents.length}</strong> of{' '}
            {totalEventsCount} recorded events
          </span>
          <div className="flex items-center gap-4">
            <span>
              Source: <strong className="text-foreground">ops.activity.events</strong>
            </span>
            <span className="text-muted-foreground">WatchTower Ops Diary</span>
          </div>
        </div>
      </Plate>

      <ActivityEventDrawer
        event={selectedEvent}
        open={drawerOpen}
        onClose={() => setDrawerOpen(false)}
        canPin={canWrite}
        onPin={handlePin}
      />
    </DeskPage>
  );
}
