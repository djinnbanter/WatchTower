import type { ComponentProps } from 'react';
import { useQuery } from '@tanstack/react-query';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import {
  Sidebar,
  SidebarContent,
  SidebarFooter,
  SidebarGroup,
  SidebarGroupContent,
  SidebarGroupLabel,
  SidebarHeader,
  SidebarMenu,
  SidebarMenuButton,
  SidebarMenuItem,
  SidebarRail,
} from '@/components/ui/sidebar';
import { useNav, type PageId } from '../../nav';
import { NAV_GROUPS, deskNav } from '../../nav-items';
import { ThemeSelectorPopover } from './ThemeSelectorPopover';
import { cn, asRecord } from '@/lib/utils';
import {
  loaderSubline,
  resolveDeskServerName,
  uptimeFromPayloads,
} from '@/lib/desk-status';
import { openIssueCount } from '@/lib/ops-issues';
import { useSessionStore } from '@/app/session-store';
import { roleFromSession, roleLabel, usernameFromSession } from '@/app/permissions';
import {
  Activity,
  AlertCircle,
  Archive,
  BookText,
  Boxes,
  Compass,
  Flame,
  FlaskConical,
  GitFork,
  History,
  LayoutGrid,
  Power,
  Radio,
  Settings,
  Sparkles,
  Terminal,
  Users,
  Zap,
} from 'lucide-react';

const PAGE_ICONS: Record<string, React.ComponentType<{ className?: string; size?: number }>> = {
  overview: LayoutGrid,
  live: Activity,
  startup: Power,
  insights: Sparkles,
  session: Users,
  issues: AlertCircle,
  crashes: Flame,
  spark: Zap,
  logs: Terminal,
  backups: Archive,
  mods: Boxes,
  'mod-tree': GitFork,
  activity: History,
  sources: Radio,
  docs: BookText,
  roadmap: Compass,
  settings: Settings,
  kit: FlaskConical,
};

export function AppSidebar({ ...props }: ComponentProps<typeof Sidebar>) {
  const { page, setPage } = useNav();
  const railNav = deskNav(import.meta.env.DEV);

  const metaQ = useQuery({ queryKey: keys.overviewMeta, queryFn: api.overviewMeta, retry: false });
  const factsQ = useQuery({ queryKey: keys.facts, queryFn: api.facts, retry: false });
  const liveQ = useQuery({
    queryKey: keys.live,
    queryFn: api.live,
    refetchInterval: 5_000,
    retry: false,
  });
  const opsQ = useQuery({ queryKey: keys.opsCache, queryFn: api.opsCache, retry: false });

  const meta = asRecord(metaQ.data);
  const facts = asRecord(factsQ.data);
  const live = asRecord(liveQ.data);

  const nameFailed = metaQ.isError && factsQ.isError;
  const serverName = nameFailed
    ? '—'
    : resolveDeskServerName(meta, facts) || (metaQ.isPending || factsQ.isPending ? '' : '—');

  const subline = loaderSubline(facts, {});

  const uptime =
    liveQ.isSuccess || factsQ.isSuccess ? uptimeFromPayloads(live, facts) || '—' : '—';

  const latest = asRecord(live.latest);
  const footerTps = liveQ.isError
    ? '—'
    : liveQ.isSuccess && latest.tps != null
      ? Number(latest.tps).toFixed(1)
      : '—';

  const session = useSessionStore((s) => s.session);
  const accountName = usernameFromSession(session);
  const accountRole = roleFromSession(session);
  const accountInitials = accountName.slice(0, 2).toUpperCase();

  function railBadge(id: PageId): string | null {
    if (id === 'issues') {
      if (opsQ.isError) return null;
      if (!opsQ.isSuccess) return null;
      const n = openIssueCount(opsQ.data);
      return n > 0 ? String(n) : null;
    }
    if (id === 'crashes') {
      if (!metaQ.isSuccess) return null;
      const scorecard = asRecord(asRecord(metaQ.data).scorecard);
      const crashes = asRecord(scorecard.crashes);
      const n = Number(crashes.unreviewed);
      return Number.isFinite(n) && n > 0 ? String(n) : null;
    }
    if (id === 'session') {
      if (!liveQ.isSuccess) return null;
      const n = asRecord(asRecord(liveQ.data).latest).players_online;
      if (n == null || n === '') return null;
      return String(n);
    }
    if (id === 'spark') return 'ALPHA';
    if (id === 'mod-tree') return 'IN DEV';
    return null;
  }

  return (
    <Sidebar collapsible="icon" {...props}>
      {/* 1. Server Identity Header */}
      <SidebarHeader className="border-b border-sidebar-border px-3 py-2.5 bg-sidebar">
        <div className="flex items-center gap-2.5 group-data-[collapsible=icon]:justify-center">
          <div className="flex h-7 w-7 shrink-0 items-center justify-center border border-sidebar-border bg-[color:var(--wt-bg1)] font-mono text-[0.68rem] font-black text-primary select-none">
            WT
          </div>
          <div className="min-w-0 flex-1 group-data-[collapsible=icon]:hidden">
            <div className="flex items-center justify-between gap-1">
              <span className="font-mono text-[0.62rem] font-bold text-muted-foreground uppercase tracking-wider">
                WatchTower
              </span>
              <span className="inline-flex items-center gap-1 font-mono text-[0.58rem] font-bold text-emerald-400">
                <span className="h-1.5 w-1.5 rounded-full bg-emerald-400 animate-pulse" />
                LIVE
              </span>
            </div>
            <p className="truncate font-mono text-xs font-bold text-sidebar-foreground m-0">
              {serverName}
            </p>
            {subline ? (
              <p className="truncate font-mono text-[0.62rem] text-muted-foreground m-0">
                {subline}
              </p>
            ) : null}
          </div>
        </div>
      </SidebarHeader>

      {/* 2. Categorized Navigation Menu */}
      <SidebarContent className="bg-sidebar">
        {NAV_GROUPS.map((group) => {
          const groupItems = railNav.filter((item) => item.group === group);
          if (groupItems.length === 0) return null;
          return (
            <SidebarGroup key={group} className="border-b border-sidebar-border/40 py-1.5">
              <SidebarGroupLabel className="font-mono px-2 text-[0.62rem] text-muted-foreground/80 font-bold tracking-wider uppercase">
                {group}
              </SidebarGroupLabel>
              <SidebarGroupContent>
                <SidebarMenu>
                  {groupItems.map((item) => {
                    const id = item.id as PageId;
                    const active = page === id;
                    const ready = item.ready;
                    const Icon = PAGE_ICONS[id];
                    const badge = railBadge(id);

                    return (
                      <SidebarMenuItem key={item.id}>
                        <SidebarMenuButton
                          type="button"
                          isActive={active}
                          disabled={!ready}
                          tooltip={
                            ready
                              ? id === 'spark'
                                ? `${item.label} · alpha`
                                : id === 'mod-tree'
                                  ? `${item.label} · in development`
                                  : item.label
                              : `${item.label} · coming soon`
                          }
                          onClick={() => {
                            if (ready) setPage(id);
                          }}
                          className={cn(
                            'rounded-none transition-all duration-100 gap-2.5 h-7.5 px-2.5 text-xs active:scale-[0.98]',
                            active
                              ? 'bg-sidebar-accent font-semibold text-sidebar-accent-foreground'
                              : 'text-sidebar-foreground/75 hover:text-sidebar-foreground hover:bg-sidebar-accent/50',
                          )}
                        >
                          {Icon ? (
                            <Icon
                              size={15}
                              className={cn('shrink-0', active ? 'text-primary' : 'text-muted-foreground')}
                            />
                          ) : null}
                          <span className="truncate flex-1 font-sans text-xs">{item.label}</span>
                          {badge ? (
                            <span
                              className={cn(
                                'font-mono text-[0.62rem] px-1.5 py-0.2 border rounded-none ml-auto shrink-0 group-data-[collapsible=icon]:hidden tabular-nums font-bold',
                                id === 'issues'
                                  ? 'border-amber-500/40 bg-amber-500/10 text-amber-400'
                                  : id === 'crashes'
                                    ? 'border-rose-500/40 bg-rose-500/10 text-rose-400'
                                    : id === 'session'
                                      ? 'border-emerald-500/40 bg-emerald-500/10 text-emerald-400'
                                      : id === 'spark' || id === 'mod-tree'
                                        ? 'border-[color:color-mix(in_srgb,var(--wt-warn)_40%,var(--wt-line))] bg-[color:color-mix(in_srgb,var(--wt-warn)_10%,transparent)] text-[color:var(--wt-warn)]'
                                        : 'border-sidebar-border bg-muted/20 text-muted-foreground',
                              )}
                            >
                              {badge}
                            </span>
                          ) : null}
                        </SidebarMenuButton>
                      </SidebarMenuItem>
                    );
                  })}
                </SidebarMenu>
              </SidebarGroupContent>
            </SidebarGroup>
          );
        })}
      </SidebarContent>

      {/* 3. Operator Profile & Theme Footer */}
      <SidebarFooter className="border-t border-sidebar-border gap-2 p-2 bg-sidebar">
        {/* Operator Profile Tile */}
        <div className="p-2 border border-sidebar-border bg-[color:var(--wt-bg1)] group-data-[collapsible=icon]:hidden space-y-1">
          <div className="flex items-center justify-between gap-1.5">
            <div className="flex items-center gap-2 min-w-0">
              <div className="h-5 w-5 shrink-0 bg-[color:var(--wt-bg0)] border border-sidebar-border flex items-center justify-center font-mono text-[0.6rem] font-bold text-foreground">
                {accountInitials}
              </div>
              <span className="truncate font-mono text-xs font-bold text-foreground">
                {accountName}
              </span>
            </div>

            {accountRole !== 'unknown' ? (
              <span className="font-mono text-[0.62rem] text-primary uppercase font-bold px-1 bg-primary/10 border border-primary/20">
                {roleLabel(accountRole)}
              </span>
            ) : null}
          </div>

          <div className="flex items-center justify-between text-[0.65rem] font-mono text-muted-foreground pt-0.5 border-t border-sidebar-border/40">
            <span>
              Uptime: <strong className="text-foreground">{uptime}</strong>
            </span>
            <span>
              TPS:{' '}
              <strong className={footerTps !== '—' ? 'text-emerald-400' : 'text-foreground'}>
                {footerTps}
              </strong>
            </span>
          </div>
        </div>

        {/* Theme Selector Popover Button */}
        <div className="w-full flex items-center justify-center">
          <ThemeSelectorPopover />
        </div>
      </SidebarFooter>
      <SidebarRail />
    </Sidebar>
  );
}
