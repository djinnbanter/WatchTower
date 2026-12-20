import { useEffect, useMemo, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Link } from 'wouter';
import { navigate, useSearch } from 'wouter/use-browser-location';
import { getJson, postJson } from '../../api/client';
import { KEYS, afterIssueWrite, afterModWrite } from '../../api/keys';
import { POLL } from '../../api/query';
import type {
  WireIssuesAcks,
  WireModrinthStatus,
  WireModsMutateBackups,
  WireOpsCache,
  WireOutbound,
} from '../../api/wire.gen';
import { hrefFor, modsParams, type ModsFilterId, type ModsSortId, type ModsView } from '../../app/pages';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { Tag } from '../../kit/Tag';
import { errorText } from '../../kit/format';
import { ErrorPanel, ModNotFoundPanel } from '../../kit/ErrorPanel';
import { PageSkeleton } from '../../kit/Skeleton';
import { EmptyState, ErrorState } from '../../kit/States';
import { Tabs } from '../../kit/Tabs';
import { useToast } from '../../kit/Toast';
import { ackBody } from '../issues/view';
import { ModDetailPanel } from './ModDetailPanel';
import { ModMutateModal, type ModMutateRequest } from './ModMutateModal';
import { ModsInstalledPanel, ModsUpdatesPanel } from './ModsListPanels';
import { ModsModrinthPanel } from './ModsModrinthPanel';
import { ModsConfigsTab } from './ModsConfigsTab';
import { requestFromHistoryEntry } from './mutateView';
import { pendingRestartModIds } from './pendingRestart';
import { ModsChangesPanel, ModsProblemsPanel } from './ModsProblemsChanges';
import type {
  ModForensicsConfigHealth,
  ModMutateStatus,
  ModUpdateSelectionPlan,
} from './modsTypes';
import {
  buildModsWorkspace,
  modCapabilities,
  type ModCatalogItem,
  type ModHistoryEntry,
  type ModHistoryEntryItem,
  type ModUpdateCard,
  type ModsHistoryWire,
} from './view';
import './mods.css';

type TabId = 'mods' | 'updates' | 'problems' | 'changes' | 'configs' | 'modrinth';

const TAB_FOR_VIEW: Record<ModsView, TabId> = {
  mods: 'mods',
  updates: 'updates',
  conflicts: 'problems',
  'log-errors': 'problems',
  changes: 'changes',
  configs: 'configs',
  modrinth: 'modrinth',
};

const VIEW_FOR_TAB: Record<TabId, string> = {
  mods: 'mods',
  updates: 'updates',
  problems: 'conflicts',
  changes: 'changes',
  configs: 'configs',
  modrinth: 'modrinth',
};

const SCAN_POLL_MS = 2_000;

/** The owner's Internet use list says whether WatchTower may download mod jars (v2 mods-downloads-off.ts). */
function downloadsOff(outbound: WireOutbound | undefined): boolean {
  const file = outbound?.calls.find((c) => c.name === 'modrinth-file');
  return file ? !file.on : false;
}

function failText(err: unknown): string {
  const copy = errorText(err);
  return `${copy.title} ${copy.detail}`;
}

/** How many restart-owed mods show before "Show all". */
const RESTART_SHOWN = 8;

export default function ModsPage() {
  const search = useSearch();
  const params = useMemo(() => modsParams(search), [search]);
  const { session } = useSession();
  const caps = useMemo(() => modCapabilities(session), [session]);
  const isOwner = session?.role === 'owner';
  const qc = useQueryClient();
  const toast = useToast();

  const tab = TAB_FOR_VIEW[params.view];
  const detailId = params.view === 'mods' ? params.mod : undefined;

  const [query, setQuery] = useState('');
  const [sort, setSort] = useState<ModsSortId>('name');
  const [mutateRequest, setMutateRequest] = useState<ModMutateRequest | null>(null);
  const [lastResult, setLastResult] = useState<{ request: ModMutateRequest; jobId?: string; ok: boolean; summary: string } | null>(null);
  const [viewResult, setViewResult] = useState<{ request: ModMutateRequest; jobId: string } | null>(null);
  const [scanBusy, setScanBusy] = useState(false);
  const [scanError, setScanError] = useState<string | null>(null);
  const [rescanBusy, setRescanBusy] = useState(false);
  const [rescanError, setRescanError] = useState<string | undefined>(undefined);
  const [ackBusyKey, setAckBusyKey] = useState<string | null>(null);
  const [ackError, setAckError] = useState<{ key: string; message: string } | null>(null);

  const opsQ = useQuery({
    queryKey: KEYS.opsCache,
    queryFn: () => getJson<WireOpsCache>('/api/ops-cache'),
    refetchInterval: POLL.page,
    retry: false,
  });
  const historyQ = useQuery({
    queryKey: KEYS.modsHistory,
    queryFn: () => getJson<ModsHistoryWire>('/api/mods/history'),
    staleTime: 30_000,
    retry: false,
  });
  const mutateStatusQ = useQuery({
    queryKey: KEYS.modsMutateStatus,
    queryFn: () => getJson<ModMutateStatus>('/api/mods/mutate/status'),
    refetchInterval: POLL.page,
    retry: false,
  });
  const modrinthQ = useQuery({
    queryKey: KEYS.modrinthStatus,
    queryFn: () => getJson<WireModrinthStatus>('/api/modrinth/status'),
    refetchInterval: (q) => (q.state.data?.running ? SCAN_POLL_MS : POLL.slow),
    retry: false,
  });
  const backupsQ = useQuery({
    queryKey: KEYS.modsMutateBackups(),
    queryFn: () => getJson<WireModsMutateBackups>('/api/mods/mutate/backups'),
    // Always read: the Changes tab count includes backups, so it must not jump when the tab is opened.
    retry: false,
  });
  const acksQ = useQuery({
    queryKey: KEYS.issuesAcks,
    queryFn: () => getJson<WireIssuesAcks>('/api/issues/acks'),
    retry: false,
  });
  const configHealthQ = useQuery({
    queryKey: KEYS.modsForensicsConfigHealth,
    queryFn: () => getJson<ModForensicsConfigHealth>('/api/mods/forensics/config-health'),
    enabled: tab === 'problems',
    retry: false,
  });
  const outboundQ = useQuery({
    queryKey: ['outbound'],
    queryFn: () => getJson<WireOutbound>('/api/outbound'),
    enabled: isOwner,
    retry: false,
  });

  // When a Modrinth scan finishes, re-read the update list it wrote.
  const scanRunning = Boolean(modrinthQ.data?.running);
  const [wasRunning, setWasRunning] = useState(scanRunning);
  useEffect(() => {
    if (wasRunning && !scanRunning) {
      void qc.invalidateQueries({ queryKey: KEYS.opsCache });
    }
    if (wasRunning !== scanRunning) setWasRunning(scanRunning);
  }, [scanRunning, wasRunning, qc]);

  const workspace = useMemo(
    () =>
      buildModsWorkspace({
        ops: opsQ.data,
        history: historyQ.data,
        backups: backupsQ.data,
        modrinthStatus: modrinthQ.data,
        mutateStatus: mutateStatusQ.data,
        configHealth: configHealthQ.data,
        ackedIssues: acksQ.data?.acknowledged_issues,
      }),
    [opsQ.data, historyQ.data, backupsQ.data, modrinthQ.data, mutateStatusQ.data, configHealthQ.data, acksQ.data],
  );

  const detailMod = detailId ? workspace.mods.find((m) => m.id === detailId) : undefined;

  useEffect(() => {
    document.title = detailMod ? `${detailMod.displayName}, Mods, WatchTower` : 'Mods, WatchTower';
  }, [detailMod]);

  const go = (extra: Record<string, string>) => navigate(hrefFor('mods', extra));
  const goTab = (id: string) => go({ view: VIEW_FOR_TAB[id as TabId] ?? 'mods' });
  const goMod = (modId: string) => go({ mod: modId });
  const goAll = () => go({ view: 'mods' });
  const setFilter = (f: ModsFilterId) => go(f === 'all' ? { view: 'mods' } : { view: 'mods', filter: f });

  const mutateBusy = Boolean(mutateStatusQ.data?.busy) || mutateRequest !== null;
  const liveServer = mutateStatusQ.data?.live_server !== false;
  const modsOff = isOwner && downloadsOff(outboundQ.data);
  const scanEnabled = modrinthQ.data?.enabled !== false;
  const scanBlockedTitle = !caps.canWrite
    ? caps.writeBlockedTitle
    : !scanEnabled
      ? 'Modrinth lookups are off. Turn them on in Settings, Internet use.'
      : undefined;

  async function startScan() {
    if (!caps.canWrite || !scanEnabled || scanBusy) return;
    setScanBusy(true);
    setScanError(null);
    try {
      await postJson('/api/modrinth/scan', {});
      await qc.invalidateQueries({ queryKey: KEYS.modrinthStatus });
    } catch (err) {
      setScanError(failText(err));
    } finally {
      setScanBusy(false);
    }
  }

  async function rescanLogs() {
    if (!caps.canWrite || rescanBusy) return;
    setRescanBusy(true);
    setRescanError(undefined);
    try {
      await postJson('/api/mods/scan', {});
      await afterModWrite(qc);
    } catch (err) {
      setRescanError(failText(err));
    } finally {
      setRescanBusy(false);
    }
  }

  async function ackIssue(issueKey: string, reviewed: boolean) {
    if (!caps.canWrite || ackBusyKey) return;
    setAckBusyKey(issueKey);
    setAckError(null);
    try {
      await postJson('/api/issues/ack', ackBody(issueKey, reviewed));
      await afterIssueWrite(qc);
    } catch (err) {
      setAckError({ key: issueKey, message: failText(err) });
    } finally {
      setAckBusyKey(null);
    }
  }

  function toggleMod(mod: ModCatalogItem, nextOn: boolean) {
    setMutateRequest({
      kind: nextOn ? 'enable' : 'disable',
      items: [
        {
          modId: mod.id,
          label: mod.displayName,
          jar: mod.jarRaw || (mod.jarFile !== 'Not reported' ? mod.jarFile : ''),
          worldRisk: mod.worldRisk,
        },
      ],
    });
  }

  async function batchUpdate(
    updates: ModUpdateCard[],
    allowNonSafe: boolean,
    autoReasons?: ReadonlyMap<string, string>,
  ) {
    if (updates.length === 0) return;
    let plan: ModUpdateSelectionPlan | null = null;
    try {
      plan = await postJson<ModUpdateSelectionPlan>('/api/mods/updates/plan' as Parameters<typeof postJson>[0], {
        selected: updates.map((u) => u.modId),
      });
    } catch {
      plan = null;
    }

    const byKey = new Map(workspace.updates.map((u) => [u.modId.toLowerCase(), u] as const));
    const selectedKeys = new Set(updates.map((u) => u.modId.toLowerCase()));
    const isSolvedTogether = (u: ModUpdateCard): boolean => {
      if (u.planStatus === 'ready' && u.planGroupId) {
        const members = workspace.updates.filter((other) => other.planGroupId === u.planGroupId);
        if (members.length > 1 && members.every((m) => selectedKeys.has(m.modId.toLowerCase()))) {
          return true;
        }
      }
      if (u.reason === 'update_together' && u.coUpdates.length > 0) {
        return u.coUpdates.every((co) => selectedKeys.has(co.modId.toLowerCase()));
      }
      return false;
    };
    const items =
      plan && plan.ok && plan.steps.length > 0
        ? plan.steps.map((st) => {
            const key = st.mod_id.toLowerCase();
            const u = byKey.get(key);
            const m = workspace.mods.find((mod) => mod.id.toLowerCase() === key);
            const autoWhy = st.added_automatically && st.why ? st.why : autoReasons?.get(key);
            const resolvedBand = u?.band === 'breaking' ? 'caution' : u?.band;
            const planWhy = st.why && st.why !== 'You selected this update.' ? st.why : undefined;
            return {
              modId: st.mod_id,
              label: st.display_name || u?.displayName || m?.displayName || st.mod_id,
              jar: st.jar || u?.jarFile || m?.jarRaw,
              fromVersion: st.from_version || u?.currentVersion || m?.version,
              toVersion: st.to_version || u?.latestCompatible || '',
              versionId: st.version_id || u?.versionId || '',
              impactFingerprint: st.impact_fingerprint || u?.impactFingerprint || '',
              projectId: st.project_id || m?.modrinthProjectId,
              iconUrl: u?.modrinthIconUrl || m?.modrinthIconUrl,
              band: resolvedBand,
              reasonLabel: st.added_automatically
                ? 'Needed by update'
                : u?.reason === 'update_together' || u?.band === 'breaking'
                  ? 'Update together'
                  : u?.reasonLabel,
              reasonText: autoWhy ?? planWhy ?? (u && u.band !== 'safe' ? u.impactSummary : undefined),
            };
          })
        : updates.map((u) => {
            const autoReason = autoReasons?.get(u.modId.toLowerCase());
            const solved = isSolvedTogether(u);
            const resolvedBand = solved && u.band === 'breaking' ? 'caution' : u.band;
            return {
              modId: u.modId,
              label: u.displayName,
              jar: u.jarFile,
              fromVersion: u.currentVersion,
              toVersion: u.latestCompatible,
              versionId: u.versionId,
              impactFingerprint: u.impactFingerprint,
              projectId: workspace.mods.find((m) => m.id === u.modId)?.modrinthProjectId,
              iconUrl: u.modrinthIconUrl,
              band: resolvedBand,
              reasonLabel: solved ? 'Update together' : u.reasonLabel,
              reasonText: solved
                ? autoReason ?? u.impactSummary
                : autoReason ?? (u.band === 'safe' ? undefined : u.impactSummary),
            };
          });

    setMutateRequest({
      kind: 'batch',
      items,
      needsNonSafe: items.some((i) => i.band !== 'safe') || updates.some((u) => u.band !== 'safe') || Boolean(allowNonSafe),
      allowNonSafeInitial: allowNonSafe,
    });
  }

  function undoHistoryItem(item: ModHistoryEntryItem, _entry: ModHistoryEntry) {
    if (item.kind === 'disabled' || item.kind === 'enabled') {
      const mod = workspace.mods.find((m) => m.id === item.modId);
      setMutateRequest({
        kind: item.kind === 'disabled' ? 'enable' : 'disable',
        items: [
          {
            modId: item.modId,
            label: item.displayName,
            jar: item.jar,
            worldRisk: mod?.worldRisk,
          },
        ],
      });
      return;
    }
    if (item.backupId) {
      setMutateRequest({
        kind: 'undo',
        items: [
          {
            modId: item.modId,
            label: item.displayName,
            backupId: item.backupId,
            backupKind: item.backupKind,
            fromVersion: item.prevVersion,
            toVersion: item.version,
          },
        ],
      });
    }
  }

  const loading = opsQ.isPending;
  const loadError = opsQ.isError && !opsQ.data;
  const restartJars = workspace.restartJars;
  // Each changed jar as the mod it belongs to, A to Z. The backup WatchTower made names the new jar, its mod and the
  // new version; for a jar changed by hand the installed list is tried, then the file name. The installed list still
  // has the running (old) version until the restart, so only a backup's version is shown.
  const restartRows = useMemo(() => {
    return restartJars
      .map((jar) => {
        const key = jar.toLowerCase();
        const backup = workspace.backups.find((b) => (b.swappedInBasename ?? '').toLowerCase() === key);
        const mod = workspace.mods.find(
          (m) => m.id === backup?.modId || m.jarFile.toLowerCase() === key || (m.jarRaw ?? '').toLowerCase() === key,
        );
        const version = backup && backup.toVersion !== 'Not reported' ? backup.toVersion : '';
        return { jar, name: backup?.displayName || mod?.displayName || jar.replace(/\.jar$/i, ''), version };
      })
      .sort((a, b) => a.name.localeCompare(b.name));
  }, [restartJars, workspace.mods, workspace.backups]);
  const restartModIds = useMemo(
    () => pendingRestartModIds(restartJars, workspace.backups, workspace.mods),
    [restartJars, workspace.backups, workspace.mods],
  );
  const [restartOpen, setRestartOpen] = useState(false);

  const tabs = [
    { id: 'mods', label: `Installed ${workspace.tabCounts.mods}` },
    { id: 'updates', label: `Updates ${workspace.tabCounts.updates}` },
    { id: 'problems', label: `Problems ${workspace.tabCounts.problems}` },
    { id: 'changes', label: `Changes ${workspace.tabCounts.changes}` },
    { id: 'configs', label: 'Configs' },
    { id: 'modrinth', label: 'Modrinth' },
  ];

  return (
    <div className="page">
      {detailId && !loading && !loadError ? null : (
      <header className="mp-head">
        <div className="mp-head-text">
          <h1 className="t-title">Mods</h1>
          {workspace.packLine && !loading && !loadError ? <p className="mp-pack">{workspace.packLine}</p> : null}
        </div>
        <div className="mp-head-actions">
        {loading || loadError ? null : (<>
          <Button
            kind="ghost"
            disabled={!caps.canWrite || !scanEnabled || scanBusy || scanRunning}
            aria-busy={scanBusy || scanRunning || undefined}
            title={scanBlockedTitle}
            onClick={() => void startScan()}
          >
            {scanBusy || scanRunning ? 'Checking for updates' : 'Check for updates'}
          </Button>
          {scanError ? (
            <p className="mp-error" role="alert">
              Could not start the update check. {scanError}
            </p>
          ) : null}
        </>)}
        </div>
      </header>
      )}

      {workspace.needsRestart ? (
        <section className="mp-banner mp-banner-restart" aria-labelledby="mp-restart-h">
          <div className="mp-banner-head">
            <h3 className="mp-banner-title">
              <Tag tone="needs">Restart owed</Tag>
              <span id="mp-restart-h">
                {restartRows.length > 0
                  ? `${restartRows.length} ${restartRows.length === 1 ? 'mod waits' : 'mods wait'} for a restart`
                  : 'Waiting for a restart'}
              </span>
            </h3>
          </div>
          <div className="mp-banner-body">
            <p className="mp-banner-text">
              The files are changed on disk. The server keeps running the old versions until it restarts. WatchTower never restarts it: restart from your host panel when you are ready. If the server won&rsquo;t start, run <code>watchtower-cli undo-last-update</code>.
            </p>
            {restartRows.length > 0 ? (
              <ul className="mp-restart-list">
                {(restartOpen ? restartRows : restartRows.slice(0, RESTART_SHOWN)).map((r) => (
                  <li key={r.jar} className="mp-restart-item" title={r.jar}>
                    <span className="mp-restart-name">{r.name}</span>
                    {r.version ? <span className="mp-restart-ver">{r.version}</span> : null}
                  </li>
                ))}
              </ul>
            ) : null}
            {restartRows.length > RESTART_SHOWN ? (
              <button type="button" className="mp-restart-more" aria-expanded={restartOpen} onClick={() => setRestartOpen((o) => !o)}>
                {restartOpen ? 'Show fewer' : `Show all ${restartRows.length}`}
              </button>
            ) : null}
          </div>
        </section>
      ) : null}

      {modsOff ? (
        <p className="mp-note" role="status">
          Mod downloads are off. Turn them on in{' '}
          <Link href={hrefFor('settings', { panel: 'internet' })} className="mp-link">
            Settings, Internet use
          </Link>
          .
        </p>
      ) : null}

      {detailId || loading || loadError ? null : (
      <div className="mp-tabs-row">
        <Tabs label="Mods sections" items={tabs} value={detailId ? 'mods' : tab} onChange={goTab} />
        {/* Mod tree has no design yet, so no tab leads to it (maintainer, 13 Dec). */}
      </div>
      )}

      {loading ? <PageSkeleton page="mods" what="the mod list" /> : null}

      {loadError ? (
        <ErrorPanel
          page="mods"
          error={opsQ.error}
          onRetry={() => {
            void opsQ.refetch();
            void historyQ.refetch();
          }}
        />
      ) : null}

      {!loading && !loadError ? (
        detailId ? (
          detailMod ? (
            <ModDetailPanel
              mod={detailMod}
              workspace={workspace}
              caps={caps}
              panelParam={params.panel}
              onBack={goAll}
              onSelectMod={goMod}
              onOpenProblem={() => go({ view: 'conflicts' })}
              onMutate={setMutateRequest}
              mutateBusy={mutateBusy}
            />
          ) : (
            <>
              <header className="mp-head">
                <h1 className="t-title">Mods</h1>
              </header>
              <ModNotFoundPanel id={detailId} installed={workspace.mods.map((m) => m.id)} onBack={goAll} />
            </>
          )
        ) : tab === 'mods' ? (
          <ModsInstalledPanel
            mods={workspace.mods}
            filterCounts={workspace.filterCounts}
            filter={params.filter}
            query={query}
            sort={sort}
            caps={caps}
            busy={mutateBusy}
            onQueryChange={setQuery}
            onFilterChange={setFilter}
            onSortChange={setSort}
            onSelectMod={goMod}
            onToggleMod={toggleMod}
            updates={workspace.updates}
            onBatchUpdate={batchUpdate}
          />
        ) : tab === 'updates' ? (
          <ModsUpdatesPanel
            updates={workspace.updates}
            updateBriefing={workspace.updateBriefing}
            updatePlan={workspace.updatePlan}
            modrinthStatus={modrinthQ.data}
            totalMods={workspace.mods.length}
            caps={caps}
            mutateBusy={mutateBusy}
            restartJars={restartJars}
            restartModIds={restartModIds}
            onSelectMod={goMod}
            onBatchUpdate={batchUpdate}
          />
        ) : tab === 'problems' ? (
          <ModsProblemsPanel
            board={workspace.problemsBoard}
            caps={caps}
            rescanBusy={rescanBusy}
            rescanError={rescanError}
            ackBusyKey={ackBusyKey}
            ackError={ackError}
            onSelectMod={goMod}
            onRescanLogs={() => void rescanLogs()}
            onAckIssue={(key, reviewed) => void ackIssue(key, reviewed)}
          />
        ) : tab === 'changes' ? (
          historyQ.isError && !historyQ.data && backupsQ.isError && !backupsQ.data ? (
            <ErrorState error={historyQ.error} />
          ) : (
            <ModsChangesPanel
              history={workspace.history}
              retentionDays={workspace.historyRetentionDays}
              maxEntries={workspace.historyMaxEntries}
              backups={workspace.backups}
              caps={caps}
              mutateBusy={mutateBusy}
              restartJars={restartJars}
              onSelectMod={goMod}
              lastResult={lastResult ? { summary: lastResult.summary, ok: lastResult.ok, canOpen: Boolean(lastResult.jobId) } : null}
              onOpenLastResult={() => {
                if (lastResult?.jobId) setViewResult({ request: lastResult.request, jobId: lastResult.jobId });
              }}
              onViewResult={(entry) => {
                const req = requestFromHistoryEntry(entry);
                if (req && entry.jobId) setViewResult({ request: req, jobId: entry.jobId });
              }}
              onUndoBackup={(b) =>
                setMutateRequest({
                  kind: 'undo',
                  items: [
                    {
                      modId: b.modId,
                      label: b.displayName,
                      backupId: b.backupId,
                      backupKind: b.kind,
                      fromVersion: b.fromVersion,
                      toVersion: b.toVersion,
                    },
                  ],
                })
              }
              onUndoHistoryItem={undoHistoryItem}
            />
          )
        ) : tab === 'modrinth' ? (
          <ModsModrinthPanel
            status={modrinthQ.data}
            mods={workspace.mods}
            caps={caps}
            scanBusy={scanBusy}
            scanError={scanError}
            onScan={() => void startScan()}
          />
        ) : (
          <ModsConfigsTab
            caps={caps}
            mods={workspace.mods}
            initialPath={params.panel?.startsWith('config/') ? params.panel : null}
            initialModId={params.mod ?? null}
            onClose={() => { if (params.panel) go({ view: 'configs' }); }}
          />
        )
      ) : null}

      {loading || loadError || (detailId && !detailMod) ? null : (
        <p className="mp-foot">
          WatchTower backs up a jar before it changes it, and never restarts the server for you. Every mod change shows on{' '}
          <Link href={hrefFor('activity')} className="mp-foot-link">
            Activity
          </Link>
          .
        </p>
      )}

      <ModMutateModal
        request={mutateRequest}
        caps={caps}
        liveServer={liveServer}
        onClose={() => setMutateRequest(null)}
        onCompleted={(summary) => toast.show({ id: `mod-${Date.now()}`, text: summary })}
        onRequestUndo={(req) => setMutateRequest(req)}
        onFinished={setLastResult}
      />
      <ModMutateModal
        request={viewResult?.request ?? null}
        viewJobId={viewResult?.jobId ?? null}
        caps={caps}
        liveServer={liveServer}
        onClose={() => setViewResult(null)}
        onCompleted={() => undefined}
      />
    </div>
  );
}
