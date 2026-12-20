import { memo, useEffect, useMemo, useRef, useState } from 'react';
import { replaceEqualDeep, useQuery } from '@tanstack/react-query';
import { Link } from 'wouter';
import { getJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import { POLL } from '../../api/query';
import type { WireIssuesPeek, WireLive, WireOpsCache, WireRulebookLimits, WireSamples } from '../../api/wire.gen';
import { hrefFor } from '../../app/pages';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { ChartTable } from '../../kit/charts/ChartTable';
import { Panel } from '../../kit/Panel';
import { ErrorPanel } from '../../kit/ErrorPanel';
import { pageState } from '../../kit/pageState';
import { PageSkeleton } from '../../kit/Skeleton';
import { ErrorState, LoadingState } from '../../kit/States';
import { Tag } from '../../kit/Tag';
import { CardChart } from './CardChart';
import type { TimeAxis } from './timeAxis';
import { TickPlayersChart } from './TickPlayersChart';
import {
  buildLiveView,
  fromZonedInputValue,
  LIVE_WINDOWS,
  toZonedInputValue,
  type CustomRange,
  type LiveChartCard,
  type LiveWindowId,
  type WorldJobCard,
} from './view';
import './live.css';

const MetricChartCard = memo(function MetricChartCard({ card, axis, timeZone }: { card: LiveChartCard; axis: TimeAxis; timeZone?: string }) {
  const hasRows = card.rows.length > 0;
  const main = card.series[0]!;
  return (
    <section className="lv-chart-card" aria-label={card.label}>
      <p className="lv-card-top">
        <span className="lv-card-name">
          <span aria-hidden="true" className="lv-card-swatch" style={{ background: main.color }} />
          <span>{card.label}</span>
          {card.flag ? <span className={card.danger ? 'lv-card-flag lv-card-flag-danger' : card.warn ? 'lv-card-flag lv-card-flag-warn' : 'lv-card-flag'}>{card.flag}</span> : null}
        </span>
        <span className="lv-card-stats">{card.statsText}</span>
      </p>
      <p className="lv-card-nowrow">
        <span className={`lv-card-now${card.danger ? ' lv-card-now-danger' : card.warn ? ' lv-card-now-warn' : ''}`}>{card.nowText}</span>
        {card.rangeText ? <span className="lv-card-delta">{card.rangeText}</span> : null}
      </p>
      {card.unavailableReason ? (
        <div className="lv-unavailable" role="status">
          {card.unavailableReason}
        </div>
      ) : !hasRows ? (
        <div className="lv-unavailable">No samples in this window yet.</div>
      ) : (
        <CardChart card={card} axis={axis} timeZone={timeZone} />
      )}
      {card.series.length > 1 || card.keyNote ? (
        <p className="lv-card-foot">
          <span className="lv-legend">
            {card.series.length > 1
              ? card.series.map((s) => (
                  <span key={s.key} className="lv-legend-i">
                    <span
                      aria-hidden="true"
                      className="lv-swatch"
                      style={{ borderTopColor: s.color, borderTopStyle: s.dotted ? 'dotted' : 'solid' }}
                    />
                    {s.label}
                  </span>
                ))
              : null}
          </span>
          {card.keyNote ? <span>{card.keyNote}</span> : null}
        </p>
      ) : null}
    </section>
  );
});

function JobProgressCard({ job }: { job: WorldJobCard }) {
  const statusLabel = job.paused ? 'Paused' : job.active ? 'Running' : 'Active';
  const cells = Array.from({ length: job.cellsTotal }, (_, idx) => {
    const done = idx < job.cellsDone;
    const cls = done
      ? job.id === 'dh'
        ? 'lv-job-cell lv-job-cell-dh'
        : 'lv-job-cell lv-job-cell-done'
      : 'lv-job-cell';
    return <span key={idx} className={cls} />;
  });
  return (
    <section className="lv-job-card" aria-label={`${job.name}, ${job.where}`}>
      <div className="lv-job-head">
        <h3 className="lv-job-title">
          {job.name} <span className="lv-job-where">{job.where}</span>
        </h3>
        <span className="lv-sec-note">{statusLabel}</span>
      </div>
      <div className="lv-job-pct-row">
        <span className="lv-job-pct">
          {job.pct.toFixed(1)}
          <span className="lv-job-pct-unit">%</span>
        </span>
        <span className="lv-job-eta">{job.etaText}</span>
      </div>
      <div
        role="img"
        aria-label={`${job.name} ${job.pct.toFixed(1)}% done, ${job.etaText}`}
        className="lv-job-grid"
      >
        {cells}
      </div>
      <p className="lv-sec-note">Each square is a slice of the area to generate</p>
    </section>
  );
}

/** Keeps every part of the view that did not change as the same object, so an unrelated refetch redraws no chart. */
function useSharedView<T>(next: T): T {
  const ref = useRef(next);
  const shared = replaceEqualDeep(ref.current, next);
  ref.current = shared;
  return shared;
}

export default function LivePage() {
  const { session } = useSession();
  const timeZone = session?.ui_timezone || undefined;
  const [windowId, setWindowId] = useState<LiveWindowId>('1h');
  const [liveOn, setLiveOn] = useState(true);
  const [showCustom, setShowCustom] = useState(false);
  const [customRange, setCustomRange] = useState<CustomRange>(null);

  useEffect(() => {
    document.title = 'Live, WatchTower';
  }, []);

  const winSpec = LIVE_WINDOWS.find((w) => w.id === windowId) ?? LIVE_WINDOWS[2]!;
  const isCustom = customRange !== null;
  const canLive = !isCustom && winSpec.canLive;
  const sampleMinutes = isCustom || showCustom ? 43200 : winSpec.minutes <= 60 ? 60 : winSpec.minutes;
  const sampleMaxPoints = isCustom || showCustom ? 10000 : winSpec.maxPoints;

  const liveQ = useQuery({
    queryKey: KEYS.live,
    queryFn: () => getJson<WireLive>('/api/live'),
    refetchInterval: POLL.live,
  });

  const samplesQ = useQuery({
    queryKey: KEYS.samples(sampleMinutes, sampleMaxPoints),
    queryFn: () =>
      getJson<WireSamples>('/api/samples', {
        minutes: String(sampleMinutes),
        max_points: String(sampleMaxPoints),
      }),
    refetchInterval: liveOn && canLive ? POLL.live : POLL.page,
    placeholderData: (prev) => prev,
  });

  const opsQ = useQuery({
    queryKey: KEYS.opsCache,
    queryFn: () => getJson<WireOpsCache>('/api/ops-cache'),
    refetchInterval: POLL.page,
  });

  const peekQ = useQuery({
    queryKey: KEYS.issuesPeek,
    queryFn: () => getJson<WireIssuesPeek>('/api/issues/peek'),
    refetchInterval: POLL.page,
    retry: false,
  });

  const limitsQ = useQuery({
    queryKey: KEYS.rulebookLimits,
    queryFn: () => getJson<WireRulebookLimits>('/api/rulebook/limits'),
    refetchInterval: POLL.slow,
    retry: false,
  });

  const builtView = useMemo(
    () =>
      buildLiveView(
        {
          live: liveQ.data,
          samples: samplesQ.data,
          ops: opsQ.data,
          limits: limitsQ.data,
          peek: peekQ.data,
          windowId,
          customRange,
        },
        timeZone,
      ),
    [liveQ.data, samplesQ.data, opsQ.data, limitsQ.data, peekQ.data, windowId, customRange, timeZone],
  );

  const view = useSharedView(builtView);

  // The axis follows the clock only while Live is on. The charts read the clock themselves, so this page never re-renders for a tick.
  const axis = useMemo<TimeAxis>(() => ({ ...view.timeAxis, live: view.timeAxis.live && liveOn }), [view.timeAxis, liveOn]);

  const liveButtonLabel = !canLive
    ? 'History view'
    : liveOn
      ? 'Live, every 5 s'
      : 'Paused, click to resume';

  const anchorEndMs = view.dataMaxMs ?? Date.now();
  const fromValue = customRange
    ? toZonedInputValue(customRange.startMs, timeZone)
    : toZonedInputValue(anchorEndMs - 24 * 3600_000, timeZone);
  const toValue = customRange
    ? toZonedInputValue(customRange.endMs, timeZone)
    : toZonedInputValue(anchorEndMs, timeZone);
  const minInput = view.dataMinMs !== null ? toZonedInputValue(view.dataMinMs, timeZone) : undefined;
  const maxInput = view.dataMaxMs !== null ? toZonedInputValue(view.dataMaxMs, timeZone) : undefined;

  const gate = pageState({
    pending: liveQ.isPending || samplesQ.isPending,
    failed: liveQ.isError || samplesQ.isError,
    hasData: Boolean(liveQ.data || samplesQ.data),
  });
  if (gate === 'loading' || gate === 'error') {
    return (
      <div className="page">
        <header className="t-head">
          <h1 className="t-title">Live</h1>
        </header>
        {gate === 'error' ? (
          <ErrorPanel
            page="live"
            error={liveQ.error ?? samplesQ.error}
            onRetry={() => {
              void liveQ.refetch();
              void samplesQ.refetch();
            }}
          />
        ) : (
          <PageSkeleton page="live" />
        )}
      </div>
    );
  }

  return (
    <div className="page">
      <header className="t-head">
        <h1 className="t-title">Live</h1>
        <div className="lv-controls">
          <div role="group" aria-label="Time window" className="k-seg">
            {LIVE_WINDOWS.map((w) => (
              <button
                key={w.id}
                type="button"
                className="k-seg-btn lv-seg-btn"
                aria-pressed={!isCustom && w.id === windowId}
                onClick={() => {
                  setWindowId(w.id);
                  setCustomRange(null);
                  setShowCustom(false);
                  if (!w.canLive) setLiveOn(false);
                }}
              >
                {w.label}
              </button>
            ))}
          </div>
          <Button
            kind="ghost"
            small
            className="lv-live-btn"
            disabled={!canLive}
            aria-pressed={canLive && liveOn}
            onClick={() => {
              if (canLive) setLiveOn((on) => !on);
            }}
          >
            <span aria-hidden="true" className={`lv-dot${canLive && liveOn ? ' lv-dot-on' : ''}`} />
            <span>{liveButtonLabel}</span>
          </Button>
          <Button
            kind="ghost"
            small
            className={isCustom ? 'lv-custom-active' : undefined}
            aria-expanded={showCustom}
            aria-pressed={isCustom}
            onClick={() => {
              const next = !showCustom;
              setShowCustom(next);
              if (next && !customRange) {
                const endMs = view.dataMaxMs ?? Date.now();
                setCustomRange({ startMs: endMs - 24 * 3600_000, endMs });
                setLiveOn(false);
              }
            }}
          >
            Custom
          </Button>
        </div>
      </header>

      {showCustom ? (
        <section className="lv-custom-bar" aria-label="Custom time range">
          <div className="lv-custom-fields">
            <label className="lv-field-label">
              <span>From</span>
              <input
                type="datetime-local"
                className="lv-dt-input"
                value={fromValue}
                min={minInput}
                max={maxInput}
                onChange={(e) => {
                  const nextStart = fromZonedInputValue(e.target.value, timeZone);
                  if (nextStart === null) return;
                  const currEnd = customRange?.endMs ?? anchorEndMs;
                  if (nextStart < currEnd) {
                    setCustomRange({ startMs: nextStart, endMs: currEnd });
                    setLiveOn(false);
                  }
                }}
              />
            </label>
            <label className="lv-field-label">
              <span>To</span>
              <input
                type="datetime-local"
                className="lv-dt-input"
                value={toValue}
                min={minInput}
                max={maxInput}
                onChange={(e) => {
                  const nextEnd = fromZonedInputValue(e.target.value, timeZone);
                  if (nextEnd === null) return;
                  const currStart = customRange?.startMs ?? anchorEndMs - 24 * 3600_000;
                  if (nextEnd > currStart) {
                    setCustomRange({ startMs: currStart, endMs: nextEnd });
                    setLiveOn(false);
                  }
                }}
              />
            </label>
          </div>
          <div className="lv-custom-presets">
            <Button
              kind="ghost"
              small
              onClick={() => {
                const endMs = view.dataMaxMs ?? Date.now();
                setCustomRange({ startMs: endMs - 3 * 24 * 3600_000, endMs });
                setLiveOn(false);
              }}
            >
              Last 3 days
            </Button>
            <Button
              kind="ghost"
              small
              onClick={() => {
                const endMs = view.dataMaxMs ?? Date.now();
                setCustomRange({ startMs: endMs - 14 * 24 * 3600_000, endMs });
                setLiveOn(false);
              }}
            >
              Last 14 days
            </Button>
            <Button
              kind="ghost"
              small
              onClick={() => {
                setCustomRange(null);
                setShowCustom(false);
                setWindowId('1h');
              }}
            >
              Reset to 1h
            </Button>
          </div>
        </section>
      ) : null}

      {view.storageBanner ? (
        <div className="lv-storage-notice" role="status">
          <span>{view.storageBanner.text}</span>
          <Link href={view.storageBanner.href} className="lv-inline-link">
            Open storage settings
          </Link>
        </div>
      ) : null}

      {liveQ.isError && !liveQ.data ? (
        <ErrorState error={liveQ.error} />
      ) : liveQ.isPending && !liveQ.data ? (
        <LoadingState what="live metrics" />
      ) : (
        <div className="lv-lead">
          <p id="lv-lead-h" className="t-answer lv-lead-title" data-answer="1">
            {view.headline.title}
          </p>
          <p className="lv-lead-sub">{view.headline.subtitle}</p>
        </div>
      )}

      <Panel title="Tick time and players" note={view.windowNote ?? `last ${view.windowLabel}`} level={2}>
        {samplesQ.isError && !samplesQ.data ? (
          <ErrorState error={samplesQ.error} />
        ) : samplesQ.isPending && !samplesQ.data ? (
          <LoadingState what="sample history" />
        ) : view.mainRows.length === 0 ? (
          <div className="lv-unavailable">No sample readings in this time window.</div>
        ) : (
          <div className="lv-main-stack">
            <ul className="lv-key">
              <li>
                <span aria-hidden="true" className="lv-key-line" />
                Tick time, ms
              </li>
              <li>
                <span aria-hidden="true" className="lv-key-dash" />
                {view.msptBudget.label}
              </li>
              <li>
                <span aria-hidden="true" className="lv-key-box" />
                Players
              </li>
            </ul>
            <TickPlayersChart
              rows={view.mainRows}
              tickMax={view.tickMax}
              playersMax={view.playersMax}
              budget={view.msptBudget}
              ariaLabel={`${view.msptAria} ${view.playersAria}`}
              height={260}
              axis={axis}
              timeZone={timeZone}
            />
            <ChartTable
              caption={`Tick time and players, last ${view.windowLabel}, seven readings`}
              columns={[
                { key: 't', header: 'Time' },
                { key: 'tick', header: 'Tick time', numeric: true },
                { key: 'pl', header: 'Players', numeric: true },
              ]}
              rows={view.readings}
            />
          </div>
        )}
      </Panel>

      <section aria-labelledby="lv-srv-h">
        <div className="lv-sec-head">
          <h2 id="lv-srv-h" className="t-section">
            Server
          </h2>
          <span className="lv-sec-note">Same window as above</span>
        </div>
        <div className="lv-grid-2">
          {view.serverCards.map((card) => (
            <MetricChartCard key={card.id} card={card} axis={axis} timeZone={timeZone} />
          ))}
        </div>
      </section>

      <section aria-labelledby="lv-host-h">
        <div className="lv-sec-head">
          <h2 id="lv-host-h" className="t-section">
            Disk, network, temperature and space
          </h2>
          <span className="lv-sec-note">Same window as above</span>
        </div>
        <div className="lv-grid-2">
          {view.hostCards.map((card) => (
            <MetricChartCard key={card.id} card={card} axis={axis} timeZone={timeZone} />
          ))}
        </div>
      </section>

      {view.worldJobs.length > 0 ? (
        <section aria-labelledby="lv-jobs-h">
          <div className="lv-sec-head">
            <h2 id="lv-jobs-h" className="t-section">
              World jobs
            </h2>
            <span className="lv-sec-note">
              {view.worldJobs.length > 1
                ? 'Both run in the background and finish on their own'
                : 'Runs in the background and finishes on its own'}
            </span>
          </div>
          <div className="lv-jobs-grid">
            {view.worldJobs.map((job) => (
              <JobProgressCard key={job.id} job={job} />
            ))}
          </div>
        </section>
      ) : null}

      {view.takeaways.length > 0 ? (
        <Panel title="Active takeaways" note="From live checks" level={2}>
          <ul className="lv-takeaways">
            {view.takeaways.map((t) => (
              <li key={t.id} className="lv-takeaway-item">
                <div className="lv-takeaway-main">
                  <div>
                    <Tag tone={t.tone}>{t.title}</Tag>
                  </div>
                  {t.detail ? <p className="lv-takeaway-detail">{t.detail}</p> : null}
                </div>
                <Link href={t.href} className="lv-inline-link">
                  Open Issues
                </Link>
              </li>
            ))}
          </ul>
        </Panel>
      ) : null}
    </div>
  );
}
