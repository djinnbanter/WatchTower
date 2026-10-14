import { useCallback, useEffect, useRef, useState, type JSX } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { CheckCircle2 } from 'lucide-react';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import { Plate } from '@/components/Plate';
import { MetaButton } from '@/components/ui/desk';
import { discoveryStagesFromStatus } from '@/features/wizard/discovery-jobs';
import { patchSetupWizard } from '@/features/wizard/persist';
import { asRecord, cn, str } from '@/lib/utils';

const DISCOVERY_POLL_MS = 400;
const DISCOVERY_TIMEOUT_MS = 120_000;

export type DiscoveryFlag = 'ok' | 'pending' | 'failed' | 'skipped';

type DiscoveryCounts = {
  logs: number | null;
  crashes: number | null;
  jars: number | null;
  active_issues: number | null;
};

const COUNT_TILES: { key: keyof DiscoveryCounts; label: string }[] = [
  { key: 'logs', label: 'Logs' },
  { key: 'crashes', label: 'Crashes' },
  { key: 'jars', label: 'Mods' },
  { key: 'active_issues', label: 'Issues' },
];

function countOrNull(v: unknown): number | null {
  if (typeof v === 'number' && Number.isFinite(v)) return Math.max(0, Math.trunc(v));
  if (typeof v === 'string' && v.trim() !== '' && Number.isFinite(Number(v))) {
    return Math.max(0, Math.trunc(Number(v)));
  }
  return null;
}

function countsFromStatus(status: Record<string, unknown> | null | undefined): DiscoveryCounts | null {
  if (!status || typeof status.counts !== 'object' || status.counts == null) return null;
  const c = asRecord(status.counts);
  return {
    logs: countOrNull(c.logs),
    crashes: countOrNull(c.crashes),
    jars: countOrNull(c.jars),
    active_issues: countOrNull(c.active_issues),
  };
}

function DiscoveryCountTiles({
  counts,
  pulse,
}: {
  counts: DiscoveryCounts;
  pulse?: boolean;
}): JSX.Element {
  return (
    <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
      {COUNT_TILES.map((tile) => {
        const value = counts[tile.key];
        return (
          <div
            key={tile.key}
            className={cn(
              'border border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-3 text-center',
              pulse && value != null && value > 0 && 'ring-1 ring-primary/25',
            )}
          >
            <p className="font-mono text-lg font-bold tabular-nums text-foreground">
              {value == null ? '—' : value}
            </p>
            <span className="wt-meta text-muted-foreground text-[0.68rem]">{tile.label}</span>
          </div>
        );
      })}
    </div>
  );
}

export type OnboardingDiscoveryStepProps = {
  discovery: DiscoveryFlag | undefined;
  running: boolean;
  onStatus: (patch: { discovery?: DiscoveryFlag; running?: boolean }) => void;
};

export function OnboardingDiscoveryStep({
  discovery,
  running,
  onStatus,
}: OnboardingDiscoveryStepProps): JSX.Element {
  const queryClient = useQueryClient();
  const [discoveryStatus, setDiscoveryStatus] = useState<Record<string, unknown> | null>(null);
  const [discoveryError, setDiscoveryError] = useState('');
  const [polling, setPolling] = useState(false);
  const pollStartedAtRef = useRef<number | null>(null);
  const onStatusRef = useRef(onStatus);
  const discoveryRef = useRef(discovery);
  onStatusRef.current = onStatus;
  discoveryRef.current = discovery;

  const invalidateAfterDiscovery = useCallback(() => {
    for (const queryKey of [keys.facts, keys.opsCache, keys.live, keys.overviewMeta] as const) {
      void queryClient.invalidateQueries({ queryKey });
    }
  }, [queryClient]);

  const applyTerminalStatus = useCallback(
    (status: Record<string, unknown>) => {
      if (status.success === true) {
        onStatusRef.current({ discovery: 'ok', running: false });
        if (discoveryRef.current !== 'ok') {
          patchSetupWizard({ discovery: 'ok' });
          invalidateAfterDiscovery();
        }
        setPolling(false);
        pollStartedAtRef.current = null;
        return true;
      }
      if (status.success === false || status.error) {
        onStatusRef.current({ discovery: 'failed', running: false });
        patchSetupWizard({ discovery: 'failed' });
        setDiscoveryError(str(status.error || status.message, 'Discovery finished with errors.'));
        setPolling(false);
        pollStartedAtRef.current = null;
        return true;
      }
      return false;
    },
    [invalidateAfterDiscovery],
  );

  const joinPoll = useCallback(() => {
    pollStartedAtRef.current = pollStartedAtRef.current ?? Date.now();
    onStatusRef.current({ discovery: 'pending', running: true });
    setPolling(true);
  }, []);

  const startDiscovery = useCallback(async () => {
    setDiscoveryError('');
    onStatusRef.current({ discovery: 'pending', running: true });
    patchSetupWizard({ discovery: 'pending' });
    pollStartedAtRef.current = Date.now();
    try {
      await api.discoveryStart();
    } catch (err) {
      const msg = err instanceof Error ? err.message : 'Could not start.';
      if (!/409|already_running|already running/i.test(msg)) {
        onStatusRef.current({ discovery: 'failed', running: false });
        patchSetupWizard({ discovery: 'failed' });
        setDiscoveryError(msg);
        pollStartedAtRef.current = null;
        return;
      }
    }
    setPolling(true);
  }, []);

  useEffect(() => {
    let cancelled = false;
    void (async () => {
      try {
        const status = asRecord(await api.discoveryStatus());
        if (cancelled) return;
        setDiscoveryStatus(status);

        if (status.running === true) {
          joinPoll();
          return;
        }

        if (applyTerminalStatus(status)) return;

        if (discoveryRef.current === 'pending') {
          pollStartedAtRef.current = Date.now();
          onStatusRef.current({ discovery: 'pending', running: true });
          try {
            await api.discoveryStart();
          } catch (err) {
            const msg = err instanceof Error ? err.message : 'Could not start.';
            if (!/409|already_running|already running/i.test(msg)) {
              onStatusRef.current({ discovery: 'failed', running: false });
              patchSetupWizard({ discovery: 'failed' });
              setDiscoveryError(msg);
              pollStartedAtRef.current = null;
              return;
            }
          }
          if (!cancelled) setPolling(true);
        }
      } catch {
        if (cancelled) return;
        if (discoveryRef.current === 'pending') joinPoll();
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [applyTerminalStatus, joinPoll]);

  useEffect(() => {
    if (!polling) return;
    let cancelled = false;
    const startedAt = pollStartedAtRef.current ?? Date.now();
    pollStartedAtRef.current = startedAt;

    const tick = async () => {
      if (cancelled) return;
      if (Date.now() - startedAt >= DISCOVERY_TIMEOUT_MS) {
        onStatusRef.current({ discovery: 'failed', running: false });
        patchSetupWizard({ discovery: 'failed' });
        setDiscoveryError('Timed out.');
        setPolling(false);
        pollStartedAtRef.current = null;
        return;
      }
      try {
        const status = asRecord(await api.discoveryStatus());
        if (cancelled) return;
        setDiscoveryStatus(status);
        if (status.running === true) {
          onStatusRef.current({ running: true });
          return;
        }
        if (applyTerminalStatus(status)) return;
      } catch (err) {
        if (cancelled) return;
        onStatusRef.current({ discovery: 'failed', running: false });
        patchSetupWizard({ discovery: 'failed' });
        setDiscoveryError(err instanceof Error ? err.message : 'Status failed.');
        setPolling(false);
        pollStartedAtRef.current = null;
      }
    };

    void tick();
    const id = window.setInterval(() => void tick(), DISCOVERY_POLL_MS);
    return () => {
      cancelled = true;
      window.clearInterval(id);
    };
  }, [polling, applyTerminalStatus]);

  const stages = discoveryStagesFromStatus(discoveryStatus);
  const counts = countsFromStatus(discoveryStatus);
  const showRunning = running || polling || discoveryStatus?.running === true;
  const showCountTiles = counts != null || showRunning || discovery === 'ok';
  const countValues: DiscoveryCounts = counts ?? {
    logs: null,
    crashes: null,
    jars: null,
    active_issues: null,
  };

  return (
    <div className="space-y-4">
      <div>
        <span className="wt-meta text-primary font-bold">Initial check</span>
        <h2 className="mt-1 wt-display text-xl">First baseline</h2>
      </div>
      <p className="font-mono text-xs text-muted-foreground leading-relaxed">
        WatchTower reads logs, crashes, mods, and host metrics for a first baseline. Not a grade.
      </p>
      {showCountTiles ? (
        <DiscoveryCountTiles counts={countValues} pulse={showRunning} />
      ) : null}
      {stages.length > 0 ? (
        <Plate className="p-4 bg-[color:var(--wt-bg0)]">
          <ul className="space-y-1.5 font-mono text-xs">
            {stages.map((row) => (
              <li
                key={row.id}
                className={cn(
                  'flex items-center gap-2',
                  row.state === 'done' && 'text-[color:var(--wt-ok)]',
                  row.state === 'current' && 'font-semibold text-foreground',
                  row.state === 'pending' && 'text-muted-foreground',
                )}
              >
                {row.state === 'done' ? (
                  <CheckCircle2 size={14} className="shrink-0" />
                ) : (
                  <span
                    className={cn(
                      'h-1.5 w-1.5 shrink-0 rounded-full',
                      row.state === 'current' ? 'bg-primary' : 'bg-border',
                    )}
                  />
                )}
                {row.label}
              </li>
            ))}
          </ul>
        </Plate>
      ) : null}
      {discovery === 'ok' ? (
        <p className="flex items-center gap-2 font-mono text-xs text-[color:var(--wt-ok)]">
          <CheckCircle2 size={15} />
          Baseline is ready
        </p>
      ) : null}
      {discoveryError ? (
        <p className="font-mono text-xs text-[color:var(--wt-danger)]">{discoveryError}</p>
      ) : null}
      {discovery !== 'ok' && !showRunning ? (
        <MetaButton type="button" onClick={() => void startDiscovery()} className="text-xs py-2">
          {discovery === 'failed' ? 'Retry' : 'Run initial check'}
        </MetaButton>
      ) : null}
    </div>
  );
}
