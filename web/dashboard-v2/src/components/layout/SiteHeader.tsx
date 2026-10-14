import { useState, useEffect } from 'react';
import { useQuery } from '@tanstack/react-query';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import { Separator } from '@/components/ui/separator';
import { SidebarTrigger } from '@/components/ui/sidebar';
import { openIssueCount } from '@/lib/ops-issues';
import { DESK_NAV } from '@/nav-items';
import { useNav } from '../../nav';
import { Clock } from 'lucide-react';
import { InboxMenu } from './InboxMenu';

export function SiteHeader() {
  const { page } = useNav();
  const item = DESK_NAV.find((n) => n.id === page);
  const title = item?.label ?? 'Overview';
  const group = item?.group ?? 'Monitor';

  const liveQ = useQuery({
    queryKey: keys.live,
    queryFn: api.live,
    refetchInterval: 5_000,
    retry: false,
  });
  const opsQ = useQuery({
    queryKey: keys.opsCache,
    queryFn: api.opsCache,
    retry: false,
  });

  const watching = liveQ.isSuccess;
  const openLabel = opsQ.isError ? '—' : opsQ.isSuccess ? String(openIssueCount(opsQ.data)) : '';

  // Live real-time clock
  const [timeStr, setTimeStr] = useState(() => {
    const now = new Date();
    return {
      date: now.toLocaleDateString(undefined, { weekday: 'short', month: 'short', day: 'numeric' }),
      time: now.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false }),
      tz: Intl.DateTimeFormat().resolvedOptions().timeZone,
    };
  });

  useEffect(() => {
    const timer = setInterval(() => {
      const now = new Date();
      setTimeStr({
        date: now.toLocaleDateString(undefined, { weekday: 'short', month: 'short', day: 'numeric' }),
        time: now.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false }),
        tz: Intl.DateTimeFormat().resolvedOptions().timeZone,
      });
    }, 1000);
    return () => clearInterval(timer);
  }, []);

  return (
    <header className="flex h-11 shrink-0 items-center border-b border-border bg-background px-3 lg:px-4">
      <div className="flex w-full items-center justify-between gap-2">
        {/* Left: Breadcrumbs */}
        <div className="flex items-center gap-2 min-w-0">
          <SidebarTrigger className="-ml-0.5 rounded-none active:scale-[0.98] transition-transform" />
          <Separator orientation="vertical" className="mx-1 h-4" />
          <div className="flex min-w-0 items-baseline gap-2">
            <span className="font-mono text-muted-foreground text-[0.7rem] uppercase">{group}</span>
            <span className="text-muted-foreground/40 text-xs">/</span>
            <h1 className="truncate font-mono text-xs font-semibold text-foreground">{title}</h1>
          </div>
        </div>

        {/* Right: Real-time Date/Time & Controls */}
        <div className="flex items-center gap-3 shrink-0">
          {/* Live Date & Time Clock */}
          <div className="hidden md:flex items-center gap-1.5 border border-border/80 bg-[color:var(--wt-bg1)] px-2.5 py-1 font-mono text-[0.7rem] text-foreground">
            <Clock size={12} className="text-primary opacity-80" />
            <span className="text-muted-foreground">{timeStr.date}</span>
            <span className="text-muted-foreground/40">·</span>
            <span className="font-bold tabular-nums text-foreground">{timeStr.time}</span>
          </div>

          {/* Watching Status */}
          <p className="hidden items-center gap-2 text-muted-foreground sm:inline-flex text-[0.7rem] font-mono">
            <span
              aria-hidden
              className={`inline-block h-1.5 w-1.5 rounded-full ${
                watching ? 'bg-[color:var(--wt-ok)]' : 'bg-muted-foreground'
              }`}
            />
            Watching ·{' '}
            {openLabel !== '' && (
              <span className="font-mono text-foreground font-semibold">{openLabel}</span>
            )}{' '}
            open
          </p>

          {/* Inbox */}
          <InboxMenu />

          {/* Support Pack Button */}
          <button
            type="button"
            onClick={() => window.dispatchEvent(new CustomEvent('wt:open-support'))}
            className="border border-border bg-[color:var(--wt-bg1)] px-2.5 py-1 font-mono text-[0.68rem] text-foreground hover:bg-muted/40 active:scale-[0.98] transition-all cursor-pointer"
          >
            Support Pack
          </button>
        </div>
      </div>
    </header>
  );
}
