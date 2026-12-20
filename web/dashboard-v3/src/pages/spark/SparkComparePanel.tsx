import { useEffect, useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { getJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import { Button } from '../../kit/Button';
import { EmptyState, ErrorState, LoadingState } from '../../kit/States';
import { Table, type Column } from '../../kit/Table';
import { Tag } from '../../kit/Tag';
import type { WireSparkCompare } from './compareTypes';
import { buildSparkCompareView, type SparkProfileListItem } from './view';

type Props = {
  enabled: boolean;
  targetPath: string;
  profiles: SparkProfileListItem[];
  timeZone?: string;
};

type SourceDeltaRow = {
  sourceId: string;
  baselineText: string;
  targetText: string;
  deltaText: string;
};

type ConfigDeltaRow = {
  key: string;
  baselineText: string;
  targetText: string;
};

const SOURCE_COLS: Column<SourceDeltaRow>[] = [
  { key: 'source', header: 'Mod or source', render: (r) => r.sourceId },
  { key: 'base', header: 'Baseline', numeric: true, render: (r) => r.baselineText },
  { key: 'target', header: 'Current', numeric: true, render: (r) => r.targetText },
  { key: 'delta', header: 'Change', numeric: true, render: (r) => r.deltaText },
];

const CONFIG_COLS: Column<ConfigDeltaRow>[] = [
  { key: 'key', header: 'Setting', render: (r) => r.key },
  { key: 'base', header: 'Baseline', render: (r) => r.baselineText },
  { key: 'target', header: 'Current', render: (r) => r.targetText },
];

export function SparkComparePanel({ enabled, targetPath, profiles, timeZone }: Props) {
  const alternatives = useMemo(
    () => profiles.filter((p) => p.ready && p.sourcePath !== targetPath),
    [profiles, targetPath],
  );
  const [baselinePath, setBaselinePath] = useState<string>(() => alternatives[0]?.sourcePath ?? '');

  useEffect(() => {
    if (!alternatives.length) {
      setBaselinePath('');
      return;
    }
    if (!alternatives.some((a) => a.sourcePath === baselinePath)) {
      setBaselinePath(alternatives[0]!.sourcePath);
    }
  }, [alternatives, baselinePath]);

  const canQuery = enabled && Boolean(baselinePath) && Boolean(targetPath) && baselinePath !== targetPath;
  const compareQ = useQuery({
    queryKey: KEYS.sparkCompare(baselinePath, targetPath),
    queryFn: () =>
      getJson<WireSparkCompare>('/api/spark/compare', {
        baseline: baselinePath,
        target: targetPath,
      }),
    enabled: canQuery,
    retry: false,
  });

  const vm = useMemo(() => buildSparkCompareView(compareQ.data, timeZone), [compareQ.data, timeZone]);

  if (alternatives.length === 0) {
    return (
      <EmptyState title="No other profile yet">
        Capture, import, or upload a second ready profile to compare against this one.
      </EmptyState>
    );
  }

  return (
    <div className="sp-work-body" style={{ padding: 0 }}>
      <div className="sp-cmp-picker">
        <label htmlFor="sp-compare-baseline">Baseline profile</label>
        <select
          id="sp-compare-baseline"
          className="sp-select"
          value={baselinePath}
          onChange={(e) => setBaselinePath(e.target.value)}
        >
          {alternatives.map((alt) => (
            <option key={alt.sourcePath} value={alt.sourcePath}>
              {alt.sourceFile} ({alt.when})
            </option>
          ))}
        </select>
      </div>

      {compareQ.isPending && canQuery ? <LoadingState what="profile comparison" /> : null}

      {compareQ.isError ? (
        <ErrorState
          error={compareQ.error}
          action={
            <Button kind="ghost" small onClick={() => void compareQ.refetch()}>
              Try again
            </Button>
          }
        />
      ) : null}

      {vm.ready ? (
        <>
          <div className="sp-evidence-grid">
            <div>
              <div className="sp-evidence-k">Compatibility</div>
              <div className="sp-evidence-v" style={{ marginTop: 6 }}>
                <Tag tone={vm.compatibilityTone}>{vm.compatibilityStatus}</Tag>
              </div>
              {vm.warnings.length > 0 ? (
                <ul className="sp-meta-lines" style={{ paddingLeft: 18 }}>
                  {vm.warnings.map((w) => (
                    <li key={w}>{w}</li>
                  ))}
                </ul>
              ) : null}
            </div>
            <div>
              <div className="sp-evidence-k">Compared captures</div>
              <div className="sp-evidence-v">Baseline: {vm.baselineLabel}</div>
              <div className="sp-evidence-v">Current: {vm.targetLabel}</div>
            </div>
          </div>

          <div>
            <h3 className="sp-sec-title">Metric changes</h3>
            <div className="sp-cmp-deltas">
              {vm.metricDeltas.map((m) => (
                <div key={m.id} className="sp-cmp-tile">
                  <div className="k-vital-label">{m.label}</div>
                  <div className="sp-mono" style={{ fontSize: 20, fontWeight: 600, marginTop: 4 }}>
                    {m.deltaText}
                  </div>
                  <div className="k-vital-note">
                    {m.baselineText} to {m.targetText}
                  </div>
                </div>
              ))}
            </div>
          </div>

          <div>
            <h3 className="sp-sec-title">Mod share changes (own code %)</h3>
            {vm.sourceDeltas.length > 0 ? (
              <Table
                caption="Own code share changes between baseline and current profile"
                columns={SOURCE_COLS}
                rows={vm.sourceDeltas}
                rowKey={(r) => r.sourceId}
              />
            ) : (
              <p className="sp-sec-note">No mod share changes reported.</p>
            )}
          </div>

          <div>
            <h3 className="sp-sec-title">Changed settings</h3>
            {vm.configDeltas.length > 0 ? (
              <Table
                caption="server.properties differences between baseline and current profile"
                columns={CONFIG_COLS}
                rows={vm.configDeltas}
                rowKey={(r) => r.key}
              />
            ) : (
              <p className="sp-sec-note">No server.properties differences recorded.</p>
            )}
          </div>
        </>
      ) : null}
    </div>
  );
}
