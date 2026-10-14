import { useMemo } from 'react';
import { useQuery } from '@tanstack/react-query';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import { Badge } from '@/components/ui/badge';
import {
  Card,
  CardAction,
  CardDescription,
  CardFooter,
  CardHeader,
  CardTitle,
} from '@/components/ui/card';
import { toneColor } from './charts';
import { type Tone } from '../fixtures';
import NumberFlow from '@number-flow/react';
import { useCountUp, usePrefersReducedMotion } from '@/ui/motion';

type VitalData = {
  key: string;
  label: string;
  value: string;
  unit: string;
  tone: Tone;
  hint: string;
};

function VitalItem({ v, idx }: { v: VitalData; idx: number }) {
  const reduced = usePrefersReducedMotion();
  const numVal = parseFloat(String(v.value));
  const isNumeric = !isNaN(numVal);
  const animatedVal = useCountUp(isNumeric ? numVal : 0, 400, 0);

  return (
    <Card
      key={v.key}
      className={`@container/card rounded-none p-3 md:p-3.5 ring-0 transition-colors hover:bg-muted/20 ${!reduced ? 'wt-powerup' : ''}`}
      style={reduced ? undefined : { animationDelay: `${idx * 40}ms` }}
    >
      <CardHeader className="p-0 gap-1">
        <div className="flex items-center justify-between gap-2">
          <CardDescription className="wt-meta text-[0.6875rem] text-muted-foreground">{v.label}</CardDescription>
          <CardAction>
            <Badge
              variant="outline"
              className="wt-meta py-0 px-1.5 text-[0.6rem] capitalize border-border/80 flex items-center gap-1"
              style={{ color: toneColor(v.tone as Tone) }}
            >
              <span
                className="h-1 w-1 rounded-full wt-beacon shrink-0"
                style={{ backgroundColor: toneColor(v.tone as Tone) }}
              />
              {v.tone === 'default' ? 'steady' : v.tone}
            </Badge>
          </CardAction>
        </div>
        <CardTitle
          className="font-mono text-xl font-medium tabular-nums @[220px]/card:text-2xl mt-0.5"
          style={{ color: toneColor(v.tone as Tone) }}
        >
          {isNumeric && !reduced ? (
            <NumberFlow value={Number.isInteger(numVal) ? Math.round(animatedVal) : parseFloat(animatedVal.toFixed(1))} />
          ) : (
            v.value
          )}
          {v.unit ? (
            <span className="ml-1 text-xs text-muted-foreground font-normal">{v.unit}</span>
          ) : null}
        </CardTitle>
      </CardHeader>
      <CardFooter className="p-0 mt-1 flex-col items-start gap-0.5 text-xs">
        <p className="m-0 text-[0.6875rem] text-muted-foreground/90">{v.hint}</p>
      </CardFooter>
    </Card>
  );
}

/**
 * At-a-glance live instruments bound to live telemetry data.
 */
export function OverviewVitals() {
  const liveQ = useQuery({ queryKey: keys.live, queryFn: api.live, refetchInterval: 5_000, retry: false });

  const vitals = useMemo<VitalData[]>(() => {
    const noData = liveQ.isError || !liveQ.isSuccess;
    const latest = noData
      ? {}
      : ((liveQ.data as Record<string, any>)?.latest ?? {});

    const tpsVal = latest.tps != null ? Number(latest.tps).toFixed(1) : '';
    const tpsNum = tpsVal !== '' ? Number(latest.tps) : null;

    const msptVal = latest.mspt != null ? String(Math.round(Number(latest.mspt))) : '';
    const msptNum = msptVal !== '' ? Number(latest.mspt) : null;

    const heapUsedMb = latest.heap_mb?.used;
    const heapMaxMb = latest.heap_mb?.max;
    const heapVal =
      heapMaxMb != null && heapUsedMb != null
        ? String(Math.round((heapUsedMb / heapMaxMb) * 100))
        : '';
    const heapPct = heapVal !== '' ? Number(heapVal) : null;

    const diskVal =
      latest.disk_use_pct != null ? String(Math.round(Number(latest.disk_use_pct))) : '';
    const diskPct = diskVal !== '' ? Number(latest.disk_use_pct) : null;

    const heapHint =
      heapMaxMb != null && heapUsedMb != null
        ? `${(heapUsedMb / 1024).toFixed(1)} / ${(heapMaxMb / 1024).toFixed(1)} GB`
        : '';

    return [
      {
        key: 'tps',
        label: 'TPS',
        value: tpsVal,
        unit: '',
        tone:
          tpsNum != null
            ? tpsNum >= 19.5
              ? 'ok'
              : tpsNum >= 18.0
                ? 'warn'
                : 'danger'
            : 'default',
        hint: 'Target 20.0 · Game loop healthy',
      },
      {
        key: 'mspt',
        label: 'MSPT',
        value: msptVal,
        unit: 'ms',
        tone:
          msptNum != null
            ? msptNum <= 40
              ? 'ok'
              : msptNum <= 50
                ? 'warn'
                : 'danger'
            : 'default',
        hint: 'Budget 50.0ms · Tick headroom',
      },
      {
        key: 'heap',
        label: 'Heap',
        value: heapVal,
        unit: '%',
        tone: heapPct != null && heapPct > 85 ? 'warn' : 'default',
        hint: heapHint,
      },
      {
        key: 'disk',
        label: 'Disk',
        value: diskVal,
        unit: '%',
        tone:
          diskPct != null
            ? diskPct > 85
              ? 'danger'
              : diskPct > 70
                ? 'warn'
                : 'ok'
            : 'default',
        hint: 'Host disk use',
      },
    ];
  }, [liveQ.isError, liveQ.isSuccess, liveQ.data]);

  return (
    <div className="grid grid-cols-2 gap-px bg-border *:bg-card xl:grid-cols-4">
      {vitals.map((v, idx) => (
        <VitalItem key={v.key} v={v} idx={idx} />
      ))}
    </div>
  );
}

