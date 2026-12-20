import { Fragment, useEffect, useMemo, useState } from 'react';
import type { KeyboardEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Link } from 'wouter';
import { getJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import type {
  WireLive,
  WireOpsCache,
  WirePerformanceDashboard,
  WirePerformanceRollups,
} from '../../api/wire.gen';
import { Button } from '../../kit/Button';
import { DayColumns, SegmentBar } from '../../kit/charts/boardCharts';
import type { BarTone } from '../../kit/charts/boardChartsView';
import { ErrorPanel } from '../../kit/ErrorPanel';
import { Segmented } from '../../kit/Segmented';
import { PageSkeleton } from '../../kit/Skeleton';
import { EmptyState, ErrorState, LoadingState } from '../../kit/States';
import { useSession } from '../../auth/useSession';
import { Card } from '../insights/Card';
import { formatStorageGb, type StorageNode } from '../insights/storageTree';
import '../insights/insights.css';
import { KIND_LABEL, kindOf, crumbChain, groupSmall, parentPath } from './mapModel';
import { KindSwatch, StorageMap } from './StorageMap';
import { bytesToGb, flattenBrowseRows, type StorageBrowseEntry, type StorageBrowseResponse } from './browseView';
import { buildStorageView } from './view';
import './storage.css';

/** Same tones the Overview disk bar uses (pages/overview/view.ts DISK_TONES), so the two bars read alike. */
const DISK_TONES: Record<string, BarTone> = {
  'seg-backups': 'ink',
  'seg-world': 'ch-disk',
  'seg-rest': 'wash-disk-other',
  'seg-disk-other': 'faint',
  'seg-free': 'ink',
};

const DISK_LABELS: Record<string, string> = {
  'seg-disk-other': 'Other files on the disk',
};

function Details({
  node,
  viewTotalGb,
  onGoInto,
}: {
  node: StorageNode | null;
  viewTotalGb: number;
  onGoInto: (id: string) => void;
}) {
  if (!node) {
    return (
      <div className="in-sel-box st-details" aria-live="polite">
        <p className="in-note-line">Pick a folder to see its size, share and file count here.</p>
      </div>
    );
  }
  const kind = kindOf(node);
  const share = viewTotalGb > 0 ? Math.round((node.gb / viewTotalGb) * 1000) / 10 : 0;
  const canEnter = Boolean(node.children?.length);
  return (
    <div className="in-sel-box st-details" aria-live="polite">
      <p className="st-details-kind">
        <KindSwatch kind={kind} />
        {KIND_LABEL[kind]}
      </p>
      <p className="st-details-name">{node.label}</p>
      <dl className="st-details-facts">
        <div>
          <dt>Size</dt>
          <dd>{formatStorageGb(node.gb)}</dd>
        </div>
        <div>
          <dt>Share of this view</dt>
          <dd>{`${share.toFixed(1)}%`}</dd>
        </div>
        {node.fileCount !== undefined ? (
          <div>
            <dt>Files</dt>
            <dd>{node.fileCount.toLocaleString('en-US')}</dd>
          </div>
        ) : null}
      </dl>
      {node.path !== '-' ? <p className="in-facts st-details-path">{node.path}</p> : null}
      <div className="in-actions">
        {canEnter ? (
          <Button small onClick={() => onGoInto(node.id)}>
            Go into
          </Button>
        ) : null}
        {node.href && node.hrefLabel ? (
          <Link href={node.href} className="in-link">
            {node.hrefLabel}
          </Link>
        ) : null}
      </div>
    </div>
  );
}

export default function StoragePage() {
  const { session } = useSession();
  const zone = session?.ui_timezone;
  const [includeBackups, setIncludeBackups] = useState(true);
  const [spaceMode, setSpaceMode] = useState<'tree' | 'map'>('tree');
  const [zoomPath, setZoomPath] = useState<string[]>(['root']);
  const [browsePath, setBrowsePath] = useState<string>('');
  const [browseExpanded, setBrowseExpanded] = useState<Record<string, boolean>>({});
  const [browseCache, setBrowseCache] = useState<Record<string, StorageBrowseResponse>>({});
  const [selectedBrowse, setSelectedBrowse] = useState<StorageBrowseEntry | null>(null);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [focusTick, setFocusTick] = useState(0);
  const [focusHint, setFocusHint] = useState<string | null>(null);

  useEffect(() => {
    document.title = 'Storage, WatchTower';
  }, []);

  const liveQ = useQuery({ queryKey: KEYS.live, queryFn: () => getJson<WireLive>('/api/live') });
  const opsQ = useQuery({
    queryKey: KEYS.opsCache,
    queryFn: () => getJson<WireOpsCache>('/api/ops-cache'),
    staleTime: 10_000,
  });
  const dashQ = useQuery({
    queryKey: KEYS.performanceDashboard('7d'),
    queryFn: () => getJson<WirePerformanceDashboard>('/api/performance/dashboard', { window: '7d' }),
  });
  const rollupsQ = useQuery({
    queryKey: KEYS.performanceRollups(336),
    queryFn: () => getJson<WirePerformanceRollups>('/api/performance/rollups', { hours: '336' }),
  });
  const browseQ = useQuery({
    queryKey: ['storage-browse', browsePath] as const,
    queryFn: async () => {
      const res = await getJson<StorageBrowseResponse>(
        '/api/storage/browse' as Parameters<typeof getJson>[0],
        browsePath ? { path: browsePath } : undefined,
      );
      setBrowseCache((prev) => ({ ...prev, [res.path]: res }));
      return res;
    },
    staleTime: 30_000,
  });

  const vm = useMemo(
    () =>
      buildStorageView(
        { live: liveQ.data, ops: opsQ.data, dash: dashQ.data, rollups: rollupsQ.data, includeBackups },
        zone,
      ),
    [liveQ.data, opsQ.data, dashQ.data, rollupsQ.data, includeBackups, zone],
  );

  const root = vm.tree.root;
  const chain = useMemo(() => crumbChain(root, zoomPath), [root, zoomPath]);
  const active = chain[chain.length - 1] ?? null;
  const depth = chain.length - 1;

  const viewNodes = useMemo(() => {
    const map = new Map<string, StorageNode>();
    const visit = (n: StorageNode) => {
      map.set(n.id, n);
      n.children?.forEach(visit);
    };
    if (root) visit(root);
    if (active) for (const n of groupSmall(active)) map.set(n.id, n);
    return map;
  }, [root, active]);
  const selectedNode = selectedId ? (viewNodes.get(selectedId) ?? null) : null;

  const goInto = (id: string) => {
    setZoomPath([...chain.map((c) => c.id), id]);
    setSelectedId(null);
    setFocusHint(null);
    setFocusTick((n) => n + 1);
  };
  const goUp = () => {
    if (!active || depth === 0) return;
    setZoomPath(parentPath(chain.map((c) => c.id)));
    setSelectedId(active.id);
    setFocusHint(active.id);
    setFocusTick((n) => n + 1);
  };
  const activeBrowseDoc = browseCache[browsePath] ?? browseQ.data;
  const browseRows = useMemo(
    () => flattenBrowseRows(activeBrowseDoc, browseCache, browseExpanded),
    [activeBrowseDoc, browseCache, browseExpanded],
  );

  const toggleBrowseExpand = async (entry: StorageBrowseEntry) => {
    setSelectedBrowse(entry);
    if (entry.kind !== 'dir' || !entry.has_children) return;
    const willOpen = !browseExpanded[entry.path];
    if (willOpen && !browseCache[entry.path]) {
      try {
        const sub = await getJson<StorageBrowseResponse>(
          '/api/storage/browse' as Parameters<typeof getJson>[0],
          { path: entry.path },
        );
        setBrowseCache((prev) => ({ ...prev, [entry.path]: sub }));
      } catch {
        // leave unexpanded on fetch error
        return;
      }
    }
    setBrowseExpanded((prev) => ({ ...prev, [entry.path]: willOpen }));
  };

  const goBrowseInto = (path: string) => {
    setBrowsePath(path);
    setBrowseExpanded({});
    setSelectedBrowse(null);
  };

  const goBrowseUp = () => {
    if (!browsePath) return;
    const crumbs = activeBrowseDoc?.breadcrumbs ?? [];
    const parent = crumbs.length >= 2 ? crumbs[crumbs.length - 2]!.path : '';
    goBrowseInto(parent);
  };

  const onSectionKeyDown = (e: KeyboardEvent<HTMLElement>) => {
    if (e.key !== 'Escape' || depth === 0) return;
    const t = e.target as HTMLElement;
    if (t.tagName === 'INPUT' || t.tagName === 'SELECT') return;
    e.preventDefault();
    goUp();
  };

  const latestFreeDate = vm.freeSpace14d[vm.freeSpace14d.length - 1]?.date;
  const diskSegmentsBar = vm.tree.diskSegments.map((d) => ({
    id: d.id,
    label: DISK_LABELS[d.id] ?? d.label,
    value: d.gb,
    tone: DISK_TONES[d.id] ?? ('faint' as const),
  }));
  const diskAria = `The disk is ${formatStorageGb(vm.tree.diskTotalGb)}: ${diskSegmentsBar
    .map((s) => `${s.label.toLowerCase()} ${formatStorageGb(s.value)}`)
    .join(', ')}.`;
  const freeDays = vm.freeSpace14d.map((d) => ({
    id: d.date,
    label: d.label,
    name: d.label,
    parts: [{ id: 'free', value: d.freeGb, tone: d.date === latestFreeDate ? ('needs-fill' as const) : ('faint' as const) }],
  }));

  if (liveQ.isPending && !liveQ.data) {
    return (
      <div className="page">
        <header className="in-head">
          <h1 className="t-title">Storage</h1>
        </header>
        {/* Storage has no skeleton of its own; the panel one fits a stack of cards. */}
        <PageSkeleton page="startup" what="Storage" />
      </div>
    );
  }
  if (liveQ.isError && !liveQ.data) {
    return (
      <div className="page">
        <header className="in-head">
          <h1 className="t-title">Storage</h1>
        </header>
        <ErrorPanel what="Storage" asked="the disk numbers" error={liveQ.error} onRetry={() => void liveQ.refetch()} />
      </div>
    );
  }

  return (
    <div className="page">
      <header className="in-head">
        <h1 className="t-title">Storage</h1>
      </header>

      <div>
        <p className="in-answer" data-answer="1">{vm.answer.head}</p>
        {vm.answer.sub ? <p className="in-answer-sub">{vm.answer.sub}</p> : null}
      </div>

      <div className="in-stack">
        <section className="in-card in-card-pad" aria-label="Disk">
          <dl className="in-disk-kpis">
            {vm.diskKpis.map((k) => (
              <div key={k.label}>
                <dt>{k.label}</dt>
                <dd className={`in-band-val${k.tone === 'needs' ? ' in-over' : ''}`}>{k.value}</dd>
                <dd className="in-band-note">{k.note}</dd>
              </div>
            ))}
          </dl>
          {diskSegmentsBar.length > 0 ? (
            <div className="in-disk">
              <p className="in-head-line">{`The disk, ${formatStorageGb(vm.tree.diskTotalGb)}`}</p>
              <SegmentBar segments={diskSegmentsBar} unit="GB" aria={diskAria} />
            </div>
          ) : (
            <p className="in-note-line">{vm.diskMessage}</p>
          )}
        </section>

        <Card title="Free space, last 14 days" note={vm.freeNote}>
          {rollupsQ.isPending && vm.freeSpace14d.length === 0 ? (
            <LoadingState what="14-day free space history" />
          ) : rollupsQ.isError && vm.freeSpace14d.length === 0 ? (
            <ErrorState error={rollupsQ.error} />
          ) : vm.freeSpace14d.length === 0 ? (
            <EmptyState title="No 14-day free space history yet" />
          ) : (
            <>
              <div className="in-free">
                <DayColumns days={freeDays} label="Free disk space in GB, last 14 days, oldest first" plotHeight={88} />
              </div>
              <p aria-hidden="true" className="in-legend-line">
                <span><i className="in-sw in-sw-faint" />Free space, GB</span>
                <span><i className="in-sw in-sw-needs-fill" />Today</span>
              </p>
            </>
          )}
        </Card>

        <Card title="Where the space goes" note="Folders, and a map of the same space">
          {/* Escape goes up one folder from anywhere in here. */}
          <div className="st-space" onKeyDown={onSectionKeyDown}>
            <div className="in-tree-top">
              <p className="in-head-line">
                {root && active ? `${active.label} uses ${formatStorageGb(active.gb)}.` : 'Folders and files on the server drive.'}
              </p>
              <label className="in-check">
                <input
                  type="checkbox"
                  checked={includeBackups}
                  onChange={(e) => {
                    setIncludeBackups(e.target.checked);
                    setZoomPath(['root']);
                    setSelectedId(null);
                  }}
                />
                <span>Include backups</span>
              </label>
              <Segmented
                label="View"
                value={spaceMode}
                onChange={(v) => setSpaceMode(v === 'map' ? 'map' : 'tree')}
                items={[
                  { id: 'tree', label: 'Folders' },
                  { id: 'map', label: 'Space map' },
                ]}
              />
            </div>

            {spaceMode === 'tree' ? (
              activeBrowseDoc ? (
                <>
                  <nav className="in-crumbs" aria-label="Folder path">
                    <Button kind="ghost" small onClick={goBrowseUp} disabled={!browsePath}>
                      Back
                    </Button>
                    {activeBrowseDoc.breadcrumbs.map((c, idx) => {
                      const isLast = idx === activeBrowseDoc.breadcrumbs.length - 1;
                      return (
                        <Fragment key={c.path || 'root'}>
                          {idx > 0 ? <span className="in-faint" aria-hidden="true">/</span> : null}
                          {isLast ? (
                            <span aria-current="location" className="in-strong">{c.label}</span>
                          ) : (
                            <button type="button" className="in-crumb-btn" onClick={() => goBrowseInto(c.path)}>
                              {c.label}
                            </button>
                          )}
                        </Fragment>
                      );
                    })}
                    <span className="in-facts in-crumb-size">{formatStorageGb(bytesToGb(activeBrowseDoc.total_bytes))}</span>
                  </nav>

                  <div className="in-tree-scroll">
                    <div className="in-tree">
                      <div aria-hidden="true" className="in-tree-row in-tree-head">
                        <span>Name</span>
                        <span className="in-right">Size</span>
                        <span>Share of the folder above</span>
                        <span className="in-right">Files</span>
                        <span />
                      </div>
                      <ul aria-label="Folders" className="in-tree-list">
                        {browseRows.map(({ entry, depth: d, parentBytes, open, hasKids }) => {
                          const pct = parentBytes > 0 ? Math.round((entry.bytes / parentBytes) * 1000) / 10 : 0;
                          const gb = bytesToGb(entry.bytes);
                          return (
                            <li key={`${d}-${entry.path}`} className={`in-tree-row${selectedBrowse?.path === entry.path ? ' in-tree-on' : ''}`}>
                              <button
                                type="button"
                                className="in-tree-name"
                                style={{ paddingLeft: 8 + d * 24 }}
                                aria-expanded={hasKids ? open : undefined}
                                onClick={() => void toggleBrowseExpand(entry)}
                              >
                                <svg aria-hidden="true" className={`in-chev${open ? ' in-chev-open' : ''}${hasKids ? '' : ' in-chev-none'}`} width="12" height="12" viewBox="0 0 16 16" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="square">
                                  <path d="M6 3l5 5-5 5" />
                                </svg>
                                <span className="in-tree-label">
                                  <strong>{entry.name}</strong>
                                  <span className="in-facts in-inline">{entry.path}</span>
                                </span>
                              </button>
                              <span className="in-mono in-right">{formatStorageGb(gb)}</span>
                              <span className="in-share">
                                <span aria-hidden="true" className="in-share-track"><span style={{ width: `${Math.min(100, pct)}%` }} /></span>
                                <span className="in-mono in-mute">{`${pct.toFixed(1)}%`}</span>
                              </span>
                              <span className="in-mono in-right in-mute">{entry.files.toLocaleString('en-US')}</span>
                              {hasKids ? (
                                <button
                                  type="button"
                                  className="in-zoom"
                                  aria-label={`Open ${entry.name}`}
                                  title={`Open ${entry.name}`}
                                  onClick={() => goBrowseInto(entry.path)}
                                >
                                  <svg aria-hidden="true" width="15" height="15" viewBox="0 0 16 16" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="square">
                                    <path d="M7 2a5 5 0 1 1 0 10A5 5 0 0 1 7 2z M11 11l3.5 3.5" />
                                  </svg>
                                </button>
                              ) : (
                                <span />
                              )}
                            </li>
                          );
                        })}
                      </ul>
                    </div>
                  </div>
                  <div className="in-actions">
                    <Button kind="ghost" small onClick={() => setBrowseExpanded({})}>Close them all</Button>
                    <span className="in-note-line">Click a folder to expand it, or the magnifier to open it on its own.</span>
                  </div>
                  {selectedBrowse ? (
                    <div className="st-det">
                      <span className="st-det-main">
                        <strong className="in-strong">{selectedBrowse.name}</strong>
                        <span className="in-facts">{selectedBrowse.path}</span>
                      </span>
                      <span className="in-mono">{formatStorageGb(bytesToGb(selectedBrowse.bytes))}</span>
                      <span className="in-mono in-mute">{`${selectedBrowse.files.toLocaleString('en-US')} ${selectedBrowse.files === 1 ? 'file' : 'files'}`}</span>
                      {selectedBrowse.has_children ? (
                        <Button kind="ghost" small onClick={() => goBrowseInto(selectedBrowse.path)}>Open folder</Button>
                      ) : null}
                    </div>
                  ) : null}
                </>
              ) : browseQ.isPending ? (
                <LoadingState what="folders" />
              ) : (
                <EmptyState title="No folders reported yet" />
              )
            ) : !root || !active ? (
              <EmptyState title="No storage breakdown reported yet" />
            ) : (
              <>
                <nav className="in-crumbs" aria-label="Folder path">
                  <Button kind="ghost" small onClick={goUp} disabled={depth === 0}>
                    Back
                  </Button>
                  {chain.map((c, idx) => {
                    const isLast = idx === chain.length - 1;
                    return (
                      <Fragment key={c.id}>
                        {idx > 0 ? <span className="in-faint" aria-hidden="true">/</span> : null}
                        {isLast ? (
                          <span aria-current="location" className="in-strong">{c.label}</span>
                        ) : (
                          <button
                            type="button"
                            className="in-crumb-btn"
                            onClick={() => {
                              setZoomPath(chain.slice(0, idx + 1).map((x) => x.id));
                              setSelectedId(null);
                            }}
                          >
                            {c.label}
                          </button>
                        )}
                      </Fragment>
                    );
                  })}
                  <span className="in-facts in-crumb-size">{formatStorageGb(active.gb)}</span>
                </nav>

                <div className="st-split">
                  <StorageMap
                    active={active}
                    depth={depth}
                    selectedId={selectedId}
                    onSelect={setSelectedId}
                    onEnter={goInto}
                    focusTick={focusTick}
                    focusHint={focusHint}
                  />
                  <Details node={selectedNode} viewTotalGb={active.gb} onGoInto={goInto} />
                </div>
              </>
            )}
          </div>
        </Card>

        <p className="in-note-line">WatchTower measures these folders. It never deletes or moves files to make space.</p>
      </div>
    </div>
  );
}
