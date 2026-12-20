import { formatLastCheck, formatUptime } from './topStatus';
import { useAuthSession, useOverviewMeta } from './shellData';

export function TopBar() {
  const meta = useOverviewMeta().data;
  const session = useAuthSession().data;

  const when = formatLastCheck(meta?.ops_cache_updated_at ?? meta?.status.computed_at);
  const uptime = formatUptime(meta?.uptime.java_uptime_sec);
  const watching = meta ? (meta.ops_poll_active ? 'Watching' : 'Not watching') : undefined;
  const name = session?.authenticated ? session.username : undefined;

  return (
    <header className="topbar">
      <p className="topbar-status">
        {watching ? (
          <span>
            <span className="topbar-state">{watching}</span>
            {when ? ` · last check ${when}` : null}
          </span>
        ) : null}
        {uptime ? (
          <span className="topbar-uptime">
            Uptime <span>{uptime}</span>
            <span className="sr-only"> since the server last started</span>
          </span>
        ) : null}
      </p>
      {name ? (
        <p className="topbar-user">
          <span className="topbar-user-name">{name}</span>
          {session?.role ? <span className="topbar-user-role">{session.role}</span> : null}
        </p>
      ) : null}
    </header>
  );
}
