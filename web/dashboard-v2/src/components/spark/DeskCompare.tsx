import { useEffect, useState, type ReactNode } from 'react';
import { useQueries } from '@tanstack/react-query';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import { DeskBarChart } from '../charts';
import { cn } from '@/lib/utils';
import {
  COMPARE_BAR_COLORS,
  COMPARE_OTHER_CAP,
  compareDeltaTone,
  mergeCompareConfigColumns,
  modOwnPctSeries,
  shortProfileLabel,
  toggleCompareOther,
} from '@/features/spark/desk-spark-jobs';
import {
  array,
  profileCompatibility,
  firstValue,
  numeric,
  record,
  sources,
  text,
  unwrapProfile,
  type SparkSummary,
  type UnknownRecord,
} from '@/features/spark/model';
import { DeskSparkFrame } from './DeskSparkFrame';

function comparisonMetric(profile: UnknownRecord, id: string): number {
  const context = record(profile.context);
  if (id === 'tps') return numeric(context.tps_1m ?? context.tps, NaN);
  if (id === 'mspt') return numeric(context.mspt_p95_1m ?? context.mspt_p95, NaN);
  if (id === 'players') return numeric(context.players, NaN);
  if (id === 'entities') return numeric(context.world_entities ?? context.entities, NaN);
  return numeric(
    firstValue(profile, [['window', 'duration_sec'], ['duration_sec'], ['duration_seconds']]),
    NaN,
  );
}

function formatMetricValue(id: string, value: number): string {
  if (id === 'mspt') return `${value.toFixed(2)} ms`;
  if (id === 'tps') return value.toFixed(2);
  if (id === 'duration') return `${value.toFixed(1)}s`;
  return Number.isFinite(value) ? String(Math.round(value)) : '—';
}

function formatDelta(id: string, delta: number): string {
  const sign = delta > 0 ? '+' : '';
  if (id === 'mspt') return `${sign}${delta.toFixed(2)} ms`;
  return `${sign}${delta.toFixed(1)}`;
}

const METRIC_ROWS = [
  { id: 'tps', label: 'TPS', lowerBetter: false },
  { id: 'mspt', label: 'Slow ticks (p95)', lowerBetter: true },
  { id: 'players', label: 'Players', lowerBetter: false },
  { id: 'entities', label: 'Entities', lowerBetter: true },
  { id: 'duration', label: 'Duration', lowerBetter: false },
] as const;

function compareBarDomain(metricId: string, values: number[]): [number, number] {
  if (metricId === 'tps') return [18, 20.1];
  const max = Math.max(0, ...values.filter((value) => Number.isFinite(value)));
  if (metricId === 'mspt') return [0, Math.max(60, Math.ceil(max * 1.1))];
  return [0, max > 0 ? Math.ceil(max * 1.1) : 1];
}

function configPack(data: unknown): Array<{ key: string; baseline: string; target: string }> {
  return array<UnknownRecord>(record(data).config_deltas)
    .map((row) => ({
      key: text(row.key),
      baseline: text(row.baseline, '—'),
      target: text(row.target, '—'),
    }))
    .filter((row) => row.key);
}

export function DeskCompare({
  profile,
  currentPath,
  profiles,
}: {
  profile: UnknownRecord;
  currentPath: string;
  profiles: SparkSummary[];
}) {
  const alternatives = profiles.filter(
    (item) => item.sourcePath !== currentPath && item.status === 'ready',
  );
  const readyKey = alternatives.map((item) => item.sourcePath).join('|');
  const [otherPaths, setOtherPaths] = useState<string[]>(() =>
    alternatives[0]?.sourcePath ? [alternatives[0].sourcePath] : [],
  );

  useEffect(() => {
    const ready = new Set(readyKey ? readyKey.split('|') : []);
    setOtherPaths((prev) => {
      const kept = prev.filter((path) => ready.has(path));
      if (kept.length) return kept;
      const first = readyKey.split('|')[0];
      return first ? [first] : [];
    });
  }, [readyKey]);

  const otherProfileQs = useQueries({
    queries: otherPaths.map((path) => ({
      queryKey: keys.sparkProfile(path),
      queryFn: () => api.sparkProfile(path),
      enabled: Boolean(path),
      retry: false as const,
    })),
  });
  const compareQs = useQueries({
    queries: otherPaths.map((path) => ({
      queryKey: keys.sparkCompare(path, currentPath),
      queryFn: () => api.compareSparkProfiles(path, currentPath),
      enabled: Boolean(path),
      retry: false as const,
    })),
  });

  const entries = otherPaths.map((path, index) => {
    const alt = alternatives.find((item) => item.sourcePath === path);
    return {
      path,
      label: shortProfileLabel(alt?.sourceFile || path),
      profileQ: otherProfileQs[index],
      compareQ: compareQs[index],
    };
  });

  const profileSuccess = entries.filter((entry) => entry.profileQ.isSuccess);
  const loadedOthers = profileSuccess.map((entry) => unwrapProfile(entry.profileQ.data));
  const labels = [
    'Current',
    ...profileSuccess.map((entry) => entry.label),
  ];
  const compareSuccess = profileSuccess.filter((entry) => entry.compareQ.isSuccess);
  const configLabels = ['Current', ...compareSuccess.map((entry) => entry.label)];
  const configRows = mergeCompareConfigColumns(
    compareSuccess.map((entry) => configPack(entry.compareQ.data)),
  );
  const modSeries = loadedOthers.length
    ? modOwnPctSeries(sources(profile), loadedOthers.map((other) => sources(other)))
    : [];

  const anyLoading =
    otherProfileQs.some((query) => query.isLoading) || compareQs.some((query) => query.isLoading);

  const compatLines = profileSuccess.map((entry) => {
    const other = unwrapProfile(entry.profileQ.data);
    const comparison = record(entry.compareQ.data);
    const serverWarnings = array<unknown>(comparison.warnings)
      .map((value) => text(value))
      .filter(Boolean);
    const localCompatibility = profileCompatibility(profile, other);
    const warnings = serverWarnings.length ? serverWarnings : localCompatibility;
    const compatible =
      comparison.compatible !== false &&
      !localCompatibility.some(
        (warning) => warning.startsWith('Capture mode') || warning.startsWith('Thread scope'),
      );
    if (!compatible) return `${entry.label}: Not comparable: ${warnings.join(' · ')}`;
    if (warnings.length) return `${entry.label}: Compatible with caveats: ${warnings.join(' · ')}`;
    return `${entry.label}: These captures look comparable`;
  });

  const profileErrors = entries.filter((entry) => entry.profileQ.isError);
  const compareErrors = entries.filter(
    (entry) => entry.profileQ.isSuccess && entry.compareQ.isError,
  );

  if (!alternatives.length) {
    return (
      <DeskSparkFrame
        eyebrow="Compare captures"
        title="No other profile yet"
        summary="Add another successful capture first"
        main={
          <p className="m-0 font-mono text-xs text-muted-foreground">
            Need at least two ready captures.
          </p>
        }
      />
    );
  }

  const asideParts: ReactNode[] = [];

  if (modSeries.length) {
    asideParts.push(
      <div key="mods">
        <p className="m-0 font-heading text-sm font-bold text-foreground">How mods changed</p>
        <p className="m-0 mt-1 font-mono text-xs text-muted-foreground">
          Each mod&apos;s own-code % across selected captures.
        </p>
        <div className="mt-4 flex flex-col gap-4">
          {modSeries.map((row) => (
            <div key={row.id}>
              <p className="m-0 font-mono text-xs font-semibold text-foreground">{row.label}</p>
              <DeskBarChart
                className="mt-2"
                data={labels.map((name, index) => ({
                  name,
                  value: row.values[index] ?? 0,
                }))}
                unit=" %"
                domain={[0, 100]}
                height={120}
                showLegend
                colors={[...COMPARE_BAR_COLORS].slice(0, labels.length)}
              />
            </div>
          ))}
        </div>
      </div>,
    );
  }

  if (configRows.length) {
    asideParts.push(
      <div key="config" className={modSeries.length ? 'mt-6' : undefined}>
        <p className="m-0 font-heading text-sm font-bold text-foreground">Settings that changed</p>
        <div className="mt-3 flex flex-col gap-2">
          {configRows.map((row) => (
            <div
              key={row.key}
              className="border border-border bg-[color:var(--wt-bg0)] px-2.5 py-2"
            >
              <p className="m-0 font-mono text-[10px] uppercase text-muted-foreground">{row.key}</p>
              <p className="m-0 mt-1 font-mono text-xs text-foreground">
                {configLabels[0]}: {row.current}
              </p>
              {row.others.map((value, index) => (
                <p key={`${row.key}-${index}`} className="m-0 mt-1 font-mono text-xs text-foreground">
                  {configLabels[index + 1]}: {value}
                </p>
              ))}
            </div>
          ))}
        </div>
      </div>,
    );
  }

  return (
    <DeskSparkFrame
      eyebrow="Compare captures"
      title="Compare captures"
      summary="We check that both profiles used a similar capture mode before you trust the differences."
      action={
        <div className="flex flex-col gap-2" aria-label="Other captures">
          {alternatives.map((item) => {
            const on = otherPaths.includes(item.sourcePath);
            const disabled = !on && otherPaths.length >= COMPARE_OTHER_CAP;
            return (
              <label key={item.sourcePath} className="flex items-center gap-2 font-mono text-xs">
                <input
                  type="checkbox"
                  checked={on}
                  disabled={disabled}
                  onChange={() =>
                    setOtherPaths((prev) => toggleCompareOther(prev, item.sourcePath))
                  }
                />
                {shortProfileLabel(item.sourceFile)}
              </label>
            );
          })}
        </div>
      }
      status={
        compatLines.length ? (
          <div className="flex flex-col gap-1">
            {compatLines.map((line) => (
              <p key={line} className="m-0 font-mono text-[10px] leading-relaxed text-muted-foreground">
                {line}
              </p>
            ))}
          </div>
        ) : null
      }
      main={
        <div className="flex flex-col gap-4">
          {anyLoading ? (
            <p className="m-0 font-mono text-xs text-muted-foreground">Loading comparison…</p>
          ) : null}

          {profileErrors.map((entry) => (
            <div key={entry.path}>
              <p className="m-0 font-heading text-sm font-bold text-foreground">
                Couldn&apos;t load {entry.label}
              </p>
              <p className="m-0 mt-1 font-mono text-xs text-muted-foreground">
                {entry.profileQ.error instanceof Error
                  ? entry.profileQ.error.message
                  : String(entry.profileQ.error)}
              </p>
            </div>
          ))}

          {compareErrors.map((entry) => (
            <div key={entry.path}>
              <p className="m-0 font-heading text-sm font-bold text-foreground">
                Couldn&apos;t compare {entry.label}
              </p>
              <p className="m-0 mt-1 font-mono text-xs text-muted-foreground">
                {entry.compareQ.error instanceof Error
                  ? entry.compareQ.error.message
                  : String(entry.compareQ.error)}
              </p>
            </div>
          ))}

          {!anyLoading && profileSuccess.length
            ? METRIC_ROWS.map((metric) => {
                const values = [
                  comparisonMetric(profile, metric.id),
                  ...loadedOthers.map((other) => comparisonMetric(other, metric.id)),
                ];
                const bars = values.every((value) => Number.isFinite(value))
                  ? labels.map((name, index) => ({ name, value: values[index] ?? 0 }))
                  : null;
                return (
                  <div key={metric.id} className="mb-6">
                    <p className="m-0 font-mono text-[10px] uppercase text-muted-foreground">
                      {metric.label}
                    </p>
                    <div className="mt-2 flex flex-wrap gap-4">
                      {labels.map((name, index) => {
                        const value = values[index] ?? NaN;
                        const tone =
                          index === 0
                            ? undefined
                            : compareDeltaTone(values[0] ?? 0, value, metric.lowerBetter);
                        return (
                          <div key={name}>
                            <p className="m-0 font-mono text-[10px] uppercase text-muted-foreground">
                              {name}
                            </p>
                            <p className="m-0 font-mono text-3xl font-semibold tabular-nums">
                              {formatMetricValue(metric.id, value)}
                            </p>
                            {index > 0 && Number.isFinite(values[0]) && Number.isFinite(value) ? (
                              <p
                                className={cn(
                                  'm-0 mt-1 font-mono text-xs',
                                  tone === 'better' && 'text-[color:var(--wt-ok)]',
                                  tone === 'worse' && 'text-[color:var(--wt-danger)]',
                                  tone === 'same' && 'text-muted-foreground',
                                )}
                              >
                                Δ {formatDelta(metric.id, (values[0] ?? 0) - value)}
                              </p>
                            ) : null}
                          </div>
                        );
                      })}
                    </div>
                    {bars ? (
                      <DeskBarChart
                        className="mt-3"
                        data={bars}
                        height={140}
                        unit={metric.id === 'mspt' ? ' ms' : metric.id === 'tps' ? ' TPS' : ''}
                        domain={compareBarDomain(metric.id, values)}
                        showLegend
                        colors={[...COMPARE_BAR_COLORS].slice(0, bars.length)}
                      />
                    ) : null}
                  </div>
                );
              })
            : null}
        </div>
      }
      aside={asideParts.length ? <div>{asideParts}</div> : undefined}
    />
  );
}
