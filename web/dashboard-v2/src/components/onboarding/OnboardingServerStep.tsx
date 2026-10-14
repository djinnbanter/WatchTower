import { useQuery } from '@tanstack/react-query';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import {
  BIND_EXPOSED_COPY,
  BIND_WIKI_SLUG,
  shouldShowBindWarning,
} from '@/app/bind-warning';
import { loaderSubline, resolveDeskServerName } from '@/lib/desk-status';
import { asRecord, cn } from '@/lib/utils';

export function OnboardingServerStep() {
  const factsQ = useQuery({ queryKey: keys.facts, queryFn: api.facts, retry: false });
  const metaQ = useQuery({
    queryKey: keys.overviewMeta,
    queryFn: api.overviewMeta,
    retry: false,
  });
  const configQ = useQuery({
    queryKey: keys.config,
    queryFn: api.config,
    retry: false,
  });

  const facts = asRecord(factsQ.data);
  const meta = asRecord(metaQ.data);
  const serverName = resolveDeskServerName(meta, facts);
  const loader = loaderSubline(facts, {}).trim();
  const search = typeof window !== 'undefined' ? window.location.search : '';
  const showBind = shouldShowBindWarning(
    configQ.data && typeof configQ.data === 'object' ? configQ.data : null,
    search,
  );

  return (
    <div className="space-y-4">
      <div>
        <span className="wt-meta text-primary font-bold">This server</span>
        <h2 className="mt-1 wt-display text-xl">Local setup for your Minecraft server</h2>
      </div>

      <p className="font-mono text-xs text-muted-foreground leading-relaxed">
        WatchTower checks if the server is okay and tells you what to fix next, from inside this
        dedicated server. No cloud. Not player stats. Not a host panel.
      </p>

      <p className="font-mono text-xs text-muted-foreground leading-relaxed">
        Two parts: get the desk ready, then a short map of where to look.
      </p>

      {(serverName || loader) && (
        <div
          className={cn(
            'grid gap-3 pt-2 font-mono text-xs',
            serverName && loader ? 'grid-cols-2' : 'grid-cols-1',
          )}
        >
          {serverName ? (
            <div className="border border-[color:var(--wt-line)] p-3 bg-[color:var(--wt-bg0)]">
              <span className="wt-meta text-muted-foreground text-[0.68rem]">Server name</span>
              <p className="mt-1 font-bold text-foreground">{serverName}</p>
            </div>
          ) : null}
          {loader ? (
            <div className="border border-[color:var(--wt-line)] p-3 bg-[color:var(--wt-bg0)]">
              <span className="wt-meta text-muted-foreground text-[0.68rem]">Loader</span>
              <p className="mt-1 font-bold text-foreground">{loader}</p>
            </div>
          ) : null}
        </div>
      )}

      {showBind ? (
        <p className="font-mono text-xs text-muted-foreground leading-relaxed">
          {BIND_EXPOSED_COPY}{' '}
          <a
            className="text-primary underline"
            href={`?tab=docs&wiki=${encodeURIComponent(BIND_WIKI_SLUG)}`}
          >
            Security and Access
          </a>
        </p>
      ) : null}
    </div>
  );
}
