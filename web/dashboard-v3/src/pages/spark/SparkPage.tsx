import { useEffect, useMemo, useRef, useState, type FormEvent } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Link } from 'wouter';
import { navigate, useSearch } from 'wouter/use-browser-location';
import { getJson, postBinary, postJson } from '../../api/client';
import { KEYS, afterSparkWrite } from '../../api/keys';
import type { WireServerFacts, WireSparkProfile, WireSparkProfiles, WireSparkTree } from '../../api/wire.gen';
import { hrefFor, sparkParams, type SparkView } from '../../app/pages';
import { useOverviewMeta } from '../../app/shellData';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { Panel } from '../../kit/Panel';
import { Segmented } from '../../kit/Segmented';
import { ErrorPanel } from '../../kit/ErrorPanel';
import { PageSkeleton } from '../../kit/Skeleton';
import { EmptyState, ErrorState, LoadingState } from '../../kit/States';
import { Tag } from '../../kit/Tag';
import { useToast } from '../../kit/Toast';
import { CHUNK_LEGEND, chunkFill, timelineStrip } from './boardView';
import { SparkComparePanel } from './SparkComparePanel';
import { SparkTimelineStrip } from './SparkTimelineStrip';
import {
  SPARK_ALPHA_BANNER,
  SPARK_CAPTURE_COMMAND,
  SPARK_TREE_MAX_NODES,
  SPARK_VIEW_CHIPS,
  buildSparkView,
  isProfileMissing,
  pickDefaultSparkPath,
  sparkIngestError,
  sparkInstallStatus,
} from './view';
import './spark.css';

const VIEW_ONLY_TITLE = 'Viewer accounts cannot import or upload profiles.';

type IngestResponse = {
  ok?: boolean;
  source_path?: string;
};

export default function SparkPage() {
  const search = useSearch();
  const params = sparkParams(search);
  const { session } = useSession();
  const qc = useQueryClient();
  const toast = useToast();
  const canWrite = Boolean(session?.can_write);
  const timeZone = session?.ui_timezone;
  const metaQ = useOverviewMeta();

  const fileRef = useRef<HTMLInputElement>(null);
  const [importUrl, setImportUrl] = useState('');
  const [ingestBusy, setIngestBusy] = useState(false);
  const [ingestMsg, setIngestMsg] = useState<{ text: string; isError: boolean; sourcesHref?: string } | null>(null);
  const [sourceMetric, setSourceMetric] = useState<'own' | 'involvement'>('own');
  const [selectedChunkKey, setSelectedChunkKey] = useState<string | undefined>(undefined);
  const [expandedTreeIds, setExpandedTreeIds] = useState<Record<string, boolean> | undefined>(undefined);

  useEffect(() => {
    document.title = 'Spark, WatchTower';
  }, []);

  const profilesQ = useQuery({
    queryKey: KEYS.sparkProfiles,
    queryFn: () => getJson<WireSparkProfiles>('/api/spark/profiles'),
    retry: false,
  });
  const factsQ = useQuery({
    queryKey: KEYS.serverFacts,
    queryFn: () => getJson<WireServerFacts>('/api/server-facts'),
    staleTime: 60_000,
    retry: false,
  });
  const installStatus = useMemo(() => sparkInstallStatus(factsQ.data?.spark), [factsQ.data?.spark]);

  const index = profilesQ.data;
  const requested = params.profile ?? '';
  const defaultPath = useMemo(() => pickDefaultSparkPath(index), [index]);
  const missing = isProfileMissing(requested, index);
  const selectedPath = missing ? '' : requested || defaultPath;
  const view = params.view;

  useEffect(() => {
    if (!profilesQ.isSuccess || requested || !defaultPath) return;
    navigate(hrefFor('spark', { profile: defaultPath, view }), { replace: true });
  }, [profilesQ.isSuccess, requested, defaultPath, view]);

  useEffect(() => {
    setSelectedChunkKey(undefined);
    setExpandedTreeIds(undefined);
  }, [selectedPath]);

  const sparkEnabled = !index || (index.spark_enabled !== false && index.enabled !== false);
  const profileQ = useQuery({
    queryKey: KEYS.sparkProfile(selectedPath),
    queryFn: () => getJson<WireSparkProfile>('/api/spark/profile', { path: selectedPath }),
    enabled: Boolean(selectedPath) && !missing && sparkEnabled,
    retry: false,
  });

  const treeQ = useQuery({
    queryKey: KEYS.sparkTree(selectedPath),
    queryFn: () =>
      getJson<WireSparkTree>('/api/spark/tree', {
        path: selectedPath,
        max_nodes: String(SPARK_TREE_MAX_NODES),
      }),
    enabled: view === 'mods' && Boolean(selectedPath) && !missing && sparkEnabled,
    retry: false,
  });

  const vm = useMemo(
    () =>
      buildSparkView({
        index,
        profile: profileQ.data,
        tree: treeQ.data,
        requestedPath: requested,
        selectedPath,
        view,
        sourceMetric,
        selectedChunkKey,
        findingFilter: params.finding,
        sourceFilter: params.source,
        timeZone,
        modCount: metaQ.data?.running_mod_count,
        expandedTreeIds,
      }),
    [
      index,
      profileQ.data,
      treeQ.data,
      requested,
      selectedPath,
      view,
      sourceMetric,
      selectedChunkKey,
      params.finding,
      params.source,
      timeZone,
      metaQ.data?.running_mod_count,
      expandedTreeIds,
    ],
  );

  function selectProfile(path: string) {
    navigate(hrefFor('spark', { profile: path, view }));
  }

  function selectView(nextView: SparkView) {
    if (!selectedPath) return;
    navigate(hrefFor('spark', { profile: selectedPath, view: nextView }));
  }

  function refreshAll() {
    void profilesQ.refetch();
    if (selectedPath && !missing && sparkEnabled) {
      void profileQ.refetch();
      if (view === 'mods') void treeQ.refetch();
    }
  }

  async function onImportSubmit(e: FormEvent) {
    e.preventDefault();
    const trimmed = importUrl.trim();
    if (!canWrite || ingestBusy || !trimmed) return;
    setIngestBusy(true);
    setIngestMsg(null);
    try {
      const res = await postJson<IngestResponse>('/api/spark/import', { url: trimmed });
      await afterSparkWrite(qc, res?.source_path);
      setImportUrl('');
      setIngestMsg({ text: 'Imported Spark profile.', isError: false });
      toast.show({ id: 'spark-import', text: 'Spark profile imported.' });
      if (res?.source_path) {
        navigate(hrefFor('spark', { profile: res.source_path, view: 'findings' }));
      }
    } catch (err) {
      const mapped = sparkIngestError(err);
      setIngestMsg({
        text: mapped.message,
        isError: true,
        sourcesHref: mapped.isTurnedOff ? mapped.sourcesHref : undefined,
      });
    } finally {
      setIngestBusy(false);
    }
  }

  async function onUploadFile(file: File) {
    if (!canWrite || ingestBusy) return;
    if (file.size === 0) {
      setIngestMsg({ text: 'That file is empty.', isError: true });
      if (fileRef.current) fileRef.current.value = '';
      return;
    }
    setIngestBusy(true);
    setIngestMsg(null);
    try {
      const res = await postBinary<IngestResponse>('/api/spark/upload', file, { name: file.name });
      await afterSparkWrite(qc, res?.source_path);
      setIngestMsg({ text: `Uploaded ${file.name}.`, isError: false });
      toast.show({ id: 'spark-upload', text: `Uploaded ${file.name}.` });
      if (res?.source_path) {
        navigate(hrefFor('spark', { profile: res.source_path, view: 'findings' }));
      }
    } catch (err) {
      const mapped = sparkIngestError(err);
      setIngestMsg({ text: mapped.message, isError: true });
    } finally {
      if (fileRef.current) fileRef.current.value = '';
      setIngestBusy(false);
    }
  }

  function toggleTreeNode(id: string) {
    setExpandedTreeIds((prev) => {
      const next: Record<string, boolean> = prev
        ? { ...prev }
        : Object.fromEntries(vm.mods.treeRows.filter((r) => r.expanded).map((r) => [r.id, true]));
      next[id] = !next[id];
      return next;
    });
  }

  const tick = useMemo(() => timelineStrip(vm.timeline.rows, timeZone), [vm.timeline.rows, timeZone]);
  const refreshing = profilesQ.isFetching || profileQ.isFetching || treeQ.isFetching;

  return (
    <div className="page">
      <header className="t-head">
        <h1 className="t-title">Spark</h1>
        <Button kind="ghost" small onClick={refreshAll} disabled={refreshing || ingestBusy}>
          {refreshing ? 'Refreshing...' : 'Refresh'}
        </Button>
      </header>

      <p className="sp-alpha" role="status">
        <Tag tone="neutral">Alpha</Tag>
        <span>{SPARK_ALPHA_BANNER}</span>
      </p>

      {installStatus ? (
        <p className="sp-alpha" role="status">
          <Tag tone={installStatus.installed ? 'good' : 'needs'}>
            {installStatus.installed ? 'Installed' : 'Not installed'}
          </Tag>
          <span>{installStatus.text}</span>
          {installStatus.modrinthUrl ? (
            <a href={installStatus.modrinthUrl} target="_blank" rel="noreferrer" className="in-link">
              Get Spark on Modrinth
            </a>
          ) : null}
        </p>
      ) : null}

      {profilesQ.isPending && !index ? <PageSkeleton page="spark" what="Spark profiles" /> : null}

      {profilesQ.isError && !index ? (
        <ErrorPanel page="spark" error={profilesQ.error} onRetry={() => void profilesQ.refetch()} />
      ) : null}

      {vm.status === 'disabled' ? (
        <Panel>
          <EmptyState title="Install and enable Spark, then capture">
            Spark profiles show where server time went during lag. Capture a short profile while ticks are slow, then
            return here to read it.
            <br />
            <code className="sp-code">{SPARK_CAPTURE_COMMAND}</code>
          </EmptyState>
        </Panel>
      ) : null}

      {index && vm.status !== 'disabled' ? (
        <div className="sp-layout">
          <Panel title="Profiles" note={String(vm.profiles.length)} flush>
            {vm.profiles.length > 0 ? (
              <ul className="sp-prof-list">
                {vm.profiles.map((p) => (
                  <li key={p.sourcePath} className="sp-prof-item">
                    <button
                      type="button"
                      className="sp-prof-btn"
                      aria-current={p.selected ? 'true' : undefined}
                      onClick={() => selectProfile(p.sourcePath)}
                    >
                      <span className="sp-prof-when">{p.when}</span>
                      <span className="sp-prof-how">{p.how}</span>
                      <span className="sp-prof-file">{p.sourceFile}</span>
                    </button>
                  </li>
                ))}
              </ul>
            ) : (
              <div style={{ padding: '16px 20px', fontSize: 14, color: 'var(--mute)' }}>
                No saved profiles found yet.
              </div>
            )}

            <div className="sp-ingest">
              <div className="sp-ingest-title">Open another profile</div>
              <form className="sp-ingest-form" onSubmit={onImportSubmit}>
                <label htmlFor="sp-url" className="sr-only">
                  spark.lucko.me URL
                </label>
                <input
                  id="sp-url"
                  type="url"
                  className="sp-input"
                  value={importUrl}
                  onChange={(e) => setImportUrl(e.target.value)}
                  placeholder="spark.lucko.me URL"
                  disabled={!canWrite || ingestBusy}
                  title={canWrite ? undefined : VIEW_ONLY_TITLE}
                />
                <div className="sp-ingest-actions">
                  <Button
                    kind="ghost"
                    small
                    type="submit"
                    disabled={!canWrite || ingestBusy || !importUrl.trim()}
                    title={canWrite ? undefined : VIEW_ONLY_TITLE}
                  >
                    Load profile
                  </Button>
                  <input
                    ref={fileRef}
                    type="file"
                    accept=".sparkprofile,application/octet-stream"
                    className="sr-only"
                    aria-label="Upload .sparkprofile file"
                    disabled={!canWrite || ingestBusy}
                    onChange={(e) => {
                      const file = e.target.files?.[0];
                      if (file) void onUploadFile(file);
                    }}
                  />
                  <Button
                    kind="ghost"
                    small
                    type="button"
                    disabled={!canWrite || ingestBusy}
                    title={canWrite ? undefined : VIEW_ONLY_TITLE}
                    onClick={() => fileRef.current?.click()}
                  >
                    Upload file
                  </Button>
                </div>
              </form>

              {ingestMsg ? (
                <p
                  role="status"
                  className={`sp-ingest-status${ingestMsg.isError ? ' sp-ingest-status-err' : ''}`}
                >
                  {ingestMsg.text}{' '}
                  {ingestMsg.sourcesHref ? (
                    <Link className="sp-link" href={ingestMsg.sourcesHref}>
                      Open Internet use
                    </Link>
                  ) : null}
                </p>
              ) : null}
            </div>
          </Panel>

          <Panel flush>
            {vm.status === 'empty' ? (
              <EmptyState title="No profiles yet">
                Capture a profile on the server, paste a spark.lucko.me link, or upload a .sparkprofile file on the
                left.
                <br />
                <code className="sp-code">{SPARK_CAPTURE_COMMAND}</code>
              </EmptyState>
            ) : vm.status === 'missing' ? (
              <EmptyState title="Could not load profile">
                That profile is not in the saved list. Pick another profile on the left.
              </EmptyState>
            ) : profileQ.isPending && !profileQ.data ? (
              <LoadingState what="Spark profile" />
            ) : profileQ.isError ? (
              <ErrorState
                error={profileQ.error}
                action={
                  <Button kind="ghost" small onClick={() => void profileQ.refetch()}>
                    Try again
                  </Button>
                }
              />
            ) : (
              <>
                <div className="sp-chips" role="group" aria-label="Spark workspace views">
                  {SPARK_VIEW_CHIPS.map((chip) => (
                    <button
                      key={chip.id}
                      type="button"
                      className="sp-chip"
                      aria-pressed={view === chip.id}
                      onClick={() => selectView(chip.id)}
                    >
                      {chip.label}
                    </button>
                  ))}
                </div>

                <section className="sp-summary" aria-label="Profile summary">
                  <h2 className="t-answer sp-headline">{vm.headline}</h2>
                  <p className="sp-subline">{vm.subline}</p>
                </section>

                <div className="sp-work-body">
                  {view === 'findings' ? (
                    <>
                      <dl className="sp-facts">
                        {vm.findings.facts.map((f) => (
                          <div key={f.label} className="sp-fact">
                            <dt>{f.label}</dt>
                            <dd>{f.value}</dd>
                          </div>
                        ))}
                      </dl>

                      <div>
                        <h3 className="sp-sec-title">Biggest costs</h3>
                        {vm.findings.biggestCosts.length > 0 ? (
                          <ol className="sp-costs">
                            {vm.findings.biggestCosts.map((c) => (
                              <li key={c.modId}>
                                <span>{c.name}</span>{' '}
                                <span className="sp-mono" style={{ color: 'var(--mute)' }}>
                                  {c.pctText}
                                </span>
                              </li>
                            ))}
                          </ol>
                        ) : (
                          <p className="sp-sec-note">No mod costs recorded.</p>
                        )}
                        {vm.viewerUrl ? (
                          <p style={{ marginTop: 10 }}>
                            <a
                              href={vm.viewerUrl}
                              target="_blank"
                              rel="noopener noreferrer"
                              className="sp-link"
                            >
                              Open this profile on spark.lucko.me
                            </a>
                          </p>
                        ) : null}
                      </div>

                      <div className="sp-findings-block">
                        <h3 className="sr-only">Findings</h3>
                        {vm.findings.items.length > 0 ? (
                          <ol className="sp-list">
                            {vm.findings.items.map((f) => (
                              <li
                                key={f.id}
                                className={`sp-finding-row${f.highlighted ? ' sp-finding-row-hi' : ''}`}
                              >
                                <div className="sp-finding-head">
                                  <Tag tone={f.tone}>{f.tag}</Tag>
                                  <span className="sp-finding-title">{f.title}</span>
                                </div>
                                <p className="sp-finding-detail">{f.detail}</p>
                                {f.evidenceLines.length > 0 ? (
                                  <p className="sp-meta-lines">{f.evidenceLines.join(' | ')}</p>
                                ) : null}
                                {f.limitations.length > 0 ? (
                                  <p className="sp-sec-note" style={{ marginTop: 6, marginBottom: 0 }}>
                                    Limit: {f.limitations.join(' ')}
                                  </p>
                                ) : null}
                              </li>
                            ))}
                          </ol>
                        ) : (
                          <p className="sp-sec-note">No findings reported for this capture.</p>
                        )}
                      </div>

                      <div className="sp-evidence-grid">
                        <div>
                          <div className="sp-evidence-k">What happened</div>
                          <div className="sp-evidence-v">{vm.findings.evidenceSummary.whatHappened}</div>
                        </div>
                        <div>
                          <div className="sp-evidence-k">Why WatchTower says this</div>
                          <div className="sp-evidence-v">{vm.findings.evidenceSummary.whySaysThis}</div>
                        </div>
                        <div>
                          <div className="sp-evidence-k">Try this next</div>
                          <div className="sp-evidence-v">{vm.findings.evidenceSummary.doThisNext}</div>
                        </div>
                        <div>
                          <div className="sp-evidence-k">What this cannot prove</div>
                          <div className="sp-evidence-v">{vm.findings.evidenceSummary.cannotProve}</div>
                        </div>
                      </div>

                      {vm.findings.recommendations.length > 0 ? (
                        <div>
                          <h3 className="sp-sec-title">Recommended next steps</h3>
                          <ol className="sp-list">
                            {vm.findings.recommendations.map((rec) => (
                              <li key={rec.id} className="sp-finding-row">
                                <div className="sp-finding-title">{rec.title}</div>
                                <p className="sp-finding-detail">{rec.detail}</p>
                                {rec.actions.length > 0 ? (
                                  <p className="sp-meta-lines">{rec.actions.join(' | ')}</p>
                                ) : null}
                                {rec.reversibleActions.length > 0 ? (
                                  <p className="sp-sec-note" style={{ marginTop: 6, marginBottom: 0 }}>
                                    Before acting: {rec.reversibleActions.join(' ')}
                                  </p>
                                ) : null}
                              </li>
                            ))}
                          </ol>
                        </div>
                      ) : null}
                    </>
                  ) : null}

                  {view === 'mods' ? (
                    <>
                      <div>
                        <div className="sp-mods-head">
                          <h3 className="sp-sec-title" style={{ margin: 0 }}>
                            Share of the server thread, by mod
                          </h3>
                          <Segmented
                            label="Thread share mode"
                            value={sourceMetric}
                            onChange={(id) => setSourceMetric(id === 'involvement' ? 'involvement' : 'own')}
                            items={[
                              { id: 'own', label: 'Own code' },
                              { id: 'involvement', label: 'On the stack' },
                            ]}
                          />
                        </div>

                        {vm.mods.sources.length > 0 ? (
                          <>
                            <ul className="sp-list" style={{ marginTop: 12 }}>
                              {vm.mods.sources.map((s) => (
                                <li
                                  key={s.modId}
                                  className={`sp-bar-row${s.highlighted ? ' sp-bar-row-hi' : ''}`}
                                >
                                  <span>{s.name}</span>
                                  <span className="sp-bar-track" aria-hidden="true">
                                    <span
                                      className={`sp-bar-fill${
                                        s.isPlatform
                                          ? ' sp-bar-fill-plat'
                                          : s.isTop
                                            ? ' sp-bar-fill-top'
                                            : ''
                                      }`}
                                      style={{ width: `${s.barWidthPct}%` }}
                                    />
                                  </span>
                                  <span className="sp-mono" style={{ textAlign: 'right' }}>
                                    {s.pctText}
                                  </span>
                                </li>
                              ))}
                            </ul>
                            <div className="sp-legend" aria-hidden="true">
                              <span className="sp-legend-item">
                                <span className="sp-swatch" style={{ background: 'var(--needs-fill)' }} />
                                Biggest share
                              </span>
                              <span className="sp-legend-item">
                                <span className="sp-swatch" style={{ background: 'var(--ink)' }} />
                                Other mods
                              </span>
                              <span className="sp-legend-item">
                                <span className="sp-swatch" style={{ background: 'var(--faint)' }} />
                                Game, loader or shared library
                              </span>
                            </div>
                          </>
                        ) : (
                          <p className="sp-sec-note" style={{ marginTop: 12 }}>
                            No mod share rollups recorded in this capture.
                          </p>
                        )}
                      </div>

                      <div>
                        <h3 className="sp-sec-title" id="sp-tree-heading">
                          Where the server thread spends its time
                        </h3>
                        {treeQ.isPending ? (
                          <LoadingState what="call tree" />
                        ) : treeQ.isError ? (
                          <ErrorState
                            error={treeQ.error}
                            action={
                              <Button kind="ghost" small onClick={() => void treeQ.refetch()}>
                                Try again
                              </Button>
                            }
                          />
                        ) : vm.mods.treeRows.length > 0 ? (
                          <>
                            {vm.mods.treeTruncated ? (
                              <p className="sp-sec-note">
                                Call tree trimmed at {vm.mods.returnedNodes.toLocaleString('en-US')} nodes so the page
                                stays responsive.
                              </p>
                            ) : null}
                            {vm.mods.caveats.length > 0 ? (
                              <p className="sp-sec-note">{vm.mods.caveats.join(' ')}</p>
                            ) : null}
                            <ul className="sp-list sp-tree" aria-labelledby="sp-tree-heading">
                              {vm.mods.treeRows.map((node) => (
                                <li key={node.id}>
                                  <button
                                    type="button"
                                    className="sp-tree-btn"
                                    data-leaf={!node.hasChildren ? 'true' : undefined}
                                    aria-expanded={node.hasChildren ? node.expanded : undefined}
                                    style={{ paddingLeft: `${24 + node.depth * 18}px` }}
                                    onClick={() => {
                                      if (node.hasChildren) toggleTreeNode(node.id);
                                    }}
                                  >
                                    <svg
                                      className="sp-tree-chev"
                                      aria-hidden="true"
                                      width="12"
                                      height="12"
                                      viewBox="0 0 16 16"
                                      fill="none"
                                      stroke="currentColor"
                                      strokeWidth="2.2"
                                      strokeLinecap="square"
                                      style={{ visibility: node.hasChildren ? 'visible' : 'hidden' }}
                                    >
                                      <path d="M6 3l5 5-5 5" />
                                    </svg>
                                    <span style={{ minWidth: 0, overflowWrap: 'anywhere' }}>
                                      <span className="sp-mono" style={{ fontSize: 13 }}>
                                        {node.label}
                                      </span>{' '}
                                      <span style={{ fontSize: 13, color: 'var(--mute)' }}>{node.modId}</span>
                                      {node.truncatedChildren > 0 ? (
                                        <span style={{ fontSize: 12, color: 'var(--faint)' }}>
                                          {' '}
                                          ({node.truncatedChildren} child calls omitted)
                                        </span>
                                      ) : null}
                                    </span>
                                    <span className="sp-bar-track" aria-hidden="true">
                                      <span
                                        className={`sp-bar-fill${
                                          node.pct >= 30 && node.depth >= 4 ? ' sp-bar-fill-top' : ''
                                        }`}
                                        style={{ width: `${Math.min(100, Math.max(2, node.pct))}%` }}
                                      />
                                    </span>
                                    <span className="sp-mono" style={{ fontSize: 13, textAlign: 'right' }}>
                                      {node.pctText}
                                    </span>
                                  </button>
                                </li>
                              ))}
                            </ul>
                          </>
                        ) : (
                          <p className="sp-sec-note">No call tree nodes available for this profile.</p>
                        )}
                      </div>
                    </>
                  ) : null}

                  {view === 'timeline' ? (
                    <div>
                      <h3 className="sp-sec-title">Tick time while profiling</h3>
                      <p className="sp-sec-note">{tick.caption}</p>
                      <SparkTimelineStrip rows={vm.timeline.rows} timeZone={timeZone} />
                    </div>
                  ) : null}

                  {view === 'world' ? (
                    <>
                      <div>
                        <h3 className="sp-sec-title">{vm.world.dimensionsTitle}</h3>
                        <p className="sp-sec-note">
                          Entity counts and shares per dimension. Spark profiles report entity counts here, not tick
                          time by dimension.
                        </p>
                        {vm.world.dimensions.length > 0 ? (
                          <ul className="sp-list">
                            {vm.world.dimensions.map((d) => (
                              <li key={d.id} className="sp-dim-row">
                                <span style={{ fontWeight: 600 }}>{d.name}</span>
                                <span className="sp-bar-track" aria-hidden="true">
                                  <span
                                    className="sp-bar-fill"
                                    style={{ width: `${Math.min(100, Math.max(2, d.sharePct))}%` }}
                                  />
                                </span>
                                <span className="sp-mono" style={{ textAlign: 'right' }}>
                                  {d.shareText}
                                </span>
                                <span className="sp-dim-note">
                                  {d.entitiesText} entities ({d.topEntitiesNote})
                                </span>
                              </li>
                            ))}
                          </ul>
                        ) : (
                          <p className="sp-sec-note">No dimension entity breakdown recorded.</p>
                        )}
                      </div>

                      <div>
                        <h3 className="sp-sec-title">{vm.world.chunkTitle}</h3>
                        <p className="sp-sec-note">{vm.world.gridNote}</p>
                        {vm.world.cells.length > 0 ? (
                          <div className="sp-chunk-wrap">
                            <div className="sp-chunk-grid" role="group" aria-label="Chunks around the busiest one">
                              {vm.world.cells.map((cell) => {
                                const bg = chunkFill(cell.hasData ? cell.totalEntities : null);
                                return (
                                  <button
                                    key={cell.key}
                                    type="button"
                                    className="sp-chunk-cell"
                                    aria-label={cell.ariaLabel}
                                    aria-pressed={cell.selected}
                                    style={{ background: bg }}
                                    onClick={() => setSelectedChunkKey(cell.key)}
                                  />
                                );
                              })}
                            </div>

                            <div className="sp-chunk-detail" aria-live="polite">
                              {vm.world.selectedChunk ? (
                                <>
                                  <p className="sp-ck-head">{vm.world.selectedChunk.heading}</p>
                                  <p className="sp-ck-body">
                                    Blocks {vm.world.selectedChunk.blockRange}.{' '}
                                    {vm.world.selectedChunk.hasData
                                      ? `Top type: ${vm.world.selectedChunk.topType} (${vm.world.selectedChunk.topCount?.toLocaleString('en-US') ?? '0'}). ${vm.world.selectedChunk.nearestPlayerText}.`
                                      : 'No hotspot entry was emitted for this chunk.'}
                                  </p>
                                  {vm.world.selectedChunk.entityBreakdown.length > 0 ? (
                                    <p className="sp-meta-lines">
                                      {vm.world.selectedChunk.entityBreakdown
                                        .map((e) => `${e.label}: ${e.count.toLocaleString('en-US')}`)
                                        .join(' | ')}
                                    </p>
                                  ) : null}
                                </>
                              ) : null}
                              <p className="sp-legend sp-ck-legend" aria-hidden="true">
                                {CHUNK_LEGEND.map((k) => (
                                  <span key={k.label} className="sp-legend-item">
                                    <span className="sp-swatch" style={{ background: k.background }} />
                                    {k.label}
                                  </span>
                                ))}
                              </p>
                            </div>
                          </div>
                        ) : null}
                      </div>
                    </>
                  ) : null}

                  {view === 'technical' ? (
                    <dl className="sp-tech-dl">
                      {vm.technical.rows.map((row) => (
                        <div key={row.label} style={{ display: 'contents' }}>
                          <dt>{row.label}</dt>
                          <dd>{row.value}</dd>
                        </div>
                      ))}
                    </dl>
                  ) : null}

                  {view === 'compare' ? (
                    <SparkComparePanel
                      enabled={view === 'compare' && vm.status === 'ready'}
                      targetPath={selectedPath}
                      profiles={vm.profiles}
                      timeZone={timeZone}
                    />
                  ) : null}
                </div>
              </>
            )}
          </Panel>
        </div>
      ) : null}

      <p className="sp-foot">Nothing on this page changes the server.</p>
    </div>
  );
}
