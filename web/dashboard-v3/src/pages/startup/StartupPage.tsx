import { useEffect, useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Link } from 'wouter';
import { navigate, useSearch } from 'wouter/use-browser-location';
import { getJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import { POLL } from '../../api/query';
import type { WireConfigAudit, WireOpsCache } from '../../api/wire.gen';
import { hrefFor } from '../../app/pages';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { Disclosure } from '../../kit/Disclosure';
import { Panel } from '../../kit/Panel';
import { ErrorPanel } from '../../kit/ErrorPanel';
import { PageSkeleton } from '../../kit/Skeleton';
import { EmptyState } from '../../kit/States';
import { Tabs } from '../../kit/Tabs';
import { Tag } from '../../kit/Tag';
import { useFirstDraw } from '../../kit/charts/frame';
import { buildStartupView, startupTabs, startupViewParam } from './view';
import { ModLinesDialog } from './ModLinesDialog';
import { showSeeAll } from './warningCards';
import type { StartupModCard } from './warningCards';
import type { StartupView } from './view';
import './startup.css';

export default function StartupPage() {
  const { session } = useSession();
  const search = useSearch();
  const tab = startupViewParam(search);
  const goTab = (next: string) => navigate(hrefFor('startup', next === 'warnings' ? { view: 'warnings' } : {}));
  const [selectedBootIndex, setSelectedBootIndex] = useState<number | undefined>(undefined);
  const [selectedPhaseId, setSelectedPhaseId] = useState<string | undefined>(undefined);

  useEffect(() => {
    document.title = 'Startup, WatchTower';
  }, []);

  const opsQ = useQuery({
    queryKey: KEYS.opsCache,
    queryFn: () => getJson<WireOpsCache>('/api/ops-cache'),
    refetchInterval: POLL.live,
    retry: false,
  });

  const configAuditQ = useQuery({
    queryKey: KEYS.configAudit,
    queryFn: () => getJson<WireConfigAudit>('/api/config-audit'),
    staleTime: 30_000,
    retry: false,
  });

  const view = useMemo(
    () =>
      buildStartupView(
        {
          ops: opsQ.data,
          configAudit: configAuditQ.data,
          selectedBootIndex,
          selectedPhaseId,
        },
        session?.ui_timezone,
      ),
    [opsQ.data, configAuditQ.data, selectedBootIndex, selectedPhaseId, session?.ui_timezone],
  );

  const loading = opsQ.isPending && !opsQ.data;
  const loadError = opsQ.isError && !opsQ.data;

  const hasNotices =
    view.showLastStop ||
    (view.isLatest && view.errors.length > 0) ||
    view.showConfigAudit ||
    view.modernFixNote !== null;

  return (
    <div className="page">
      <header className="t-head">
        <h1 className="t-title">Startup</h1>
      </header>

      {loading ? <PageSkeleton page="startup" what="startup timing" /> : null}

      {loadError ? (
        <ErrorPanel
          page="startup"
          error={opsQ.error}
          onRetry={() => {
            void opsQ.refetch();
            void configAuditQ.refetch();
          }}
        />
      ) : null}

      {!loading && !loadError ? (
        <>
          <Tabs label="Startup sections" items={startupTabs(view.warnings.total)} value={tab} onChange={goTab} />

          {tab === 'start' ? (
          <>
          <div>
            <p className="t-lead" data-answer="1">
              {view.headline}
            </p>
            <p className="su-sub">{view.subline}</p>
          </div>

          <section aria-label="This start" className="su-this">
            <p className="su-this-meta">
              <Tag tone={TAG_TONE[view.statusTone]}>{view.statusLabel}</Tag>
              {view.whenNote}
            </p>
            <dl className="su-kpis">
              {view.kpis.map((kpi) => (
                <div key={kpi.id} className="su-kpi">
                  <dt>{kpi.label}</dt>
                  <dd className="su-kpi-v">
                    <span className={`su-kpi-num su-tone-${kpi.tone}`}>{kpi.value}</span>
                    {kpi.unit ? <span className="su-kpi-unit">{kpi.unit}</span> : null}
                  </dd>
                  <dd className="su-kpi-note">{kpi.note}</dd>
                </div>
              ))}
            </dl>
            {!view.isLatest ? (
              <div className="su-back-row">
                <Button kind="ghost" small onClick={() => setSelectedBootIndex(undefined)}>
                  Back to the latest start
                </Button>
              </div>
            ) : null}
          </section>

          {!view.hasData ? (
            <Panel>
              <EmptyState title="No startup timing captured yet">
                Start timing appears here after the next server boot.
              </EmptyState>
            </Panel>
          ) : (
            <>
              {hasNotices ? (
                <section aria-label="Boot checks" className="su-notices">
                  {view.showLastStop ? (
                    <div className="su-notice-row su-notice-row-serious">
                      <div className="su-notice-main">
                        <Tag tone="serious">Unclean stop before boot</Tag>
                        <span>{view.lastStop.detail}</span>
                      </div>
                      <Link href={hrefFor('activity')} className="su-inline-link">
                        Open Activity
                      </Link>
                    </div>
                  ) : null}

                  {view.isLatest
                    ? view.errors.map((err, idx) => (
                        <div
                          key={`${err.modId}-${err.kind}-${idx}`}
                          className={`su-notice-row ${err.blocking ? 'su-notice-row-serious' : 'su-notice-row-needs'}`}
                        >
                          <div className="su-notice-main">
                            <Tag tone={err.blocking ? 'serious' : 'needs'}>
                              {err.blocking ? 'Blocking mod error' : 'Mod error'}
                            </Tag>
                            <span className="su-notice-title">{err.title}</span>
                            <span className="su-notice-detail">
                              {err.modId}
                              {err.detail ? `: ${err.detail}` : ''}
                            </span>
                          </div>
                          <Link href={hrefFor('startup', { view: 'warnings' })} className="su-inline-link">
                            See the warnings
                          </Link>
                        </div>
                      ))
                    : null}

                  {view.showConfigAudit && view.configLaunchAudit ? (
                    <div className="su-notice-row">
                      <div className="su-notice-main">
                        <Tag tone="needs">Launch config audit</Tag>
                        <span>{view.configLaunchAudit.label}</span>
                      </div>
                      <Link href={view.configLaunchAudit.href} className="su-inline-link">
                        Check settings in Insights
                      </Link>
                    </div>
                  ) : null}

                  {view.modernFixNote ? (
                    <div className="su-notice-row">
                      <div className="su-notice-main">
                        <Tag tone="neutral">ModernFix</Tag>
                        <span>{view.modernFixNote}</span>
                      </div>
                    </div>
                  ) : null}
                </section>
              ) : null}

              {view.historyChart.hasHistory ? (
                <Panel
                  flush
                  title={view.historyChart.heading}
                  note="pick a start to see its breakdown, pick a part to light it up"
                  level={3}
                >
                  <HistoryChart
                    chart={view.historyChart}
                    onPickBoot={setSelectedBootIndex}
                    onPickPart={setSelectedPhaseId}
                  />
                </Panel>
              ) : null}

              {view.breakdown.segments.length > 0 ? (
                <Panel flush title={view.breakdown.title} note="pick a part to see what happens in it" level={3}>
                  <PartsBar breakdown={view.breakdown} onPickPart={setSelectedPhaseId} />
                  {view.breakdown.selectedPart ? <Dossier part={view.breakdown.selectedPart} /> : null}
                </Panel>
              ) : null}

            </>
          )}
          </>
          ) : (
            <section aria-label="Warnings while starting" className="su-warnings-tab">
              {view.hasData ? (
                <Panel flush level={3}>
                  <p className="su-count-line">{view.warnings.countSummary}</p>
                  {view.warnings.showRows ? <WarningsBody warnings={view.warnings} role={session?.role} /> : <p className="su-empty-note">{view.warnings.emptyMessage}</p>}
                </Panel>
              ) : (
                <Panel>
                  <EmptyState title="No startup timing captured yet">
                    Start timing appears here after the next server boot.
                  </EmptyState>
                </Panel>
              )}
            </section>
          )}

          <p className="su-footer-note">
            WatchTower only advises. It never restarts the server or changes world files.
          </p>
        </>
      ) : null}
    </div>
  );
}

/** Preview only: `?seeall=<mod id>` opens that mod's lines popup on load. */
function previewSeeAll(modId: string): boolean {
  if (typeof window === 'undefined' || !import.meta.env?.DEV) return false;
  return new URLSearchParams(window.location.search).get('seeall') === modId;
}

function SampleList({ rows }: { rows: StartupView['warnings']['rows'] }) {
  return (
    <ul className="su-warn-list">
      {rows.map((w) => (
        <li key={w.id} className="su-warn-item">
          <Disclosure
            summary={
              <span className="su-warn-sum">
                <Tag tone="needs">Warning</Tag>
                <span className="su-warn-text">
                  <span>
                    <span className="su-warn-title">{w.title}</span>
                    {w.modId ? <span className="su-warn-mod">{w.modId}</span> : null}
                  </span>
                  {w.detail ? <span className="su-warn-detail">{w.detail}</span> : null}
                </span>
                {w.countText ? <span className="su-warn-count">{w.countText}</span> : null}
              </span>
            }
          >
            <div className="su-warn-body">
              {w.sample ? <pre className="su-pre">{w.sample}</pre> : null}
              <div>
                <Link href={w.href} className="su-inline-link">
                  Open related view
                </Link>
              </div>
            </div>
          </Disclosure>
        </li>
      ))}
    </ul>
  );
}

function ModCard({ card, role }: { card: StartupModCard; role?: string }) {
  const [allOpen, setAllOpen] = useState(() => previewSeeAll(card.modId));
  const seeAll = showSeeAll(card, role);
  return (
    <li className="su-mod">
      <div className="su-mod-head">
        <span className="su-mod-name">{card.name}</span>
        <Tag tone={card.tone}>{card.verdictLabel}</Tag>
        <span className="su-mod-count">{card.countText}</span>
      </div>
      {card.kindText ? <p className="su-mod-kinds">{card.kindText}</p> : null}
      <p className="su-mod-reason">{card.reason}</p>
      {card.groups.length > 0 ? (
        <dl className="su-mod-groups" aria-label={`Mods named by ${card.name}`}>
          {card.groups.map((g) => (
            <div key={g.name} className="su-mod-group">
              <dt>{g.name}</dt>
              <dd>{g.countText}</dd>
            </div>
          ))}
          {card.moreGroups > 0 ? <p className="su-mod-more">and {card.moreGroups} more</p> : null}
        </dl>
      ) : null}
      {card.techLines.length > 0 ? (
        <Disclosure summary="Technical details">
          <pre className="su-pre">{card.techLines.join('\n')}</pre>
          {card.moreLabel ? <p className="su-mod-more su-lines-more">{card.moreLabel}.</p> : null}
        </Disclosure>
      ) : null}
      {seeAll ? (
        <>
          <div className="su-see-all">
            <Button kind="ghost" small onClick={() => setAllOpen(true)}>
              See all lines
            </Button>
          </div>
          <ModLinesDialog open={allOpen} modId={card.modId} modName={card.name} onClose={() => setAllOpen(false)} />
        </>
      ) : null}
    </li>
  );
}

function WarningsBody({ warnings, role }: { warnings: StartupView['warnings']; role?: string }) {
  const { cards } = warnings;
  if (cards.mode === 'samples') {
    return (
      <>
        <p className="su-top" data-answer="1">
          {cards.topLine}
        </p>
        {warnings.rows.length > 0 ? <SampleList rows={warnings.rows} /> : null}
        {warnings.footer ? <p className="su-warn-foot">{warnings.footer}</p> : null}
      </>
    );
  }
  const open = [...cards.needs, ...cards.look, ...cards.unchecked];
  return (
    <>
      <p className="su-top" data-answer="1">
        {cards.topLine}
      </p>
      {open.length > 0 ? (
        <ul className="su-mods">
          {open.map((c) => (
            <ModCard key={c.modId} card={c} role={role} />
          ))}
        </ul>
      ) : null}
      {cards.safe.length > 0 ? (
        <div className="su-safe">
          <Disclosure
            summary={
              <span className="su-safe-sum">
                <span className="su-safe-title">{cards.safeTitle}</span>
                <span className="su-safe-note">{cards.safeNote}</span>
              </span>
            }
          >
            <ul className="su-mods su-mods-safe">
              {cards.safe.map((c) => (
                <ModCard key={c.modId} card={c} role={role} />
              ))}
            </ul>
          </Disclosure>
        </div>
      ) : null}
      {warnings.rows.length > 0 ? (
        <div className="su-safe">
          <Disclosure summary={<span className="su-safe-title">Technical details: raw sample lines</span>}>
            {cards.sampleNote ? <p className="su-sample-note">{cards.sampleNote}</p> : null}
            <pre className="su-pre">{warnings.rows.map((w) => w.sample).filter(Boolean).join('\n')}</pre>
          </Disclosure>
        </div>
      ) : null}
      {warnings.footer ? <p className="su-warn-foot">{warnings.footer}</p> : null}
    </>
  );
}

const TAG_TONE = { good: 'ink', needs: 'needs', serious: 'serious', neutral: 'neutral' } as const;

/** Plot height in px for the history columns. The value label sits in the 20 px above (HIST_HEAD). */
const HIST_PLOT = 180;
const HIST_HEAD = 20;

type HistoryProps = {
  chart: StartupView['historyChart'];
  onPickBoot: (index: number) => void;
  onPickPart: (id: string) => void;
};

function HistoryChart({ chart, onPickBoot, onPickPart }: HistoryProps) {
  const { animate, onEnd } = useFirstDraw(chart.columns);
  const px = (pct: number) => `${((pct / 100) * HIST_PLOT).toFixed(1)}px`;
  return (
    <div className="su-hist">
      <span className="sr-only">{chart.ariaLabel}</span>
      <div className="su-hist-grid">
        <div className="su-hist-y" aria-hidden="true">
          <span style={{ top: HIST_HEAD - 8 }}>{chart.axis.labels[0]}</span>
          <span style={{ top: HIST_HEAD + HIST_PLOT / 2 - 8 }}>{chart.axis.labels[1]}</span>
          <span style={{ bottom: -8 }}>{chart.axis.labels[2]}</span>
        </div>
        <div>
          <div className="su-hist-plot">
            <span aria-hidden="true" className="su-hist-mid" style={{ bottom: HIST_PLOT / 2 }} />
            {chart.usualPct !== null ? (
              <span aria-hidden="true" className="su-hist-usual" style={{ bottom: px(chart.usualPct) }} />
            ) : null}
            <div
              role="group"
              aria-label="Pick a start"
              className="su-hist-cols"
              style={{ gridTemplateColumns: `repeat(${Math.max(1, chart.columns.length)}, minmax(0, 1fr))` }}
            >
              {chart.columns.map((c, i) => (
                <button
                  key={c.index}
                  type="button"
                  className="su-hist-col"
                  aria-pressed={c.isSelected}
                  aria-label={c.aria}
                  title={c.aria}
                  onClick={() => onPickBoot(c.index)}
                >
                  <span className={`su-hist-val${c.isSelected ? ' su-on' : ''}`}>{c.totalText}</span>
                  <span
                    className={`su-hist-stack${c.isSelected ? ' su-ring' : ''}${animate ? ' su-grow' : ''}`}
                    style={{ height: px(c.heightPct), animationDelay: animate ? `${i * 30}ms` : undefined }}
                    onAnimationEnd={i === chart.columns.length - 1 ? onEnd : undefined}
                  >
                    {c.parts.map((part) => (
                      <span
                        key={part.id}
                        className={`su-seg-part ${part.picked ? 'su-picked' : 'su-quiet'}`}
                        style={{ flex: `${part.sec} 1 0` }}
                      />
                    ))}
                  </span>
                </button>
              ))}
            </div>
          </div>
          <div
            className="su-hist-days"
            aria-hidden="true"
            style={{ gridTemplateColumns: `repeat(${Math.max(1, chart.columns.length)}, minmax(0, 1fr))` }}
          >
            {chart.columns.map((c) => (
              <span key={c.index} className={c.isSelected ? 'su-on' : undefined}>
                {c.dayText}
                <span className={`su-hist-sub${c.subText === 'warnings' || c.subText === 'failed' ? ' su-tone-needs' : ''}`}>
                  {c.subText}
                </span>
              </span>
            ))}
          </div>
        </div>
      </div>

      <div className="su-hist-legend">
        <div role="group" aria-label="Show one part" className="su-legend">
          {chart.series.map((l) => (
            <button
              key={l.key}
              type="button"
              className="su-legend-btn"
              aria-pressed={l.picked}
              onClick={() => onPickPart(l.key)}
            >
              <span aria-hidden="true" className={`su-legend-swatch ${l.picked ? 'su-picked' : 'su-quiet'}`} />
              {l.label}
            </button>
          ))}
        </div>
        {chart.usualKey ? (
          <span className="su-usual-key">
            <span aria-hidden="true" className="su-usual-dash" />
            {chart.usualKey}
          </span>
        ) : null}
      </div>

      <div className="su-hist-table">
        <Disclosure summary="Show as table">
          <div className="su-table-wrap">
            <table className="su-table">
              <caption>{chart.table.caption}</caption>
              <thead>
                <tr>
                  {chart.table.heads.map((h, i) => (
                    <th key={h} scope="col" className={i === 0 ? undefined : 'su-num'}>
                      {h}
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {chart.table.rows.map((r) => (
                  <tr key={r[0]}>
                    {r.map((cell, i) => (
                      <td key={i} className={i === 0 ? undefined : 'su-num'}>
                        {cell}
                      </td>
                    ))}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </Disclosure>
      </div>
    </div>
  );
}

function PartsBar({
  breakdown,
  onPickPart,
}: {
  breakdown: StartupView['breakdown'];
  onPickPart: (id: string) => void;
}) {
  const { animate, onEnd } = useFirstDraw(breakdown.segments);
  return (
    <div className="su-parts">
      <div role="group" aria-label="Parts of the start" className="su-seg-bar">
        {breakdown.segments.map((seg, i) => (
          <button
            key={seg.id}
            type="button"
            className={`su-seg-btn${seg.isSelected ? ' su-seg-on' : ''}${animate ? ' su-growx' : ''}`}
            aria-pressed={seg.isSelected}
            aria-label={seg.ariaLabel}
            title={seg.ariaLabel}
            style={{ flex: `${Math.max(seg.sec, 0.1)} 1 0`, animationDelay: animate ? `${i * 80}ms` : undefined }}
            onClick={() => onPickPart(seg.id)}
            onAnimationEnd={i === breakdown.segments.length - 1 ? onEnd : undefined}
          >
            <span className="su-seg-name">{seg.label}</span>
            <span className="su-seg-sec">{seg.secText}</span>
          </button>
        ))}
      </div>
      <p className="su-seg-clocks" aria-hidden="true">
        <span>{breakdown.startClockLabel}</span>
        <span>{breakdown.doneClockLabel}</span>
      </p>
    </div>
  );
}

function Dossier({ part }: { part: NonNullable<StartupView['breakdown']['selectedPart']> }) {
  return (
    <div className="su-dossier" aria-live="polite">
      <div className="su-dossier-head">
        <h4 className="su-dossier-title">{part.label}</h4>
        <span className="su-dossier-rank">{part.rankLabel}</span>
      </div>
      <p className="su-dossier-sec-line">
        <span className="su-dossier-sec">{part.secText}</span>
        <span className="su-dossier-share">{part.shareText}</span>
      </p>
      <p className="su-dossier-window">{part.windowText}</p>
      <p className="su-dossier-what">{part.what}</p>

      <dl className="su-dossier-stats">
        {part.stats.map((st) => (
          <div key={st.label} className="su-dossier-stat">
            <dt>{st.label}</dt>
            <dd className="su-dossier-stat-v">{st.value}</dd>
            <dd className="su-dossier-stat-n">{st.note}</dd>
          </div>
        ))}
      </dl>

      <p className="su-dossier-chart-title">{part.chartTitle}</p>
      <div className="su-mini" role="img" aria-label={part.chart.aria}>
        <div className="su-mini-y" aria-hidden="true">
          <span>{part.chart.labels[0]}</span>
          <span>{part.chart.labels[1]}</span>
          <span>{part.chart.labels[2]}</span>
        </div>
        <div className="su-mini-main">
          <div className="su-mini-plot">
            {part.chart.usualPct !== null ? (
              <span aria-hidden="true" className="su-mini-usual" style={{ bottom: `${part.chart.usualPct}%` }} />
            ) : null}
            <div className="su-mini-bars" style={{ gridTemplateColumns: `repeat(${Math.max(1, part.chart.bars.length)}, minmax(0, 1fr))` }}>
              {part.chart.bars.map((b, i) => (
                <span
                  key={i}
                  className={`su-mini-bar${b.picked ? ' su-picked' : ''}`}
                  style={{ height: `${b.heightPct}%` }}
                />
              ))}
            </div>
          </div>
          <div className="su-mini-labs" aria-hidden="true" style={{ gridTemplateColumns: `repeat(${Math.max(1, part.chart.bars.length)}, minmax(0, 1fr))` }}>
            {part.chart.bars.map((b, i) => (
              <span
                key={i}
                className={`su-mini-lab${b.picked ? ' su-on' : ''}${i === 0 ? ' su-first' : i === part.chart.bars.length - 1 ? ' su-last' : ''}`}
              >
                {b.label}
              </span>
            ))}
          </div>
        </div>
      </div>
      <p className="su-trend">{part.trend}</p>

      <div className="su-dossier-foot">
        <Link href={part.logHref} className="su-inline-link">
          {part.logLabel}
        </Link>
        <span>{part.markerNote}</span>
      </div>
    </div>
  );
}
