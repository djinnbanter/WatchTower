import { useEffect, useMemo, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Link } from 'wouter';
import { navigate, useSearch } from 'wouter/use-browser-location';
import { getJson, postJson } from '../../api/client';
import { afterInsightsWrite, KEYS } from '../../api/keys';
import type {
  WireConfigAudit,
  WireLive,
  WireOpsCache,
  WirePerformanceDashboard,
  WirePerformanceRollups,
  WireRulebookLimits,
  WireWeeklyDigest,
} from '../../api/wire.gen';
import { hrefFor, insightsParams, type InsightsView } from '../../app/pages';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { errorText } from '../../kit/format';
import { Segmented } from '../../kit/Segmented';
import { ErrorPanel } from '../../kit/ErrorPanel';
import { PageSkeleton } from '../../kit/Skeleton';
import { EmptyState } from '../../kit/States';
import { Tabs } from '../../kit/Tabs';
import { Tag } from '../../kit/Tag';
import { useToast } from '../../kit/Toast';
import { Card, KpiBand, WordTag } from './Card';
import { DayBarChart } from './DayBars';
import { answerFor, baselineBoard, boardKpis, buildDayBoardCharts, dayTableRows } from './boardView';
import { InsightsIncidents } from './InsightsIncidents';
import { InsightsLoad, InsightsSchedule } from './InsightsLoad';
import { InsightsConfigsPanel, InsightsDigestPanel } from './InsightsConfigsDigest';
import { InsightsWorld } from './InsightsWorld';
import {
  OMIT_HEAP_STORAGE_KEY,
  buildInsightsView,
  windowToggleState,
  historyBanner,
  buildLoadCsv,
} from './view';
import './insights.css';

const INSIGHTS_TABS: Array<{ id: InsightsView; label: string }> = [
  { id: 'overview', label: 'Overview' },
  { id: 'incidents', label: 'Incidents' },
  { id: 'load', label: 'Load' },
  { id: 'schedule', label: 'Schedule' },
  { id: 'world', label: 'World' },
  { id: 'configs', label: 'Settings and Java flags' },
  { id: 'digest', label: 'Digest' },
];

function readOmitHeap(): boolean {
  try {
    return window.localStorage.getItem(OMIT_HEAP_STORAGE_KEY) === '1';
  } catch {
    return false;
  }
}

function writeOmitHeap(val: boolean): void {
  try {
    window.localStorage.setItem(OMIT_HEAP_STORAGE_KEY, val ? '1' : '0');
  } catch {
    // Ignore storage quota / private mode failures.
  }
}

function triggerCsvDownload(csvText: string, filename: string): void {
  const blob = new Blob([csvText], { type: 'text/csv;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  URL.revokeObjectURL(url);
}

export default function InsightsPage() {
  const search = useSearch();
  const { view, window: windowRange } = insightsParams(search);
  const { session } = useSession();
  const qc = useQueryClient();
  const toast = useToast();

  const canWrite = Boolean(session?.can_write);
  const windowToggle = windowToggleState(view);

  const [selectedDimId, setSelectedDimId] = useState<string | undefined>(undefined);
  const [worldQuery, setWorldQuery] = useState('');
  const [omitHeapFlags, setOmitHeapFlags] = useState<boolean>(() => readOmitHeap());
  const [configFilter, setConfigFilter] = useState<'all' | 'consider' | 'fine'>('all');
  const [configQuery, setConfigQuery] = useState('');
  const [baselineBusy, setBaselineBusy] = useState(false);
  const [baselineErr, setBaselineErr] = useState<string | null>(null);
  const [digestBusy, setDigestBusy] = useState(false);
  const [digestErr, setDigestErr] = useState<string | null>(null);

  useEffect(() => {
    document.title = 'Insights, WatchTower';
  }, []);

  const dashQ = useQuery({
    queryKey: KEYS.performanceDashboard(windowRange),
    queryFn: () => getJson<WirePerformanceDashboard>('/api/performance/dashboard', { window: windowRange }),
  });

  // The same 336 h rollups feed the World tab and the "not enough history yet" banner on every tab.
  const rollupsQ = useQuery({
    queryKey: KEYS.performanceRollups(336),
    queryFn: () => getJson<WirePerformanceRollups>('/api/performance/rollups', { hours: '336' }),
  });

  const opsQ = useQuery({
    queryKey: KEYS.opsCache,
    queryFn: () => getJson<WireOpsCache>('/api/ops-cache'),
    staleTime: 10_000,
  });

  const digestQ = useQuery({
    queryKey: KEYS.weeklyDigest,
    queryFn: () => getJson<WireWeeklyDigest>('/api/weekly-digest'),
    staleTime: 30_000,
  });

  const liveQ = useQuery({
    queryKey: KEYS.live,
    queryFn: () => getJson<WireLive>('/api/live'),
  });

  const configAuditQ = useQuery({
    queryKey: KEYS.configAudit,
    queryFn: () => getJson<WireConfigAudit>('/api/config-audit'),
  });

  const limitsQ = useQuery({
    queryKey: KEYS.rulebookLimits,
    queryFn: () => getJson<WireRulebookLimits>('/api/rulebook/limits'),
    retry: false,
  });

  const vm = useMemo(
    () =>
      buildInsightsView(
        {
          dash: dashQ.data,
          rollups: rollupsQ.data,
          ops: opsQ.data,
          digest: digestQ.data,
          live: liveQ.data,
          configAudit: configAuditQ.data,
          limits: limitsQ.data,
          windowRange,
          selectedDimId,
          omitHeapFlags,
          configFilter,
          configQuery,
          worldQuery,
        },
        session?.ui_timezone,
      ),
    [
      dashQ.data,
      rollupsQ.data,
      opsQ.data,
      digestQ.data,
      liveQ.data,
      configAuditQ.data,
      limitsQ.data,
      windowRange,
      selectedDimId,
      omitHeapFlags,
      configFilter,
      configQuery,
      worldQuery,
      session?.ui_timezone,
    ],
  );

  const goTab = (next: string) => {
    const id = next as InsightsView;
    // Keep the chosen look-back in the URL through tabs that ignore it, so coming back to Load keeps 30 days.
    const extra: Record<string, string> = { view: id, window: windowRange };
    navigate(hrefFor('insights', extra));
  };

  const goWindow = (next: string) => {
    const win = next === '30d' ? '30d' : '7d';
    navigate(hrefFor('insights', { view, window: win }));
  };

  const saveBaseline = async () => {
    if (!canWrite || baselineBusy) return;
    setBaselineBusy(true);
    setBaselineErr(null);
    try {
      await postJson('/api/performance/baseline', { action: 'set_now' });
      await afterInsightsWrite(qc);
      toast.show({ id: 'insights-baseline', text: 'Baseline saved.' });
    } catch (err) {
      setBaselineErr(errorText(err).detail);
    } finally {
      setBaselineBusy(false);
    }
  };

  const generateDigest = async () => {
    if (!canWrite || digestBusy) return;
    setDigestBusy(true);
    setDigestErr(null);
    try {
      await postJson('/api/weekly-digest', { action: 'generate_now' });
      await afterInsightsWrite(qc);
      toast.show({ id: 'insights-digest', text: 'Weekly digest generated.' });
    } catch (err) {
      setDigestErr(errorText(err).detail);
    } finally {
      setDigestBusy(false);
    }
  };

  const downloadCsv = async () => {
    const filename = `watchtower-performance-${windowRange}.csv`;
    try {
      const res = await fetch(`/api/performance/export?format=csv&window=${windowRange}`, { credentials: 'include' });
      if (res.ok) {
        triggerCsvDownload(await res.text(), filename);
        return;
      }
    } catch {
      // Fall back to client-built CSV when server export is unavailable.
    }
    triggerCsvDownload(buildLoadCsv(vm.load.playerBins), filename);
  };

  const toggleOmitHeap = (omit: boolean) => {
    setOmitHeapFlags(omit);
    writeOmitHeap(omit);
  };

  const historyNote = useMemo(() => {
    const data = rollupsQ.data;
    if (!data) return null;
    const stamps = data.rows.map((r) => Date.parse(r.ts)).filter((n) => Number.isFinite(n));
    const oldest = stamps.length > 0 ? new Date(Math.min(...stamps)).toISOString() : undefined;
    return historyBanner(oldest, data.enabled, Date.now());
  }, [rollupsQ.data]);

  const primaryLoading = windowToggle.enabled && dashQ.isPending && !dashQ.data;
  const primaryError = windowToggle.enabled && dashQ.isError && !dashQ.data;

  const crashList = vm.incidents.relatedEvents.filter((e) => e.type === 'crash_report');
  const answer = answerFor(view, vm, { crashes: crashList.length });
  const dayCharts = useMemo(
    () => buildDayBoardCharts(vm.overview.dailyCharts, { windowRange }),
    [vm.overview.dailyCharts, windowRange],
  );
  const dayRows = useMemo(() => dayTableRows(vm.overview.dailyCharts), [vm.overview.dailyCharts]);
  const kpis = boardKpis(dashQ.data, {
    budget: vm.msptBudget,
    crashes: crashList.length,
    lastCrash: crashList[0]?.whenLabel,
    xmx: dashQ.data?.ram_sizing?.xmx_gb,
    tpsWarn: vm.tpsTarget,
  });
  const bl = baselineBoard(dashQ.data?.baseline_regression, vm.overview.baseline.capturedAtLabel);

  if (primaryLoading || primaryError) {
    return (
      <div className="page">
        <header className="in-head">
          <h1 className="t-title">Insights</h1>
        </header>
        {primaryError ? (
          <ErrorPanel page="insights" error={dashQ.error} onRetry={() => void dashQ.refetch()} />
        ) : (
          <PageSkeleton page="insights" />
        )}
      </div>
    );
  }

  return (
    <div className="page">
      <header className="in-head">
        <h1 className="t-title">Insights</h1>
        <div className={windowToggle.enabled ? 'in-window' : 'in-window in-window--off'} title={windowToggle.note}>
          <span>Look back</span>
          <fieldset className="in-window-set" disabled={!windowToggle.enabled} aria-describedby={windowToggle.note ? 'in-window-note' : undefined}>
            <Segmented
              label="Look back"
              value={windowRange}
              onChange={goWindow}
              items={[
                { id: '7d', label: '7 days' },
                { id: '30d', label: '30 days' },
              ]}
            />
          </fieldset>
          {windowToggle.note ? (
            <span id="in-window-note" className="sr-only">
              {windowToggle.note}
            </span>
          ) : null}
        </div>
      </header>

      <Tabs label="Insights sections" items={INSIGHTS_TABS} value={view} onChange={goTab} />

      {historyNote ? (
        <p className="in-learning" role="note">{historyNote}</p>
      ) : null}

      <div>
        <p className="in-answer" data-answer="1">{answer.head}</p>
        {answer.sub ? <p className="in-answer-sub">{answer.sub}</p> : null}
      </div>

      {view === 'overview' ? (
        <div className="in-stack">
          <KpiBand items={kpis} size="big" label="Totals for the window" />

          {dayCharts.length > 0 ? (
            <div role="group" aria-label="Day by day" className="in-grid-2">
              {dayCharts.map((chart) => (
                <DayBarChart key={chart.id} chart={chart} />
              ))}
            </div>
          ) : (
            <Card title="Day by day">
              <EmptyState title="No daily trend data yet" />
            </Card>
          )}

          {dayRows.length > 0 ? (
            <details className="in-fold">
              <summary>Show as table</summary>
              <div className="k-table-wrap">
                <table className="k-table">
                  <caption>{`Day by day, ${windowRange === '30d' ? 'last 30 days' : 'last 7 days'}`}</caption>
                  <thead>
                    <tr>
                      <th scope="col">Day</th>
                      <th scope="col" className="k-num">Tick time p95</th>
                      <th scope="col" className="k-num">TPS</th>
                      <th scope="col" className="k-num">Average heap</th>
                      <th scope="col" className="k-num">CPU</th>
                    </tr>
                  </thead>
                  <tbody>
                    {dayRows.map((r) => (
                      <tr key={r.day}>
                        <td>{r.day}</td>
                        <td className="k-num">{r.p95}</td>
                        <td className="k-num">{r.tps}</td>
                        <td className="k-num">{r.heap}</td>
                        <td className="k-num">{r.cpu}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </details>
          ) : null}

          <Card
            title="Against your baseline"
            aside={<WordTag tone={bl.tagTone}>{bl.tag}</WordTag>}
           
          >
            <p className="in-note-line">{bl.note}</p>
            {bl.rows.length > 0 ? (
              <div className="in-bl">
                <p aria-hidden="true" className="in-bl-legend">
                  <span><i className="in-sw in-sw-ink" />Now</span>
                  <span><i className="in-sw in-sw-faint" />Baseline</span>
                  <span><i className="in-bl-flag" />{bl.legendFlag}</span>
                </p>
                <ul>
                  {bl.rows.map((r) => (
                    <li key={r.label}>
                      <span className="sr-only">{r.aria}</span>
                      <div aria-hidden="true" className="in-bl-top">
                        <span>{r.label}</span>
                        <span className={r.over ? 'in-over' : undefined}>{r.word}</span>
                      </div>
                      <div aria-hidden="true" className="in-bl-grid">
                        <span className="in-bl-track">
                          <span className={`in-bl-fill${r.over ? ' in-bl-over' : ''}`} style={{ width: `${r.curPct}%` }} />
                          <span className="in-bl-tick" style={{ left: `${r.flagPct}%` }} />
                        </span>
                        <span className="in-bl-val">{r.cur}</span>
                        <span className="in-bl-track">
                          <span className="in-bl-fill in-bl-base" style={{ width: `${r.basePct}%` }} />
                          <span className="in-bl-tick" style={{ left: `${r.flagPct}%` }} />
                        </span>
                        <span className="in-bl-val in-bl-val-mute">{r.base}</span>
                      </div>
                    </li>
                  ))}
                </ul>
              </div>
            ) : null}

            {vm.overview.baseline.modCorrelation ? (
              <div className="in-sel-box">
                <p className="in-row-title">{vm.overview.baseline.modCorrelation.note}</p>
                <p className="in-meta">{`Changed at ${vm.overview.baseline.modCorrelation.changeAtLabel}`}</p>
                {vm.overview.baseline.modCorrelation.jars.length > 0 ? (
                  <p className="in-meta in-meta-more">
                    {vm.overview.baseline.modCorrelation.jars.join(', ')}
                  </p>
                ) : null}
              </div>
            ) : null}

            <div className="in-actions">
              <Button
                kind="ghost"
                disabled={!canWrite || !vm.overview.baseline.canSetBaseline || baselineBusy}
                title={canWrite ? undefined : 'Viewer accounts cannot save a baseline'}
                onClick={() => void saveBaseline()}
              >
                {baselineBusy ? 'Saving...' : 'Save current baseline'}
              </Button>
              {!canWrite ? <span className="in-muted">Viewer accounts cannot save a baseline.</span> : null}
            </div>
            {baselineErr ? (
              <p role="alert" className="in-muted in-err-line">{baselineErr}</p>
            ) : null}
          </Card>

          {vm.overview.takeaways.length > 0 ? (
            <Card title="What this says">
              <ul className="in-list">
                {vm.overview.takeaways.map((t) => (
                  <li key={t.id} className="in-list-row">
                    <div className="in-row-head">
                      <span className="in-row-title">{t.title}</span>
                      <Tag tone={t.tone}>{t.tone === 'serious' ? 'Serious' : t.tone === 'needs' ? 'Warning' : 'Note'}</Tag>
                    </div>
                    {t.summary ? <p>{t.summary}</p> : null}
                    {t.detail ? <p className="in-muted">{t.detail}</p> : null}
                    {t.href && t.linkLabel ? (
                      <Link href={t.href} className="in-link">{t.linkLabel}</Link>
                    ) : null}
                  </li>
                ))}
              </ul>
            </Card>
          ) : null}
        </div>
      ) : null}

      {view === 'incidents' ? (
        <InsightsIncidents vm={vm} generatedAt={dashQ.data?.generated_at ?? ''} />
      ) : null}

      {view === 'load' ? (
        <InsightsLoad vm={vm} onDownloadCsv={() => void downloadCsv()} />
      ) : null}

      {view === 'schedule' ? <InsightsSchedule vm={vm} /> : null}

      {view === 'world' ? (
        <InsightsWorld
          model={vm.world}
          onSelectDim={setSelectedDimId}
          worldQuery={worldQuery}
          onWorldQueryChange={setWorldQuery}
        />
      ) : null}

      {view === 'configs' ? (
        <InsightsConfigsPanel
          model={vm.configs}
          omitHeapFlags={omitHeapFlags}
          onToggleOmitHeap={toggleOmitHeap}
          configFilter={configFilter}
          onConfigFilterChange={setConfigFilter}
          configQuery={configQuery}
          onConfigQueryChange={setConfigQuery}
        />
      ) : null}

      {view === 'digest' ? (
        <InsightsDigestPanel
          model={vm.digest}
          canWrite={canWrite}
          generating={digestBusy}
          generateError={digestErr}
          onGenerateNow={() => void generateDigest()}
        />
      ) : null}
    </div>
  );
}
