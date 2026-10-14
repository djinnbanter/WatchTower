import { useRef, useState, type FormEvent } from 'react';
import { ExternalLink } from 'lucide-react';
import { MetaButton } from '@/components/ui/desk';
import { DeskPieChart, HashMeter, RingGauge, SeriesChart } from '../charts';
import { settingsAdviceFromProfile } from '@/features/spark/server-settings';
import { cn, fmtBytes, fmtDate } from '@/lib/utils';
import { useNav } from '../../nav';
import { pieSlicesForDesk, timelineChartsForDesk, timelineWindowLabel } from '@/features/spark/desk-charts';
import { rankSourcesForDesk, WORLD_BUSY_CHUNK_CAP } from '@/features/spark/desk-spark-jobs';
import {
  array,
  compositionPieSegments,
  concentrationBarRows,
  entityTypeLabel,
  numeric,
  record,
  sources,
  sourcesAtWindow,
  sourceWindowIds,
  text,
  timeline,
  worldDimensionLabel,
  type UnknownRecord,
} from '@/features/spark/model';
import { DeskChunkInspect } from './DeskChunkInspect';
import { DeskSparkFrame, SparkVital } from './DeskSparkFrame';

function SectionLabel({ children }: { children: string }) {
  return (
    <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">{children}</p>
  );
}

export function SparkWorld({ profile }: { profile: UnknownRecord }) {
  const { params, setRoute } = useNav();
  const context = record(profile.context);
  const composition = record(context.entity_composition);
  const segments = compositionPieSegments(context);
  const pieSlices = pieSlicesForDesk(segments);
  const concentrationRows = concentrationBarRows(context);
  const worlds = array<UnknownRecord>(context.worlds);
  const hotspots = array<UnknownRecord>(context.entity_hotspots);
  const players = array<UnknownRecord>(context.players_chunks);
  const busiest = hotspots[0] ? record(hotspots[0]) : null;
  const [selectedHotspot, setSelectedHotspot] = useState<UnknownRecord | null>(null);
  const [openWorldId, setOpenWorldId] = useState<string | null>(null);
  const visibleHotspots = hotspots.slice(0, WORLD_BUSY_CHUNK_CAP);

  const sortedWorlds = [...worlds].sort((a, b) => numeric(b.entities) - numeric(a.entities));
  const firstWorldId = sortedWorlds[0] ? text(sortedWorlds[0].id) : null;
  const expandedWorldId = openWorldId === '' ? null : (openWorldId ?? firstWorldId);

  if (!segments.length && !concentrationRows.length && !worlds.length && !hotspots.length) {
    return (
      <DeskSparkFrame
        eyebrow="World & Dims"
        title="No world stats"
        summary="This capture didn't include world stats."
        main={<p className="m-0 font-mono text-xs text-muted-foreground">Nothing to plot.</p>}
      />
    );
  }

  const hasCompositionFacts =
    numeric(composition.automation_share_pct) > 0 ||
    numeric(composition.marker_share_pct) >= 5 ||
    Boolean(text(composition.dominant_custom_id));

  const hasAside =
    concentrationRows.length > 0 || players.length > 0 || Boolean(busiest) || hotspots.length > 0;

  return (
    <>
      <DeskSparkFrame
        eyebrow="World & Dims"
        title="World & Dims"
        summary="Busy areas often mean lag risk — entity counts here don't prove they made the server lag."
        action={
          <MetaButton
            type="button"
            className="text-xs"
            onClick={() =>
              setRoute({
                tab: 'spark',
                profile: params.profile,
                view: 'map',
                finding: undefined,
                source: undefined,
              })
            }
          >
            Open Map
          </MetaButton>
        }
        vitals={
          <SparkVital
            label="Loaded entities"
            value={numeric(context.world_entities).toLocaleString()}
          />
        }
        main={
          <>
            {pieSlices.length ? <DeskPieChart segments={pieSlices} showLegend /> : null}
            {hasCompositionFacts ? (
              <div
                className={cn(
                  'flex flex-col gap-2',
                  pieSlices.length ? 'mt-4' : undefined,
                )}
              >
                {numeric(composition.automation_share_pct) > 0 ? (
                  <p className="m-0 font-mono text-xs text-foreground">
                    <span className="text-muted-foreground">XP + items + glue · </span>
                    {numeric(composition.automation_share_pct).toFixed(1)}% of loaded entities
                  </p>
                ) : null}
                {numeric(composition.marker_share_pct) >= 5 ? (
                  <p className="m-0 font-mono text-xs text-foreground">
                    <span className="text-muted-foreground">Markers · </span>
                    {numeric(composition.marker_share_pct).toFixed(1)}% (
                    {numeric(composition.markers).toLocaleString()})
                  </p>
                ) : null}
                {text(composition.dominant_custom_id) ? (
                  <p className="m-0 font-mono text-xs text-foreground">
                    <span className="text-muted-foreground">Top custom entity · </span>
                    {text(composition.dominant_custom_id)} ·{' '}
                    {numeric(composition.dominant_custom_share_pct).toFixed(1)}%
                  </p>
                ) : null}
              </div>
            ) : null}
            {sortedWorlds.length ? (
              <div className={cn(pieSlices.length || hasCompositionFacts ? 'mt-4' : undefined)}>
                <SectionLabel>Per-world totals</SectionLabel>
                <p className="m-0 mt-1 font-mono text-xs text-muted-foreground">
                  How many entities each world had, plus the most common types.
                </p>
                <div className="mt-3 flex flex-col gap-2">
                  {sortedWorlds.map((world) => {
                    const id = text(world.id);
                    const entities = numeric(world.entities);
                    const share = numeric(world.share_pct);
                    const tops = array<UnknownRecord>(world.top_entities).slice(0, 6);
                    const topCount = tops.reduce((sum, row) => sum + numeric(row.count), 0);
                    const leadTypeCount = Math.max(1, ...tops.map((row) => numeric(row.count)));
                    const isOpen = expandedWorldId === id;
                    return (
                      <div key={id}>
                        <button
                          type="button"
                          className={cn(
                            'flex w-full flex-col gap-2 border border-border bg-[color:var(--wt-bg0)] px-3 py-2 text-left transition-colors hover:border-primary/40',
                            isOpen && 'border-primary/40',
                          )}
                          onClick={() => setOpenWorldId(expandedWorldId === id ? '' : id)}
                        >
                          <div className="flex flex-wrap items-center justify-between gap-2">
                            <span className="font-mono text-xs font-semibold text-foreground">
                              {worldDimensionLabel(id)}
                            </span>
                            <span className="font-mono text-[10px] tabular-nums text-muted-foreground">
                              {entities.toLocaleString()} ·{' '}
                              {share > 0 ? `${share.toFixed(1)}% of loaded` : 'Share unknown'}
                            </span>
                          </div>
                          {share > 0 ? (
                            <HashMeter
                              value={share}
                              aria-label={`${worldDimensionLabel(id)} share of loaded entities`}
                            />
                          ) : null}
                        </button>
                        {isOpen ? (
                          <div className="mt-2 flex flex-col gap-2 border-l border-border pl-3">
                            {tops.length ? (
                              <>
                                <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
                                  Most common
                                </p>
                                {tops.map((row) => {
                                  const count = numeric(row.count);
                                  const typeId = text(row.id);
                                  const ofLead = (count / leadTypeCount) * 100;
                                  return (
                                    <div key={`${id}:${typeId}`}>
                                      <div className="flex items-center justify-between gap-3">
                                        <span className="min-w-0 truncate font-mono text-xs text-foreground">
                                          {entityTypeLabel(typeId)}
                                        </span>
                                        <span className="shrink-0 font-mono text-xs tabular-nums text-muted-foreground">
                                          {count.toLocaleString()}
                                        </span>
                                      </div>
                                      <HashMeter
                                        className="mt-1"
                                        value={ofLead}
                                        aria-label={`${entityTypeLabel(typeId)} relative share`}
                                      />
                                    </div>
                                  );
                                })}
                                {entities > topCount ? (
                                  <p className="m-0 font-mono text-[10px] text-muted-foreground">
                                    +{(entities - topCount).toLocaleString()} other entities in this world
                                  </p>
                                ) : null}
                              </>
                            ) : (
                              <p className="m-0 font-mono text-[10px] text-muted-foreground">
                                No top types listed for this world.
                              </p>
                            )}
                          </div>
                        ) : null}
                      </div>
                    );
                  })}
                </div>
              </div>
            ) : null}
          </>
        }
        aside={
          hasAside ? (
            <div className="flex flex-col gap-4">
              {concentrationRows.length ? (
                <div>
                  <SectionLabel>Crowded chunks</SectionLabel>
                  <div className="mt-3 flex flex-col gap-3">
                    {concentrationRows.map((row) => (
                      <div key={row.label}>
                        <div className="flex items-center justify-between gap-3">
                          <span className="font-mono text-xs text-foreground">{row.label}</span>
                          <span className="shrink-0 font-mono text-xs tabular-nums text-muted-foreground">
                            {row.valueLabel ?? `${row.value.toFixed(1)}%`}
                          </span>
                        </div>
                        <HashMeter className="mt-1" value={row.value} aria-label={row.label} />
                      </div>
                    ))}
                  </div>
                </div>
              ) : null}
              {players.length || busiest ? (
                <div className="flex flex-col gap-2">
                  <p className="m-0 font-mono text-xs text-foreground">
                    <span className="text-muted-foreground">Players located · </span>
                    {players.length}
                  </p>
                  {busiest ? (
                    <p className="m-0 font-mono text-xs text-foreground">
                      <span className="text-muted-foreground">Busiest chunk · </span>
                      {worldDimensionLabel(text(busiest.dimension))} {numeric(busiest.chunk_x)},
                      {numeric(busiest.chunk_z)} · {numeric(busiest.total_entities).toLocaleString()}
                    </p>
                  ) : null}
                </div>
              ) : null}
              {hotspots.length ? (
                <div>
                  <SectionLabel>Busy chunks</SectionLabel>
                  <p className="m-0 mt-1 font-mono text-xs text-muted-foreground">
                    {hotspots.length > WORLD_BUSY_CHUNK_CAP
                      ? `Showing the ${WORLD_BUSY_CHUNK_CAP} busiest of ${hotspots.length}. Block ranges are approximate (chunk × 16). Spark → Map has the full heat map.`
                      : 'Block ranges are approximate (chunk × 16). Open a chunk to see every entity type counted there.'}
                  </p>
                  <div className="mt-3 flex flex-col gap-2">
                    {visibleHotspots.map((row, index) => (
                      <MetaButton
                        key={`${text(row.dimension)}:${numeric(row.chunk_x)}:${numeric(row.chunk_z)}:${index}`}
                        type="button"
                        className="flex w-full items-center justify-between gap-3 px-3 py-2 text-left text-xs"
                        onClick={() => setSelectedHotspot(row)}
                      >
                        <span className="min-w-0 truncate font-mono text-foreground">
                          {worldDimensionLabel(text(row.dimension))} · {numeric(row.chunk_x)},{' '}
                          {numeric(row.chunk_z)}
                        </span>
                        <span className="shrink-0 font-mono tabular-nums text-muted-foreground">
                          {numeric(row.total_entities).toLocaleString()} ·{' '}
                          {entityTypeLabel(text(row.top_type))}
                        </span>
                      </MetaButton>
                    ))}
                  </div>
                </div>
              ) : null}
            </div>
          ) : undefined
        }
      />
      {selectedHotspot ? (
        <DeskChunkInspect hotspot={selectedHotspot} onClose={() => setSelectedHotspot(null)} />
      ) : null}
    </>
  );
}

function SourceMetricToggle({
  label,
  active,
  onClick,
}: {
  label: string;
  active: boolean;
  onClick: () => void;
}) {
  return (
    <MetaButton
      type="button"
      onClick={onClick}
      className={cn(
        'py-1 px-2.5 text-xs transition-colors',
        active
          ? 'border-primary bg-[color:var(--wt-accent-soft)] text-primary font-semibold'
          : 'text-muted-foreground hover:text-foreground',
      )}
    >
      {label}
    </MetaButton>
  );
}

export function SparkSources({
  profile,
  selectedPath,
  setRoute,
  ingestBusy,
  onImport,
  onUpload,
}: {
  profile: UnknownRecord;
  selectedPath: string;
  setRoute: ReturnType<typeof useNav>['setRoute'];
  ingestBusy: boolean;
  onImport: (url: string) => Promise<void>;
  onUpload: (file: File) => Promise<void>;
}) {
  const fileRef = useRef<HTMLInputElement>(null);
  const [metric, setMetric] = useState<'own' | 'involvement'>('own');
  const [windowIndex, setWindowIndex] = useState(-1);
  const [importUrl, setImportUrl] = useState('');
  const [ingestMessage, setIngestMessage] = useState('');

  const windowIds = sourceWindowIds(profile);
  const ranked = rankSourcesForDesk(
    windowIndex >= 0 ? sourcesAtWindow(profile, windowIndex) : sources(profile),
    metric,
  );
  const viewerUrl = text(profile.spark_viewer_url ?? record(profile.links).viewer);
  const rawUrl = text(profile.spark_raw_url ?? record(profile.links).raw);

  const submitImport = async (event: FormEvent) => {
    event.preventDefault();
    if (!importUrl.trim() || ingestBusy) return;
    setIngestMessage('');
    try {
      await onImport(importUrl.trim());
      setIngestMessage('Profile imported and selected.');
      setImportUrl('');
    } catch (error) {
      setIngestMessage(error instanceof Error ? error.message : String(error));
    }
  };

  const submitUpload = async (file: File | undefined) => {
    if (!file || ingestBusy) return;
    setIngestMessage('');
    try {
      await onUpload(file);
      setIngestMessage('Profile uploaded and selected.');
      if (fileRef.current) fileRef.current.value = '';
    } catch (error) {
      setIngestMessage(error instanceof Error ? error.message : String(error));
    }
  };

  return (
    <DeskSparkFrame
      eyebrow="Sources"
      title="Where time went"
      summary="Which mods used the most sample time — not proof they caused lag."
      action={
        <div className="flex flex-col gap-3 lg:items-end">
          <div className="flex flex-col gap-2">
            <div className="flex flex-wrap gap-1" aria-label="How to rank mods">
              <SourceMetricToggle
                label="Own code"
                active={metric === 'own'}
                onClick={() => setMetric('own')}
              />
              <SourceMetricToggle
                label="On the stack"
                active={metric === 'involvement'}
                onClick={() => setMetric('involvement')}
              />
            </div>
            <p className="m-0 max-w-[52ch] font-mono text-[10px] leading-relaxed text-muted-foreground">
              {metric === 'own'
                ? 'Own code = time spent inside that mod (no double-counting).'
                : 'On the stack = time when that mod appeared anywhere in the call chain (can overlap).'}
            </p>
          </div>
          {windowIds.length > 1 ? (
            <label className="flex shrink-0 flex-col gap-1">
              <span className="font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
                Window
              </span>
              <select
                className="border border-border bg-[color:var(--wt-bg0)] px-2 py-1 font-mono text-xs text-foreground"
                value={windowIndex}
                onChange={(event) => setWindowIndex(Number(event.target.value))}
              >
                <option value={-1}>Full capture</option>
                {windowIds.map((id, index) => (
                  <option key={`${id}:${index}`} value={index}>
                    Window {index + 1}
                  </option>
                ))}
              </select>
            </label>
          ) : null}
        </div>
      }
      vitals={
        ranked[0] ? (
          <SparkVital label={ranked[0].label} value={`${ranked[0].value.toFixed(2)}%`} />
        ) : undefined
      }
      main={
        ranked.length ? (
          <div className="flex flex-col gap-2">
            {ranked.map((source, index) => (
              <button
                key={source.id}
                type="button"
                className={cn(
                  'flex w-full items-start gap-3 border border-border bg-[color:var(--wt-bg0)] px-3 py-2 text-left transition-colors hover:border-foreground/40',
                  source.value >= 20 && 'border-[color:var(--wt-warn)]/40',
                )}
                onClick={() =>
                  setRoute({
                    tab: 'spark',
                    profile: selectedPath,
                    view: 'calls',
                    source: source.id,
                    finding: undefined,
                  })
                }
              >
                <span
                  className="mt-0.5 shrink-0 font-mono text-[10px] tabular-nums text-muted-foreground"
                  aria-hidden="true"
                >
                  {String(index + 1).padStart(2, '0')}
                </span>
                <div className="min-w-0 flex-1">
                  <div className="flex items-center justify-between gap-3">
                    <span
                      className="min-w-0 truncate font-mono text-xs font-semibold text-foreground"
                      title={source.label}
                    >
                      {source.label}
                    </span>
                    <span className="shrink-0 font-mono text-xs tabular-nums text-foreground">
                      {source.value.toFixed(2)}%
                    </span>
                  </div>
                  <HashMeter
                    className="mt-1.5"
                    value={source.value}
                    aria-label={`${source.label} ${metric} percent`}
                  />
                  <div className="mt-1 flex items-center justify-between gap-3">
                    <span
                      className="min-w-0 truncate font-mono text-[10px] text-muted-foreground"
                      title={source.detail}
                    >
                      {source.detail}
                    </span>
                    <span className="shrink-0 font-mono text-[10px] tabular-nums text-muted-foreground">
                      {source.altValue.toFixed(1)}% {source.altLabel}
                    </span>
                  </div>
                </div>
              </button>
            ))}
          </div>
        ) : (
          <p className="m-0 font-mono text-xs text-muted-foreground">No mod breakdown</p>
        )
      }
      aside={
        <div className="flex flex-col gap-4">
          {viewerUrl || rawUrl ? (
            <div>
              <SectionLabel>Open in Spark</SectionLabel>
              <p className="m-0 mt-1 font-mono text-xs text-muted-foreground">
                Spark&apos;s own viewer has the full detailed graph if you need more detail.
              </p>
              <div className="mt-3 flex flex-wrap gap-2">
                {viewerUrl ? (
                  <a
                    href={viewerUrl}
                    target="_blank"
                    rel="noreferrer"
                    className="inline-flex items-center gap-1 border border-border bg-[color:var(--wt-bg0)] px-3 py-2 font-mono text-xs text-foreground transition-colors hover:border-foreground/40"
                  >
                    Open Spark viewer <ExternalLink size={12} />
                  </a>
                ) : null}
                {rawUrl ? (
                  <a
                    href={rawUrl}
                    target="_blank"
                    rel="noreferrer"
                    className="inline-flex items-center gap-1 border border-border bg-[color:var(--wt-bg0)] px-3 py-2 font-mono text-xs text-foreground transition-colors hover:border-foreground/40"
                  >
                    Open raw profile <ExternalLink size={12} />
                  </a>
                ) : null}
              </div>
            </div>
          ) : null}
          <div>
            <SectionLabel>Import or upload</SectionLabel>
            <p className="m-0 mt-1 font-mono text-xs text-muted-foreground">
              Paste a Spark URL or upload a .sparkprofile file from your server.
            </p>
            <div className="mt-3 flex flex-col gap-2">
              <form
                className="flex min-w-0 items-center gap-2"
                onSubmit={(event) => void submitImport(event)}
              >
                <input
                  type="url"
                  value={importUrl}
                  onChange={(event) => setImportUrl(event.target.value)}
                  placeholder="https://spark.lucko.me/…"
                  aria-label="Spark profile URL"
                  required
                  disabled={ingestBusy}
                  className="min-w-0 flex-1 border border-border bg-[color:var(--wt-bg0)] px-2.5 py-1 font-mono text-xs text-foreground placeholder:text-muted-foreground focus:border-primary focus:outline-none disabled:opacity-60"
                />
                <MetaButton type="submit" className="text-xs" disabled={ingestBusy || !importUrl.trim()}>
                  Import
                </MetaButton>
              </form>
              <div className="flex flex-wrap items-center gap-2">
                <input
                  ref={fileRef}
                  type="file"
                  accept=".sparkprofile,application/octet-stream"
                  className="sr-only"
                  disabled={ingestBusy}
                  onChange={(event) => void submitUpload(event.target.files?.[0])}
                />
                <MetaButton
                  type="button"
                  className="text-xs"
                  disabled={ingestBusy}
                  onClick={() => fileRef.current?.click()}
                >
                  Upload file
                </MetaButton>
              </div>
              {ingestMessage ? (
                <p className="m-0 font-mono text-xs text-muted-foreground" role="status">
                  {ingestMessage}
                </p>
              ) : null}
            </div>
          </div>
        </div>
      }
    />
  );
}

function timelineFormatValue(value: number, trackId: string): string {
  if (trackId === 'tps') return `${value.toFixed(1)} TPS`;
  if (trackId === 'mspt' || trackId === 'msptMax') return `${value.toFixed(1)} ms`;
  if (trackId === 'cpu') return `${value.toFixed(1)}%`;
  return value.toFixed(1);
}

export function SparkTimeline({ profile }: { profile: UnknownRecord }) {
  const rows = timeline(profile);

  if (!rows.length) {
    return (
      <DeskSparkFrame
        eyebrow="Timeline"
        title="No timeline"
        summary="no timeline windows."
        main={<p className="m-0 font-mono text-xs text-muted-foreground">Nothing to plot.</p>}
      />
    );
  }

  const charts = timelineChartsForDesk(rows);
  const hasCpu = rows.some((row) => row.cpu > 0);
  const tpsMin = Math.min(...rows.map((row) => row.tps));
  const tpsMax = Math.max(...rows.map((row) => row.tps));
  const msptMin = Math.min(...rows.map((row) => row.mspt));
  const msptMaxTypical = Math.max(...rows.map((row) => row.mspt));
  const single = rows.length <= 1;
  const stripRow = rows[0];
  const peakCpu = Math.max(...rows.map((row) => row.cpu));

  return (
    <DeskSparkFrame
      eyebrow="Timeline"
      title="Timeline"
      summary={
        single
          ? 'Single window — Spark only stored one time slice for this capture.'
          : undefined
      }
      vitals={
        single ? (
          <>
            <SparkVital label="TPS" value={stripRow.tps.toFixed(1)} />
            <SparkVital label="Typical tick" value={stripRow.mspt.toFixed(1)} unit="ms" />
            <SparkVital label="Players" value={String(stripRow.players)} />
            {hasCpu ? (
              <SparkVital label="CPU" value={stripRow.cpu.toFixed(1)} unit="%" />
            ) : null}
          </>
        ) : (
          <>
            <SparkVital label="Windows" value={String(rows.length)} />
            <SparkVital label="TPS" value={`${tpsMin.toFixed(1)}–${tpsMax.toFixed(1)}`} />
            <SparkVital
              label="Typical tick"
              value={`${msptMin.toFixed(0)}–${msptMaxTypical.toFixed(0)}`}
              unit="ms"
            />
            {hasCpu ? (
              <SparkVital label="Peak CPU" value={peakCpu.toFixed(1)} unit="%" />
            ) : null}
          </>
        )
      }
      main={
        <>
          {charts?.tps ? (
            <SeriesChart
              className="h-64 w-full aspect-auto"
              mode="bar"
              title="TPS"
              yUnit="TPS"
              tracks={charts.tps.tracks}
              points={charts.tps.points}
              xLabels={charts.tps.xLabels}
              valueAtFullByTrack={charts.tps.valueAtFullByTrack}
              formatValue={timelineFormatValue}
            />
          ) : null}
          {charts?.ms ? (
            <SeriesChart
              className="mt-4 h-64 w-full aspect-auto"
              mode="bar"
              title="Tick time"
              yUnit="ms"
              tracks={charts.ms.tracks}
              points={charts.ms.points}
              xLabels={charts.ms.xLabels}
              valueAtFullByTrack={charts.ms.valueAtFullByTrack}
              formatValue={timelineFormatValue}
            />
          ) : null}
          {charts?.cpu ? (
            <SeriesChart
              className="mt-4 h-64 w-full aspect-auto"
              mode="bar"
              title="CPU"
              yUnit="%"
              tracks={charts.cpu.tracks}
              points={charts.cpu.points}
              xLabels={charts.cpu.xLabels}
              valueAtFullByTrack={charts.cpu.valueAtFullByTrack}
              formatValue={timelineFormatValue}
            />
          ) : null}
        </>
      }
      aside={
        <div>
          <SectionLabel>Timeline windows</SectionLabel>
          <div className="mt-3 overflow-x-auto">
            <table className="w-full border-collapse font-mono text-xs">
              <thead>
                <tr className="border-b border-border text-left text-[10px] uppercase tracking-wider text-muted-foreground">
                  <th className="pb-2 pr-3 font-normal">Window</th>
                  <th className="pb-2 pr-3 font-normal text-right">TPS</th>
                  <th className="pb-2 pr-3 font-normal text-right">Typical ms</th>
                  <th className="pb-2 pr-3 font-normal text-right">Peak ms</th>
                  {hasCpu ? <th className="pb-2 pr-3 font-normal text-right">CPU</th> : null}
                  <th className="pb-2 pr-3 font-normal text-right">Players</th>
                  <th className="pb-2 font-normal text-right">Entities</th>
                </tr>
              </thead>
              <tbody>
                {rows.map((row, index) => (
                  <tr key={`${row.at}:${index}`} className="border-b border-border/60">
                    <td className="py-2 pr-3 text-foreground">{timelineWindowLabel(row, index)}</td>
                    <td className="py-2 pr-3 text-right tabular-nums text-foreground">
                      {row.tps.toFixed(1)}
                    </td>
                    <td className="py-2 pr-3 text-right tabular-nums text-muted-foreground">
                      {row.mspt.toFixed(1)} ms
                    </td>
                    <td className="py-2 pr-3 text-right tabular-nums text-muted-foreground">
                      {row.msptMax > 0 ? `${row.msptMax.toFixed(1)} ms` : '—'}
                    </td>
                    {hasCpu ? (
                      <td className="py-2 pr-3 text-right tabular-nums text-muted-foreground">
                        {row.cpu > 0 ? `${row.cpu.toFixed(1)}%` : '—'}
                      </td>
                    ) : null}
                    <td className="py-2 pr-3 text-right tabular-nums text-foreground">{row.players}</td>
                    <td className="py-2 text-right tabular-nums text-foreground">{row.entities}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      }
    />
  );
}

function techGaugeInkCpu(pct: number): string {
  if (pct >= 90) return 'var(--wt-danger)';
  if (pct >= 70) return 'var(--wt-warn)';
  return 'var(--wt-ok)';
}

function techGaugeInkRam(pct: number): string {
  if (pct >= 90) return 'var(--wt-danger)';
  if (pct >= 75) return 'var(--wt-warn)';
  return 'var(--wt-ok)';
}

function techGaugeInkSwap(pct: number): string {
  if (pct >= 50) return 'var(--wt-danger)';
  if (pct >= 20) return 'var(--wt-warn)';
  return 'var(--wt-ok)';
}

function techGaugeInkGc(count: number): string {
  if (count >= 1000) return 'var(--wt-warn)';
  return 'var(--wt-ok)';
}

function techGaugeInkPing(ms: number): string {
  if (ms >= 150) return 'var(--wt-danger)';
  if (ms >= 80) return 'var(--wt-warn)';
  return 'var(--wt-ok)';
}

function MetaFact({ label, value }: { label: string; value: string }) {
  return (
    <div>
      <p className="m-0 font-mono text-[10px] uppercase text-muted-foreground">{label}</p>
      <p className="m-0 mt-0.5 font-mono text-xs text-foreground break-words">{value || '—'}</p>
    </div>
  );
}

function settingToneBorder(tone: 'ok' | 'warn' | 'neutral'): string {
  if (tone === 'warn') return 'border-[color:var(--wt-warn)]/40';
  if (tone === 'ok') return 'border-[color:var(--wt-ok)]/40';
  return 'border-border';
}

export function SparkTechnical({ profile }: { profile: UnknownRecord }) {
  const context = record(profile.context);
  const system = record(profile.system);
  const memory = record(system.memory);
  const cpu = record(system.cpu);
  const gc = record(system.gc);
  const network = record(system.network);
  const heap = record(context.jvm_heap);
  const ping = record(context.ping_15m);
  const platform = record(profile.platform);
  const capture = record(profile.capture);
  const settings = record(capture.profiler_settings);
  const windowData = record(profile.window);
  const callTree = record(profile.call_tree);
  const heapSummary = record(profile.heap_summary);
  const heapEntries = array<UnknownRecord>(heapSummary.top_entries).slice(0, 12);
  const threads = array<unknown>(profile.threads_analyzed);
  const settingEntries = settingsAdviceFromProfile(profile);
  const datapacksFromContext = array<UnknownRecord>(context.datapacks);
  const datapacks = datapacksFromContext.length
    ? datapacksFromContext
    : array<UnknownRecord>(capture.datapacks);
  const datapackCount = datapacks.filter((row) => text(row.id) !== '_truncated').length;
  const datapacksTruncated = datapacks.some((row) => text(row.id) === '_truncated');

  const cpuPercent =
    text(cpu.usage_unit) === 'percent' ? numeric(cpu.process_1m, NaN) : numeric(cpu.process_1m, NaN) * 100;
  const usedMb = numeric(heap.used_mb, NaN);
  const maxMb = numeric(heap.max_mb, NaN);
  const ramUsed = numeric(memory.physical_used_gb, NaN);
  const ramTotal = numeric(memory.physical_total_gb, NaN);
  const swapUsed = numeric(memory.swap_used_gb, NaN);
  const swapTotal = numeric(memory.swap_total_gb, NaN);
  const ramPct = ramTotal > 0 && Number.isFinite(ramUsed) ? (ramUsed / ramTotal) * 100 : NaN;
  const swapPct = swapTotal > 0 && Number.isFinite(swapUsed) ? (swapUsed / swapTotal) * 100 : NaN;
  const heapPct =
    Number.isFinite(usedMb) && Number.isFinite(maxMb) && maxMb > 0
      ? Math.max(0, Math.min(100, (usedMb / maxMb) * 100))
      : NaN;
  const gcCount = numeric(gc.total_collections, NaN);
  const pingMean = numeric(ping.mean, NaN);

  const hasCpuGauge = Number.isFinite(cpuPercent);
  const hasHeapGauge = Number.isFinite(usedMb) && Number.isFinite(maxMb) && maxMb > 0;
  const hasRamGauge = ramTotal > 0 && Number.isFinite(ramPct);
  const hasSwapGauge = swapTotal > 0 && Number.isFinite(swapPct);
  const hasGcGauge = Number.isFinite(gcCount) && gcCount > 0;
  const hasPingGauge = Number.isFinite(pingMean) && pingMean > 0;
  const hasAnyGauge =
    hasCpuGauge || hasHeapGauge || hasRamGauge || hasSwapGauge || hasGcGauge || hasPingGauge;

  const threadList = threads.map((value) => text(value)).filter(Boolean).join(', ');
  const hostExtras = [
    text(cpu.model) ? { label: 'CPU model', value: text(cpu.model) } : null,
    Number.isFinite(numeric(network.tx_mb_per_sec_mean, NaN)) && numeric(network.tx_mb_per_sec_mean) > 0
      ? { label: 'TX mean', value: `${numeric(network.tx_mb_per_sec_mean).toFixed(2)} MB/s` }
      : null,
  ].filter(Boolean) as Array<{ label: string; value: string }>;

  const intervalUs = numeric(settings.interval_us ?? windowData.sample_interval_us, NaN);
  const treeValueUnitRaw = text(callTree.value_unit);
  const treeValueUnit = treeValueUnitRaw || (text(profile.mode) === 'allocation' ? 'bytes' : 'ms');
  const analysisVersion = numeric(profile.analysis_version, NaN);
  const capturedAt = text(profile.captured_at);
  const creator = text(capture.creator);
  const creatorType = text(capture.creator_type);
  const mode = text(profile.mode ?? platform.mode);
  const sizeBytes = numeric(profile.size_bytes, NaN);
  const minecraft = text(platform.minecraft);
  const loader = `${text(platform.loader)} ${text(platform.loader_version)}`.trim();
  const engine = text(settings.engine ?? profile.engine);
  const aggregator = text(settings.aggregator);
  const threadFilter = text(settings.thread_filter);
  const sourcePath = text(profile.source_path);

  const hasMetaContent = Boolean(
    sourcePath ||
      capturedAt ||
      creator ||
      mode ||
      (Number.isFinite(sizeBytes) && sizeBytes > 0) ||
      minecraft ||
      loader ||
      engine ||
      aggregator ||
      threadFilter ||
      (Number.isFinite(intervalUs) && intervalUs > 0) ||
      threadList ||
      treeValueUnitRaw ||
      (Number.isFinite(analysisVersion) && analysisVersion > 0) ||
      hostExtras.length,
  );

  if (!hasAnyGauge && !hasMetaContent && !settingEntries.length) {
    return (
      <DeskSparkFrame
        eyebrow="Host snapshot"
        title="No technical metadata"
        summary="This capture didn't include sampler or JVM details."
        main={<p className="m-0 font-mono text-xs text-muted-foreground">Nothing to show.</p>}
      />
    );
  }

  const vitalsCaptionParts = ['Heap is JVM memory · RAM/Swap are host physical memory'];
  if (ramTotal > 0 && Number.isFinite(ramUsed)) {
    vitalsCaptionParts.push(`RAM ${ramUsed.toFixed(1)}/${ramTotal.toFixed(1)} GiB`);
  }
  if (swapTotal > 0 && Number.isFinite(swapUsed)) {
    vitalsCaptionParts.push(`Swap ${swapUsed.toFixed(1)}/${swapTotal.toFixed(1)} GiB`);
  }

  return (
    <DeskSparkFrame
      eyebrow="Host snapshot"
      title="CPU, heap, and memory during this capture"
      summary="These numbers describe the machine while Spark was sampling — useful context, not a full capacity report."
      main={
        <>
          {hasAnyGauge ? (
            <>
              <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3" aria-label="Host vitals">
                {hasCpuGauge ? (
                  <RingGauge
                    value={cpuPercent}
                    max={100}
                    centerValue={Number(cpuPercent.toFixed(0))}
                    ink={techGaugeInkCpu(cpuPercent)}
                    label="CPU"
                    sizeClassName="mx-auto aspect-square max-h-[220px] w-full"
                  />
                ) : null}
                {hasHeapGauge ? (
                  <div>
                    <RingGauge
                      value={usedMb}
                      max={maxMb}
                      centerValue={Number(heapPct.toFixed(0))}
                      unit="%"
                      ink={techGaugeInkRam(heapPct)}
                      label="Heap"
                      sizeClassName="mx-auto aspect-square max-h-[220px] w-full"
                    />
                    <p className="m-0 mt-2 text-center font-mono text-[10px] text-muted-foreground">
                      {usedMb.toFixed(0)} / {maxMb.toFixed(0)} MB
                    </p>
                  </div>
                ) : null}
                {hasRamGauge ? (
                  <div title={`${ramUsed.toFixed(2)} / ${ramTotal.toFixed(2)} GiB`}>
                    <RingGauge
                      value={ramPct}
                      max={100}
                      centerValue={Number(ramPct.toFixed(0))}
                      ink={techGaugeInkRam(ramPct)}
                      label="RAM"
                      sizeClassName="mx-auto aspect-square max-h-[220px] w-full"
                    />
                  </div>
                ) : null}
                {hasSwapGauge ? (
                  <div title={`${swapUsed.toFixed(2)} / ${swapTotal.toFixed(2)} GiB`}>
                    <RingGauge
                      value={swapPct}
                      max={100}
                      centerValue={Number(swapPct.toFixed(0))}
                      ink={techGaugeInkSwap(swapPct)}
                      label="Swap"
                      sizeClassName="mx-auto aspect-square max-h-[220px] w-full"
                    />
                  </div>
                ) : null}
                {hasGcGauge ? (
                  <div title={`${gcCount.toLocaleString()} collections during capture`}>
                    <RingGauge
                      value={Math.min(gcCount, 2000)}
                      max={2000}
                      centerValue={gcCount}
                      suffix=""
                      ink={techGaugeInkGc(gcCount)}
                      label="GC"
                      sizeClassName="mx-auto aspect-square max-h-[220px] w-full"
                    />
                  </div>
                ) : null}
                {hasPingGauge ? (
                  <RingGauge
                    value={Math.min(pingMean, 250)}
                    max={250}
                    centerValue={Number(pingMean.toFixed(0))}
                    unit="ms"
                    ink={techGaugeInkPing(pingMean)}
                    label="Ping"
                    sizeClassName="mx-auto aspect-square max-h-[220px] w-full"
                  />
                ) : null}
              </div>
              <p className="m-0 mt-3 font-mono text-[10px] text-muted-foreground">
                {vitalsCaptionParts.join(' · ')}
              </p>
            </>
          ) : null}
          {settingEntries.length ? (
            <div className={hasAnyGauge ? 'mt-4' : undefined}>
              <SectionLabel>Selected server settings</SectionLabel>
              <p className="m-0 mt-1 font-mono text-xs text-muted-foreground">
                Adaptive advice from this capture&apos;s CPU, heap, RAM, and player load.
              </p>
              <div className="mt-3 overflow-x-auto">
                <table className="w-full min-w-[48rem] border-collapse font-mono text-xs">
                  <thead>
                    <tr className="border-b border-border text-left text-[10px] uppercase tracking-wider text-muted-foreground">
                      <th className="pb-2 pr-3 font-normal">Setting</th>
                      <th className="pb-2 pr-3 font-normal">Current</th>
                      <th className="pb-2 pr-3 font-normal">Recommended</th>
                      <th className="pb-2 pr-3 font-normal">Usual band</th>
                      <th className="pb-2 font-normal">Advice</th>
                    </tr>
                  </thead>
                  <tbody>
                    {settingEntries.map((row) => (
                      <tr
                        key={row.key}
                        className={cn('border-b border-border/60', settingToneBorder(row.tone))}
                        title={row.hint}
                      >
                        <td className="py-2 pr-3 align-top">
                          <p className="m-0 font-semibold text-foreground">{row.title}</p>
                          <code className="text-[10px] text-muted-foreground">{row.key}</code>
                        </td>
                        <td className="py-2 pr-3 align-top text-foreground">{row.current || '—'}</td>
                        <td
                          className={cn(
                            'py-2 pr-3 align-top',
                            row.tone === 'warn' ? 'text-[color:var(--wt-warn)]' : 'text-foreground',
                          )}
                        >
                          {row.recommended}
                        </td>
                        <td className="py-2 pr-3 align-top text-muted-foreground">{row.band || '—'}</td>
                        <td className="py-2 align-top text-muted-foreground">{row.hint}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          ) : (
            <p
              className={cn(
                'm-0 font-mono text-xs text-muted-foreground',
                hasAnyGauge ? 'mt-4' : undefined,
              )}
            >
              No server.properties settings were captured in this profile.
            </p>
          )}
        </>
      }
      aside={
        <div className="flex flex-col gap-4">
          {hasMetaContent ? (
            <div>
              <SectionLabel>How this profile was taken</SectionLabel>
              <p className="m-0 mt-1 font-mono text-xs text-muted-foreground">
                Useful if you need to reproduce or compare this capture.
              </p>
              <div className="mt-3 flex flex-col gap-3">
                {sourcePath ? <MetaFact label="Source path" value={sourcePath} /> : null}
                <div className="grid gap-3 md:grid-cols-2">
                  <div className="flex flex-col gap-2">
                    <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
                      Capture
                    </p>
                    {capturedAt ? <MetaFact label="Captured" value={fmtDate(capturedAt)} /> : null}
                    {creator || creatorType ? (
                      <MetaFact
                        label="Creator"
                        value={`${creator || 'unknown'} (${creatorType || 'unknown'})`}
                      />
                    ) : null}
                    {mode ? <MetaFact label="Mode" value={mode} /> : null}
                    {Number.isFinite(sizeBytes) && sizeBytes > 0 ? (
                      <MetaFact label="File size" value={fmtBytes(sizeBytes)} />
                    ) : profile.size_bytes != null ? (
                      <MetaFact label="File size" value="Not reported" />
                    ) : null}
                  </div>
                  <div className="flex flex-col gap-2">
                    <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
                      Platform
                    </p>
                    {minecraft ? <MetaFact label="Minecraft" value={minecraft} /> : null}
                    {loader ? <MetaFact label="Loader" value={loader} /> : null}
                  </div>
                  <div className="flex flex-col gap-2">
                    <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
                      Profiler
                    </p>
                    {engine ? <MetaFact label="Engine" value={engine} /> : null}
                    {aggregator ? <MetaFact label="Aggregator" value={aggregator} /> : null}
                    {threadFilter ? <MetaFact label="Thread filter" value={threadFilter} /> : null}
                    {Number.isFinite(intervalUs) && intervalUs > 0 ? (
                      <MetaFact label="Interval" value={`${intervalUs} µs`} />
                    ) : null}
                    {threadList ? <MetaFact label="Analyzed threads" value={threadList} /> : null}
                    {treeValueUnitRaw || mode ? (
                      <MetaFact label="Tree value unit" value={treeValueUnit} />
                    ) : null}
                    {Number.isFinite(analysisVersion) && analysisVersion > 0 ? (
                      <MetaFact label="Analysis schema" value={`v${analysisVersion}`} />
                    ) : null}
                  </div>
                  {hostExtras.length ? (
                    <div className="flex flex-col gap-2">
                      <p className="m-0 font-mono text-[10px] uppercase tracking-wider text-muted-foreground">
                        Host
                      </p>
                      {hostExtras.map((row) => (
                        <MetaFact key={row.label} label={row.label} value={row.value} />
                      ))}
                    </div>
                  ) : null}
                </div>
              </div>
            </div>
          ) : null}
          <div>
            <SectionLabel>Heap dump (optional)</SectionLabel>
            <p className="m-0 mt-1 font-mono text-xs text-muted-foreground">
              Only shown when a matching heap snapshot was taken within about 15 minutes.
            </p>
            {heapEntries.length ? (
              <div className="mt-3 flex flex-col gap-2">
                {heapEntries.map((row, index) => (
                  <div
                    key={`${text(row.type)}:${index}`}
                    className="flex flex-wrap items-center justify-between gap-2"
                  >
                    <span className="font-mono text-xs text-foreground">{text(row.type)}</span>
                    <code className="font-mono text-[10px] text-muted-foreground">
                      {numeric(row.size_mb).toFixed(1)} MB · {numeric(row.instances)} instances ·{' '}
                      {text(row.mod_id, 'unknown')}
                    </code>
                  </div>
                ))}
              </div>
            ) : (
              <p className="m-0 mt-3 font-mono text-xs text-muted-foreground">
                No nearby heap dump. A normal CPU profile is not treated as memory proof by itself.
              </p>
            )}
          </div>
          {datapacks.length ? (
            <div>
              <SectionLabel>Datapacks</SectionLabel>
              <p className="m-0 mt-1 font-mono text-xs text-muted-foreground">
                Loaded packs Spark reported for this capture (capped list).
              </p>
              <dl className="m-0 mt-3 flex flex-col gap-2">
                <div className="flex flex-wrap items-baseline justify-between gap-2">
                  <dt className="font-mono text-xs text-muted-foreground">Count</dt>
                  <dd className="m-0 font-mono text-xs text-foreground">
                    {`${datapackCount}${datapacksTruncated ? '+' : ''}`}
                  </dd>
                </div>
                {datapacks.slice(0, 16).map((row) => (
                  <div
                    key={text(row.id)}
                    className="flex flex-wrap items-baseline justify-between gap-2"
                  >
                    <dt className="font-mono text-xs text-foreground">{text(row.name, text(row.id))}</dt>
                    <dd className="m-0 font-mono text-[10px] text-muted-foreground">
                      {text(row.id)}
                      {text(row.source) ? ` · ${text(row.source)}` : ''}
                    </dd>
                  </div>
                ))}
              </dl>
            </div>
          ) : null}
        </div>
      }
    />
  );
}
