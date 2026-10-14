import { useQuery } from '@tanstack/react-query';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import { bool, asRecord } from '@/lib/utils';

export function ModsRestartBanner() {
  const statusQ = useQuery({
    queryKey: keys.modsMutateStatus,
    queryFn: api.modsMutateStatus,
    retry: false,
    refetchInterval: 15_000,
  });
  const needsRestart = bool(asRecord(statusQ.data).needs_restart);
  if (!needsRestart) return null;
  return (
    <div className="border border-amber-500/40 bg-amber-950/20 p-3.5 px-4 text-foreground font-mono text-xs">
      <strong className="text-amber-400 uppercase tracking-wider">Restart owed</strong>
      <p className="text-muted-foreground m-0 mt-1">
        Pack jars changed. Restart from your host panel when you are ready. WatchTower will not restart the server.
      </p>
    </div>
  );
}
