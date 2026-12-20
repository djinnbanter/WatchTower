import { useEffect, useMemo, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { getJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import type { WireModsMutateBackups } from '../../api/wire.gen';
import { Button } from '../../kit/Button';
import { Panel } from '../../kit/Panel';
import {
  BUNDLED_CAP,
  HISTORY_FOOT,
  QUARANTINE_TITLE,
  VERSION_KIND_LABEL,
  idMatchSwitchNote,
  aboutTextState,
  type ModrinthTextResponse,
  downloadsText,
  compactGameVersions,
  platformLabel,
  type VersionRow,
  allReleasesUrl,
  buildBundledRows,
  buildConfigCard,
  buildHeader,
  buildStripe,
  buildVersionRows,
  configsHref,
  depRowsFromEdges,
  relationRowsFromEdges,
  changelogEntries,
  detailTabs,
  modTabFromSearch,
  modTabHref,
  type ModTabId,
  problemCardFor,
} from './detailView';
import { Link } from 'wouter';
import { navigate, useSearch } from 'wouter/use-browser-location';
import { Tabs } from '../../kit/Tabs';
import { Segmented } from '../../kit/Segmented';
import { Table, type Column } from '../../kit/Table';
import { DependencyColumns } from './DependencyColumns';
import { EmptyState, ErrorState, LoadingState } from '../../kit/States';
import { Tag } from '../../kit/Tag';
import { Dialog } from '../../kit/Dialog';
import { ModConfigsEditor } from './ModConfigsEditor';
import { ModIcon } from './ModIcon';
import { UpdateImpactDetail } from './UpdateImpactDetail';
import type { ModMutateRequest } from './ModMutateModal';
import type {
  ModMutateVersion,
  ModMutateVersionsResponse,
  ModTreeResponse,
  ModsConfigListResponse,
} from './modsTypes';
import { configErrorMessage } from './tomlForm';
import {
  NO_RIGHT_TITLE,
  buildModDetail,
  primaryFileSha512,
  swapFingerprintFor,
  undoAllowed,
  type ModCapabilities,
  type ModCatalogItem,
  type ModsWorkspace,
} from './view';
import { ModrinthTextView } from './ModrinthTextView';
import { parseModrinthText } from './modrinthText';
import './mods-detail.css';
import './mods-detail-page.css';

export type ModDetailPanelProps = {
  mod: ModCatalogItem;
  workspace: ModsWorkspace;
  caps: ModCapabilities;
  panelParam?: string;
  onBack: () => void;
  onSelectMod: (modId: string) => void;
  onOpenProblem?: (modId: string) => void;
  onMutate: (req: ModMutateRequest) => void;
  mutateBusy?: boolean;
};

function safeExternalHref(raw: string): string | null {
  try {
    const url = new URL(raw);
    if (url.protocol === 'https:' || url.protocol === 'http:') return url.toString();
    return null;
  } catch {
    return null;
  }
}

function formatShortDate(iso?: string): string {
  if (!iso) return '';
  const ms = Date.parse(iso);
  if (Number.isNaN(ms)) return iso;
  return new Date(ms).toLocaleDateString('en-US', {
    month: 'short',
    day: 'numeric',
    year: 'numeric',
  });
}

const VERSION_PAGE = 25;
const MATCH_BY_ID_NOTE = 'Matched by mod id. This jar file is not on Modrinth, so its exact version could not be checked.';
const TYPE_LABEL: Record<VersionRow['type'], string> = { release: 'Release', beta: 'Beta', alpha: 'Alpha' };

function versionColumns(
  noSwitch: boolean,
  blocked: boolean,
  blockedTitle: string | undefined,
  onSwitch: (row: VersionRow) => void,
): Column<VersionRow>[] {
  return [
    {
      key: 'version',
      header: 'Version',
      render: (r) => (
        <span className="md-ver-cell">
          <span className="md-ver-num">{r.version}</span>
          {r.type !== 'release' ? <Tag tone="neutral">{TYPE_LABEL[r.type]}</Tag> : null}
          {r.kind === 'running' ? <Tag tone="good">{VERSION_KIND_LABEL.running}</Tag> : null}
          {r.isNewer ? <Tag tone="needs">{VERSION_KIND_LABEL.newer}</Tag> : null}
          {r.kind === 'from' ? <Tag tone="neutral">{VERSION_KIND_LABEL.from}</Tag> : null}
        </span>
      ),
    },
    { key: 'game', header: 'Game version', render: (r) => compactGameVersions(r.gameVersions) || '-' },
    { key: 'platform', header: 'Platform', render: (r) => platformLabel(r.loaders) || '-' },
    { key: 'published', header: 'Published', render: (r) => r.date || '-' },
    { key: 'downloads', header: 'Downloads', numeric: true, render: downloadsText },
    {
      key: 'action',
      header: 'Switch',
      render: (r) =>
        noSwitch ? null : r.notForServer ? (
          <span className="md-muted" title="Not for this server">
            {r.notForServer}
          </span>
        ) : r.canPick && r.id ? (
          <Button kind="ghost" small disabled={blocked} title={blockedTitle} onClick={() => onSwitch(r)}>
            {`Switch to ${r.version}`}
          </Button>
        ) : null,
    },
  ];
}

export function ModDetailPanel({
  mod,
  workspace,
  caps,
  panelParam,
  onBack,
  onSelectMod,
  onOpenProblem,
  onMutate,
  mutateBusy = false,
}: ModDetailPanelProps) {
  const treeQ = useQuery({
    queryKey: KEYS.modsTree(mod.id),
    queryFn: () => getJson<ModTreeResponse>('/api/mods/tree', { mod_id: mod.id }),
    retry: false,
  });

  const versionsQ = useQuery({
    queryKey: KEYS.modsMutateVersions(mod.id, mod.modrinthProjectId ?? ''),
    queryFn: () =>
      getJson<ModMutateVersionsResponse>('/api/mods/mutate/versions', {
        mod_id: mod.id,
        ...(mod.modrinthProjectId ? { project_id: mod.modrinthProjectId } : {}),
      }),
    enabled: Boolean(mod.modrinthProjectId),
    retry: false,
  });

  // The long page text is not in the polled ops-cache. It loads once per mod page from the server's cache.
  const textQ = useQuery({
    queryKey: ['mods-modrinth-text', mod.id] as const,
    queryFn: () => getJson<ModrinthTextResponse>('/api/mods/modrinth-text', { mod: mod.id }),
    staleTime: 5 * 60_000,
    retry: false,
  });

  const backupsQ = useQuery({
    queryKey: KEYS.modsMutateBackups(mod.id),
    queryFn: () =>
      getJson<WireModsMutateBackups>('/api/mods/mutate/backups', { mod_id: mod.id }),
    retry: false,
  });

  const configsQ = useQuery({
    queryKey: KEYS.modsConfigs,
    queryFn: () => getJson<ModsConfigListResponse>('/api/mods/configs'),
    enabled: caps.canConfig,
    retry: false,
  });

  const detail = useMemo(
    () =>
      buildModDetail({
        mod,
        workspace,
        tree: treeQ.data,
        factsMods: workspace.mods,
        backups: backupsQ.data,
        configs: configsQ.data?.files,
      }),
    [mod, workspace, treeQ.data, backupsQ.data, configsQ.data],
  );

  const deepLinkConfig =
    panelParam && panelParam.startsWith('config/') ? panelParam : null;
  // The file open in the editor dialog. A deep link opens it already.
  const [dialogConfigPath, setDialogConfigPath] = useState<string | null>(deepLinkConfig);
  const [configDirty, setConfigDirty] = useState(false);

  useEffect(() => {
    setDialogConfigPath(deepLinkConfig);
  }, [mod.id, deepLinkConfig]);

  const versions = versionsQ.data?.versions ?? [];
  const updateCard = detail.about.update;
  const newestBackup = detail.history.find((h) => h.backup)?.backup;
  const canUndoLatest = Boolean(newestBackup && undoAllowed(caps, newestBackup.kind));

  const safeLinks = useMemo(
    () =>
      detail.about.links
        .map((l) => {
          const href = safeExternalHref(l.href);
          return href ? { label: l.label, href } : null;
        })
        .filter((x): x is { label: string; href: string } => x !== null),
    [detail.about.links],
  );

  const jarTarget = mod.jarRaw || (mod.jarFile !== 'Not reported' ? mod.jarFile : '');
  const dependentNames = detail.dependencyTree.usedBy.map((d) => d.displayName);

  function triggerVersionSwap(versionId: string, toVersion: string, versionObj?: ModMutateVersion) {
    const fp =
      swapFingerprintFor(null, versions as Array<Record<string, unknown>>, versionId) ||
      (updateCard?.versionId === versionId ? updateCard.impactFingerprint : '') ||
      '';
    onMutate({
      kind: 'swap',
      items: [
        {
          modId: mod.id,
          label: mod.displayName,
          jar: jarTarget || undefined,
          fromVersion: mod.version,
          toVersion,
          versionId,
          impactFingerprint: fp,
          expectedSha512: primaryFileSha512(versionObj),
          projectId: versionsQ.data?.project_id || mod.modrinthProjectId,
          iconUrl: mod.modrinthIconUrl,
          band: updateCard?.versionId === versionId ? updateCard.band : undefined,
          reasonLabel: updateCard?.versionId === versionId ? updateCard.reasonLabel : undefined,
          reasonText: updateCard?.versionId === versionId && updateCard.band !== 'safe' ? updateCard.impactSummary : undefined,
        },
      ],
      impactSummary: updateCard?.versionId === versionId ? updateCard.impactSummary : undefined,
      impactVerdict: updateCard?.versionId === versionId ? updateCard.band : undefined,
    });
  }

  function handleHeaderUpdate() {
    if (!updateCard) return;
    const matchedVer = versions.find(
      (v) => v.id === updateCard.versionId || v.version_number === updateCard.latestCompatible,
    );
    const targetVersionId = updateCard.versionId || matchedVer?.id || '';
    triggerVersionSwap(targetVersionId, updateCard.latestCompatible, matchedVer);
  }

  function handleToggleMod() {
    onMutate({
      kind: mod.disabled ? 'enable' : 'disable',
      items: [
        {
          modId: mod.id,
          label: mod.displayName,
          jar: jarTarget,
          worldRisk: mod.worldRisk,
          dependents: dependentNames,
        },
      ],
    });
  }

  function handleQuarantine() {
    onMutate({
      kind: 'quarantine',
      items: [
        {
          modId: mod.id,
          label: mod.displayName,
          jar: jarTarget || undefined,
          worldRisk: mod.worldRisk,
          dependents: dependentNames,
        },
      ],
    });
  }

  function handleUndoBackup(backupId: string, kind: string, fromVersion: string, toVersion: string) {
    onMutate({
      kind: 'undo',
      items: [
        {
          modId: mod.id,
          label: mod.displayName,
          backupId,
          backupKind: kind,
          fromVersion,
          toVersion,
        },
      ],
    });
  }

  const configListErr = configsQ.isError ? configErrorMessage(configsQ.error) : null;

  const header = buildHeader(mod, updateCard);
  const stripe = buildStripe(mod, detail, problemCardFor(workspace, mod.id));
  const aboutState = aboutTextState({ isPending: textQ.isPending, isError: textQ.isError, body: textQ.data?.body });
  const serverTarget = useMemo(
    () => ({ loader: workspace.loader, minecraft: workspace.minecraftVersion }),
    [workspace.loader, workspace.minecraftVersion],
  );
  // The server already filters "this game version only", so an unknown server only matters in the All view.
  const serverKnown = Boolean(workspace.loader && workspace.minecraftVersion);
  const idMatchNote = idMatchSwitchNote(mod.modrinthMatch);
  const defaultRows = useMemo(() => buildVersionRows(versions, mod.version, detail.updatedFrom, serverKnown ? serverTarget : undefined), [versions, mod.version, detail.updatedFrom, serverTarget, serverKnown]);
  const configCard = buildConfigCard(detail.matchingConfigs);
  const bundledIds = detail.about.nestedJars.map((nj) => nj.id);
  const bundledRows = buildBundledRows(detail.about.nestedJars);
  // Dependency logos come from the last scan and show only while Modrinth lookup is on.
  const depIconUrls = new Map<string, string>();
  if (workspace.modrinthLookupOn === true) for (const m of workspace.mods) if (m.modrinthIconUrl) depIconUrls.set(m.id, m.modrinthIconUrl);
  const needsRows = depRowsFromEdges(detail.dependencyTree.needs, { side: 'needs', bundledIds, iconUrls: depIconUrls });
  const neededByRows = depRowsFromEdges(detail.dependencyTree.usedBy, { side: 'neededBy', iconUrls: depIconUrls });
  const incompatibleRows = relationRowsFromEdges(detail.dependencyTree.needs, 'incompatible');
  const discouragedRows = relationRowsFromEdges(detail.dependencyTree.needs, 'discouraged');
  const installedIds = useMemo(() => new Set(workspace.mods.map((m) => m.id)), [workspace.mods]);
  const modrinthLink = safeLinks.find((l) => l.label === 'Modrinth') ?? safeLinks[0];
  const releasesHref = modrinthLink ? safeExternalHref(allReleasesUrl(modrinthLink.href)) : null;
  const search = useSearch();
  const mtab = modTabFromSearch(search);
  // "All versions" asks the server for every loader and game version. It loads only when that view is open.
  const [allVersions, setAllVersions] = useState(false);
  const [shownRows, setShownRows] = useState(VERSION_PAGE);
  const allQ = useQuery({
    queryKey: KEYS.modsMutateVersions(mod.id, mod.modrinthProjectId ?? '', true),
    queryFn: () =>
      getJson<ModMutateVersionsResponse>('/api/mods/mutate/versions', {
        mod_id: mod.id,
        ...(mod.modrinthProjectId ? { project_id: mod.modrinthProjectId } : {}),
        all: '1',
      }),
    enabled: Boolean(mod.modrinthProjectId) && allVersions && mtab === 'versions',
    retry: false,
  });
  const allList = allQ.data?.versions;
  const allRows = useMemo(
    () => (allList ? buildVersionRows(allList, mod.version, detail.updatedFrom, serverTarget) : []),
    [allList, mod.version, detail.updatedFrom, serverTarget],
  );
  useEffect(() => {
    setAllVersions(false);
    setShownRows(VERSION_PAGE);
  }, [mod.id]);
  const activeQ = allVersions ? allQ : versionsQ;
  const versionRows = allVersions ? allRows : defaultRows;
  const hasRunningRow = versionRows.some((r) => r.isRunning);
  const tabs = detailTabs({
    versions: defaultRows.length,
    dependencies: needsRows.length + neededByRows.length + incompatibleRows.length + discouragedRows.length,
    configs: caps.canConfig ? configCard.total : 0,
  });
  const changelog = changelogEntries(versions, mod.version);
  const [changelogShown, setChangelogShown] = useState(10);
  const [showAllBundled, setShowAllBundled] = useState(false);
  const quarantineTitle = caps.disableBlockedTitle ?? QUARANTINE_TITLE;

  const bundledPanel =
    bundledRows.length > 0 ? (
      <Panel title={`Bundled inside (${bundledRows.length})`} level={2}>
        <ul className="md-sublist">
          {(showAllBundled ? bundledRows : bundledRows.slice(0, BUNDLED_CAP)).map((r) => (
            <li key={r.id} className="md-sublist-row" title={r.title}>
              <span className="md-strong">{r.name}</span>
              {r.version ? <span className="md-mono md-muted">{r.version}</span> : null}
            </li>
          ))}
        </ul>
        {bundledRows.length > BUNDLED_CAP && !showAllBundled ? (
          <Button kind="ghost" small onClick={() => setShowAllBundled(true)}>
            {`Show all ${bundledRows.length}`}
          </Button>
        ) : null}
      </Panel>
    ) : null;

  const stripeNode =
    stripe.length > 0 ? (
      <section className="md-stripe" aria-label="Status">
        {stripe.map((item) => (
          <div key={item.kind} className={`md-callout md-callout-${item.tone}`} role={item.kind === 'world' ? 'note' : undefined}>
            <div className="md-callout-head">
              <Tag tone={item.tone}>{item.label}</Tag>
              {item.kind === 'update' ? (
                <span className="md-callout-ver">{item.versionLine}</span>
              ) : item.kind === 'problem' ? (
                <>
                  {item.reasonTitle ? <strong>{item.reasonTitle}</strong> : null}
                  <button type="button" className="md-prob-btn" onClick={() => onOpenProblem?.(mod.id)}>
                    See problem
                  </button>
                </>
              ) : (
                <strong>{item.text}</strong>
              )}
            </div>
            {item.kind === 'update' ? <UpdateImpactDetail u={item.card} /> : null}
            {item.kind === 'problem' && item.text ? <p className="md-callout-text">{item.text}</p> : null}
            {item.kind === 'world' && item.reasons.length > 0 ? (
              <ul className="md-risk-reasons">
                {item.reasons.map((r) => (
                  <li key={r}>{r}</li>
                ))}
              </ul>
            ) : null}
          </div>
        ))}
      </section>
    ) : null;

  const historyPanel = (
        <Panel title="History" level={2}>
          {detail.history.length === 0 ? (
            <EmptyState flush title="No changes recorded">
              No WatchTower jar backups or inventory changes are listed for this mod yet.
            </EmptyState>
          ) : (
            <ol className="md-sublist">
              {detail.history.map((item) => (
                <li key={item.id} className="md-sublist-row">
                  <div className="md-hist-info">
                    <span className="md-mono md-muted">{formatShortDate(item.when) || item.when}</span>
                    <span className="md-strong">{item.text}</span>
                  </div>
                  {item.backup && undoAllowed(caps, item.backup.kind) ? (
                    <Button
                      kind="ghost"
                      small
                      disabled={mutateBusy}
                      onClick={() =>
                        handleUndoBackup(item.backup!.backupId, item.backup!.kind, item.backup!.fromVersion, item.backup!.toVersion)
                      }
                    >
                      Undo
                    </Button>
                  ) : null}
                </li>
              ))}
            </ol>
          )}
        </Panel>
  );

  return (
    <div className="md-stack">
      <button type="button" className="md-back" onClick={onBack}>
        <svg aria-hidden="true" width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="square">
          <path d="M10 3L5 8l5 5" />
        </svg>
        All mods
      </button>

      <header className="md-head">
        <div className="md-head-info">
          <div className="md-head-title">
            <ModIcon mod={mod} size={48} />
            <div className="md-head-text">
              <h1 className="t-title">{mod.displayName}</h1>
              <p className="md-sub">{header.subline}</p>
            </div>
          </div>
          <div className="md-tags">
            <Tag tone="ink">{header.chips.version}</Tag>
            <Tag>{header.chips.side}</Tag>
            <Tag tone={mod.disabled ? 'neutral' : 'ink'}>{header.chips.state}</Tag>
          </div>
          <details className="md-details">
            <summary>Details</summary>
            <dl className="md-details-list">
              {detail.about.details.map((d) => (
                <div key={d.label}>
                  <dt>{d.label}</dt>
                  <dd className="md-mono">{d.value}</dd>
                </div>
              ))}
            </dl>
          </details>
        </div>

        <div className="md-action-row">
          {updateCard && header.updateLabel && !idMatchNote ? (
            <Button
              kind="primary"
              small
              disabled={mutateBusy || !caps.canMutate}
              title={caps.mutateBlockedTitle}
              onClick={handleHeaderUpdate}
            >
              {header.updateLabel}
            </Button>
          ) : null}
          <Button
            kind="ghost"
            small
            disabled={mutateBusy || !caps.canDisable || !jarTarget}
            title={caps.disableBlockedTitle}
            onClick={handleToggleMod}
          >
            {header.toggleLabel}
          </Button>
          <span className="md-action-pair">
            <Button
              kind="danger"
              small
              disabled={mutateBusy || !caps.canDisable}
              title={quarantineTitle}
              onClick={handleQuarantine}
            >
              Quarantine
            </Button>
            {canUndoLatest && newestBackup ? (
              <Button
                kind="ghost"
                small
                disabled={mutateBusy}
                onClick={() =>
                  handleUndoBackup(newestBackup.backupId, newestBackup.kind, newestBackup.fromVersion, newestBackup.toVersion)
                }
              >
                Undo
              </Button>
            ) : null}
          </span>
          {modrinthLink ? (
            <a href={modrinthLink.href} target="_blank" rel="noopener noreferrer" className="md-link">
              {modrinthLink.label === 'Modrinth' ? 'Modrinth' : modrinthLink.label}
            </a>
          ) : null}
        </div>
      </header>
      {mod.modrinthMatch === 'id' ? <p className="md-muted-note md-match-note">{MATCH_BY_ID_NOTE}</p> : null}
      {idMatchNote ? <p className="md-muted-note md-match-note">{idMatchNote}</p> : null}

      <div className="md-tabs">
        <Tabs
          items={tabs.map((t) => ({ id: t.id, label: t.label, panelId: 'md-tabpanel' }))}
          value={mtab}
          onChange={(id) => navigate(modTabHref(window.location.search, id as ModTabId), { replace: true })}
          label="Mod sections"
          idPrefix="md"
        />
      </div>

      <div className="md-tab-body" id="md-tabpanel" role="tabpanel" aria-labelledby={`md-tab-${mtab}`}>
        {mtab === 'overview' ? (
          <>
          {stripeNode}
          <div className="md-overview-cols">
            <div className="md-col">
              <Panel title="About" level={2}>
                <div className="md-about">
                  {aboutState === 'loading' ? (
                    <p className="md-muted-note">Loading the mod's page text.</p>
                  ) : aboutState === 'text' && textQ.data?.body ? (
                    <ModrinthTextView markdown={textQ.data.body} full images={workspace.modrinthLookupOn === true} modrinthUrl={textQ.data.url ?? mod.modrinthUrl} />
                  ) : (
                    <p className="md-about-desc">{detail.about.description}</p>
                  )}
                  {aboutState === 'fallback' && modrinthLink ? (
                    <p className="md-panel-foot-inline">
                      <a href={modrinthLink.href} target="_blank" rel="noopener noreferrer" className="md-link">
                        Read on Modrinth
                      </a>
                    </p>
                  ) : null}
                  {workspace.modrinthLookupOn === false && aboutState === 'plain' ? (
                    <p className="md-muted-note">Turn on Modrinth lookup in Internet use to see the mod's page text here.</p>
                  ) : null}
                  {detail.about.facts.length > 0 ? (
                    <dl className="md-facts">
                      {detail.about.facts.map((fact) => (
                        <div key={fact.label} className="md-fact-row">
                          <dt>{fact.label}</dt>
                          <dd>{fact.value}</dd>
                        </div>
                      ))}
                    </dl>
                  ) : null}
                </div>
              </Panel>
              {historyPanel}
            </div>
            <div className="md-col">{bundledPanel}</div>
          </div>
          </>
        ) : null}

        {mtab === 'changelog' ? (
          <Panel title="Changelog" level={2}>
            {!mod.modrinthProjectId ? (
              <p className="md-tab-note">This jar is not on Modrinth, so there are no release notes to show.</p>
            ) : versionsQ.isPending ? (
              <LoadingState what="release notes" />
            ) : changelog.length === 0 ? (
              <p className="md-tab-note">Modrinth lists no releases of this mod for this server's game version and loader.</p>
            ) : (
              <>
              <ol className="md-cl-list">
                {changelog.slice(0, changelogShown).map((e) => (
                  <li key={e.id} className={`md-cl-entry is-${e.kind}`}>
                    <span className="md-cl-dot" aria-hidden="true" />
                    <div className="md-cl-head">
                      <h3 className="md-cl-version">{e.version}</h3>
                      {e.kind === 'running' ? <Tag tone="good">{VERSION_KIND_LABEL.running}</Tag> : null}
                      {e.kind === 'newer' ? <Tag tone="needs">{VERSION_KIND_LABEL.newer}</Tag> : null}
                      {e.type !== 'release' ? <Tag tone="neutral">{TYPE_LABEL[e.type]}</Tag> : null}
                      {e.date ? <span className="md-cl-date">{e.date}</span> : null}
                    </div>
                    <div className="md-cl-body">
                      {e.markdown ? (
                        <ModrinthTextView markdown={e.markdown} full images={workspace.modrinthLookupOn === true} />
                      ) : (
                        <p className="md-tab-note">The author wrote no notes for this release.</p>
                      )}
                    </div>
                  </li>
                ))}
              </ol>
              {changelog.length > changelogShown ? (
                <button type="button" className="md-cl-more" onClick={() => setChangelogShown((n) => n + 10)}>
                  Show {Math.min(10, changelog.length - changelogShown)} older ({changelog.length - changelogShown} left)
                </button>
              ) : null}
              </>
            )}
          </Panel>
        ) : null}

        {mtab === 'versions' ? (
          <Panel title="Versions" level={2}>
            {!mod.modrinthProjectId ? (
              <EmptyState title="Not linked to Modrinth">
                This jar is not on Modrinth, so WatchTower has no releases to offer.
              </EmptyState>
            ) : activeQ.isPending ? (
              <LoadingState what={allVersions ? 'every version' : 'compatible versions'} />
            ) : activeQ.isError ? (
              <EmptyState
                title="WatchTower could not get the release list from Modrinth."
                action={
                  <Button kind="ghost" small onClick={() => void activeQ.refetch()}>
                    Try again
                  </Button>
                }
              />
            ) : (
              <>
                <div className="md-ver-bar">
                  <Segmented
                    label="Which versions to list"
                    value={allVersions ? 'all' : 'this'}
                    items={[
                      { id: 'this', label: 'This game version only' },
                      { id: 'all', label: 'All versions' },
                    ]}
                    onChange={(id) => {
                      setAllVersions(id === 'all');
                      setShownRows(VERSION_PAGE);
                    }}
                  />
                </div>
                {versionRows.length === 0 ? (
                  <EmptyState title="No releases listed">
                    Modrinth returned no compatible versions for this server.
                  </EmptyState>
                ) : (
                  <>
                    {!hasRunningRow ? (
                      <p className="md-muted md-ver-running-note">
                        Running {mod.version}. Modrinth does not list that version.
                      </p>
                    ) : null}
                    <Table
                      caption="Versions on Modrinth"
                      columns={versionColumns(Boolean(idMatchNote), mutateBusy || !caps.canMutate, caps.mutateBlockedTitle, (row) =>
                        triggerVersionSwap(
                          row.id,
                          row.version,
                          versions.find((v) => v.id === row.id) ?? allList?.find((v) => v.id === row.id),
                        ),
                      )}
                      rows={versionRows.slice(0, shownRows)}
                      rowKey={(r) => `${r.id}|${r.kind}|${r.version}`}
                    />
                    {versionRows.length > shownRows ? (
                      <div className="md-ver-more">
                        <Button kind="ghost" small onClick={() => setShownRows((n) => n + VERSION_PAGE)}>
                          Show {Math.min(VERSION_PAGE, versionRows.length - shownRows)} more
                        </Button>
                        <span className="md-muted">
                          {shownRows} of {versionRows.length}
                        </span>
                      </div>
                    ) : null}
                    {allVersions && allQ.data?.truncated ? (
                      <p className="md-muted">Modrinth has more versions than WatchTower lists here. The newest {versionRows.length} are shown.</p>
                    ) : null}
                  </>
                )}
              </>
            )}
            {releasesHref ? (
              <p className="md-panel-foot-inline">
                <a href={releasesHref} target="_blank" rel="noopener noreferrer" className="md-link">
                  All releases on Modrinth
                </a>
              </p>
            ) : null}
          </Panel>
        ) : null}

        {mtab === 'dependencies' ? (
          <Panel title="Dependencies" level={2}>
            <DependencyColumns
              full
              modName={mod.displayName}
              needs={needsRows}
              neededBy={neededByRows}
              incompatible={incompatibleRows}
              discouraged={discouragedRows}
              openable={installedIds}
              onOpenMod={onSelectMod}
              emptyNeeds="Needs no other mod."
              emptyNeededBy="No other mod needs it."
            />
          </Panel>
        ) : null}

        {mtab === 'configs' ? (
          <Panel title={`Config files (${configCard.total})`} level={2}>
            {!caps.canConfig ? (
              <p className="md-tab-note">Only an admin or the owner can see config files.</p>
            ) : configListErr ? (
              configListErr.isDisabled ? (
                <p className="md-muted md-flat">{configListErr.message}</p>
              ) : (
                <ErrorState
                  error={configsQ.error}
                  action={
                    <Button kind="ghost" small onClick={() => void configsQ.refetch()}>
                      Try again
                    </Button>
                  }
                />
              )
            ) : detail.matchingConfigs.length === 0 ? (
              <p className="md-tab-note">This mod has no config file that WatchTower can find.</p>
            ) : (
              <>
                <ul className="md-sublist md-scroll">
                  {detail.matchingConfigs.map((cfg) => (
                    <li key={cfg.path} className="md-sublist-row" title={cfg.path}>
                      <button type="button" className="md-cfg-link" onClick={() => setDialogConfigPath(cfg.path)}>
                        {cfg.path.split('/').pop() || cfg.path}
                      </button>
                      <span className="md-mono md-muted">{cfg.path}</span>
                    </li>
                  ))}
                </ul>
                {configCard.backupLine ? <p className="md-muted md-flat">{configCard.backupLine}</p> : null}
                <p className="md-panel-foot-inline">
                  <Link href={configsHref(mod.id)} className="md-link">
                    Open in Configs
                  </Link>
                </p>
              </>
            )}
          </Panel>
        ) : null}
      </div>

      <Dialog
        open={dialogConfigPath !== null && caps.canConfig}
        title={dialogConfigPath ?? 'Config file'}
        onClose={() => {
          setConfigDirty(false);
          setDialogConfigPath(null);
        }}
        dirty={configDirty}
      >
        {dialogConfigPath ? (
          <ModConfigsEditor
            caps={caps}
            mod={{ id: mod.id, modrinthSlug: mod.modrinthSlug }}
            preferredPath={dialogConfigPath}
            hideFileList
            inDialog
            onDirtyChange={setConfigDirty}
          />
        ) : null}
      </Dialog>

      <p className="md-page-foot">{HISTORY_FOOT}</p>
    </div>
  );
}
