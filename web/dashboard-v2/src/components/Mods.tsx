import { useEffect, useMemo, useRef, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from '@/api/client';
import { invalidate, keys } from '@/api/query-keys';
import { useNav } from '@/nav';
import { asArray, asRecord, bool, cn, get, str, timeAgo } from '@/lib/utils';
import {
  buildBadgeMaps,
  buildCatalogRows,
  enrichedFactsMods,
} from '@/features/mods/catalog';
import { parseCatalogFilter } from '@/features/mods/side';
import type { CatalogFilter, CatalogRow } from '@/features/mods/types';
import { catalogJarRaw } from '@/features/mods/catalog-columns';
import { enrichUpdateImpactForDisplay } from '@/features/mods/update-impact-enrich';
import {
  deskImpactBand,
  updatesImpactSummary,
  updatesImpactVerdict,
  updatesModrinthUrl,
  updatesVersionSides,
} from '@/features/mods/updates-catalog-columns';
import { selectionHasNonSafe } from '@/features/mods/batch-selection';
import {
  fingerprintForBatch,
  impactFingerprint,
  jobIdFromAccepted,
  MUTATE_STAGE_LABELS,
  versionIdFromUpdateRow,
} from '@/features/mods/mutate-api';
import { DeskPage } from './layout/DeskPage';
import { PageHeader } from './PageHero';
import { Plate } from './Plate';
import { MetaButton } from '@/components/ui/desk';
import { ModDetailPage } from './mods/ModDetailPage';
import { DeskCatalogList } from './mods/DeskCatalogList';
import { DeskModUpdateDetail } from './mods/DeskModUpdateDetail';
import { DeskConflictsPlate } from './mods/DeskConflictsPlate';
import { DeskLogErrorsPlate } from './mods/DeskLogErrorsPlate';
import { DeskChangesPlate } from './mods/DeskChangesPlate';
import { DeskModrinthConsole } from './mods/DeskModrinthConsole';
import { DeskForensicsPlate } from './mods/DeskForensicsPlate';
import { MODS_STRIP, parseModsView, type ModsView } from '@/features/mods/mods-view';
import { guessModIdFromConfigPath } from '@/features/mods/config-paths';
import { ModUpdateManager, type DeskUpdateItem } from './mods/ModUpdateManager';
import {
  DeskMutateConfirm,
  type DeskMutateItem,
  type DeskMutateKind,
} from './mods/DeskMutateConfirm';
import {
  useCanDisableMods,
  useCanEditConfigs,
  useCanMutateMods,
  VIEW_ONLY_TITLE,
} from '@/app/permissions';
import { ModsRestartBanner } from './mods/ModsRestartBanner';
import { DeskConfigsModal } from './mods/DeskConfigsModal';
import {
  RotateCcw,
  AlertTriangle,
  ShieldCheck,
  History,
  Boxes,
  Globe,
  FileSearch,
} from 'lucide-react';

const TECH_NAMES_KEY = 'wt.techNames';

function parseDeskFilter(raw: string | undefined): CatalogFilter {
  return parseCatalogFilter(raw);
}

function couldNotApply(raw: unknown): string {
  const msg =
    raw instanceof Error
      ? str(raw.message)
      : typeof raw === 'string'
        ? raw
        : '';
  const text = msg.trim() || 'Could not apply update';
  if (/could not apply update/i.test(text)) return text;
  return `Could not apply update. ${text}`;
}

function rowHighWorldRisk(
  row: CatalogRow | undefined,
  worldRiskById: Map<string, Record<string, unknown>>,
): boolean {
  if (!row) return false;
  const wr = asRecord(worldRiskById.get(row.id) ?? row.world_risk);
  return str(wr.level).toLowerCase() === 'high' || bool(wr.high);
}

const STRIP_ICONS: Record<ModsView, typeof Boxes> = {
  mods: Boxes,
  updates: RotateCcw,
  conflicts: ShieldCheck,
  'log-errors': AlertTriangle,
  changes: History,
  modrinth: Globe,
  forensics: FileSearch,
};


function EmptyCopyPlate({ copy }: { copy: string }) {
  return (
    <Plate>
      <p className="font-mono text-xs text-[color:var(--wt-text-low)] p-4">{copy}</p>
    </Plate>
  );
}

export function Mods() {
  const { params, setRoute } = useNav();
  const view = parseModsView(params.view);
  const filter = parseDeskFilter(params.filter);
  const showDetail = Boolean(params.mod) && view === 'mods';

  const queryClient = useQueryClient();
  const [scanError, setScanError] = useState<string | null>(null);

  const opsQ = useQuery({ queryKey: keys.opsCache, queryFn: api.opsCache, retry: false });
  const factsQ = useQuery({ queryKey: keys.facts, queryFn: api.facts, retry: false });
  const settingsQ = useQuery({ queryKey: keys.settings, queryFn: api.settings, retry: false });
  const modrinthQ = useQuery({
    queryKey: keys.modrinthStatus,
    queryFn: api.modrinthStatus,
    retry: false,
    refetchInterval: (q) => (bool(asRecord(q.state.data).running) ? 1500 : false),
  });

  const settings = asRecord(settingsQ.data);
  const modrinthLookupEnabled = settings.modrinth_lookup as boolean | undefined;
  const settingsLoaded = settingsQ.isSuccess;
  const scanAllowed = settingsLoaded && modrinthLookupEnabled !== false;

  const scanM = useMutation({
    mutationFn: () => api.modrinthScanStart(),
    onSuccess: () => {
      setScanError(null);
      for (const key of invalidate.afterModrinthScan) {
        void queryClient.invalidateQueries({ queryKey: key });
      }
    },
    onError: (e) => {
      const msg = (e as Error)?.message || 'Scan failed';
      setScanError(msg);
    },
  });

  const modrinthStatus = asRecord(modrinthQ.data);
  const modrinthRunning = bool(modrinthStatus.running);
  const prevModrinthRunning = useRef(modrinthRunning);
  useEffect(() => {
    if (prevModrinthRunning.current && !modrinthRunning && modrinthStatus.success !== false) {
      for (const key of invalidate.afterModrinthScan) {
        void queryClient.invalidateQueries({ queryKey: key });
      }
    }
    prevModrinthRunning.current = modrinthRunning;
  }, [modrinthRunning, modrinthStatus.success, queryClient]);

  const ops = asRecord(opsQ.data);
  const factsRoot = asRecord(factsQ.data);
  const factsOptional = asRecord(factsRoot.optional ?? factsRoot);
  const factsMods = useMemo(() => enrichedFactsMods(ops, factsOptional), [ops, factsOptional]);
  const badgeMaps = useMemo(() => buildBadgeMaps(ops, factsOptional), [ops, factsOptional]);
  const catalogRows = useMemo(
    () => buildCatalogRows(asRecord(get(ops, 'running_mods')), factsMods, badgeMaps),
    [ops, factsMods, badgeMaps],
  );

  const modrinthUpdates = asArray<Record<string, unknown>>(
    factsOptional.modrinth_updates ?? get(ops, 'modrinth_scan', 'updates'),
  );

  const updateRows = useMemo(() => {
    return modrinthUpdates.map((raw) => enrichUpdateImpactForDisplay(raw, factsMods));
  }, [modrinthUpdates, factsMods]);

  const deskUpdates: DeskUpdateItem[] = useMemo(() => {
    const byId = new Map(catalogRows.map((r) => [r.id, r]));
    const out: DeskUpdateItem[] = [];
    const seen = new Set<string>();
    for (const row of updateRows) {
      const id = str(row.mod_id || row.id);
      if (!id) continue;
      const band = deskImpactBand(updatesImpactVerdict(row));
      const sides = updatesVersionSides(row);
      const cat = byId.get(id);
      seen.add(id);
      const related = str(row.related_pair);
      const partner = related ? byId.get(related) : undefined;
      out.push({
        id,
        display_name: str(row.display_name || cat?.display_name || id),
        version: sides.current || str(cat?.version) || undefined,
        latest: sides.latest || undefined,
        band,
        impact_summary: updatesImpactSummary(row),
        blockers: asArray(row.blockers),
        co_updates: asArray(row.co_updates),
        dependents: asArray(row.dependents),
        jar: catalogJarRaw(cat ?? {}) || undefined,
        impact_verdict: updatesImpactVerdict(row),
        related_pair: related || undefined,
        related_pair_name: partner
          ? str(partner.modrinth_title || partner.display_name || related)
          : related || undefined,
        modrinth_url: updatesModrinthUrl(row, cat ?? {}) || undefined,
        modrinth_icon_url: str(cat?.modrinth_icon_url || row.modrinth_icon_url) || undefined,
      });
    }
    for (const cat of catalogRows) {
      if (cat.modrinth_outdated !== true || seen.has(cat.id)) continue;
      const latest = str(cat.modrinth_compatible_version_number);
      if (!latest) continue;
      out.push({
        id: cat.id,
        display_name: str(cat.display_name || cat.id),
        version: str(cat.version) || undefined,
        latest,
        band: 'unknown',
        impact_summary: str(cat.modrinth_update_label),
        blockers: [],
        co_updates: [],
        dependents: [],
        jar: catalogJarRaw(cat) || undefined,
        impact_verdict: 'unknown',
        modrinth_url: updatesModrinthUrl(null, cat) || undefined,
        modrinth_icon_url: str(cat.modrinth_icon_url) || undefined,
      });
    }
    return out;
  }, [updateRows, catalogRows]);

  const recommendations = asArray<Record<string, unknown>>(factsOptional.mod_recommendations);
  const modIssues = asArray<Record<string, unknown>>(get(ops, 'mod_issues', 'entries'));
  const modLogErrors = asRecord(get(ops, 'mod_log_errors'));
  const modsInventory = asRecord(get(ops, 'mods_inventory'));

  const conflictSource = recommendations.length
    ? recommendations
    : modIssues.filter((iss) => !iss.resolved);

  const inventoryDiff = asRecord(modsInventory.diff);
  const added = asArray<Record<string, unknown>>(inventoryDiff.added);
  const removed = asArray<Record<string, unknown>>(inventoryDiff.removed);
  const changed = asArray<Record<string, unknown>>(inventoryDiff.changed);
  const hasChanges =
    bool(inventoryDiff.has_changes) || added.length + removed.length + changed.length > 0;

  const selectedMod = useMemo(
    () => (params.mod ? catalogRows.find((r) => r.id === params.mod) : undefined),
    [catalogRows, params.mod],
  );

  const [showTechNames, setShowTechNames] = useState(() => {
    try {
      return localStorage.getItem(TECH_NAMES_KEY) === 'true';
    } catch {
      return false;
    }
  });
  const [jobId, setJobId] = useState<string | null>(null);
  const [mutateError, setMutateError] = useState<string | null>(null);
  const [confirmKind, setConfirmKind] = useState<DeskMutateKind | null>(null);
  const [confirmItems, setConfirmItems] = useState<DeskMutateItem[]>([]);
  const [allowNonSafe, setAllowNonSafe] = useState(false);
  const [confirmWorldRisk, setConfirmWorldRisk] = useState(false);
  const [worldRiskGate, setWorldRiskGate] = useState(false);
  const [mutateBusy, setMutateBusy] = useState(false);
  const canMutate = useCanMutateMods();
  const canDisableMods = useCanDisableMods();
  const canEditConfigs = useCanEditConfigs();
  const [batchSelectedIds, setBatchSelectedIds] = useState<string[]>([]);
  const [configsOpen, setConfigsOpen] = useState(false);
  const configPanel =
    params.panel && params.panel.startsWith('config/') ? params.panel : null;

  useEffect(() => {
    if (showDetail && configPanel && canEditConfigs) {
      setConfigsOpen(true);
      return;
    }
    if (!showDetail || !canEditConfigs) setConfigsOpen(false);
  }, [showDetail, configPanel, canEditConfigs]);

  useEffect(() => {
    if (view !== 'mods' || showDetail) return;
    if (filter !== 'updates') return;
    setRoute({ tab: 'mods', view: 'updates', mod: undefined, filter: undefined }, true);
  }, [view, showDetail, filter, setRoute]);

  function handleTechNames(next: boolean) {
    setShowTechNames(next);
    try {
      localStorage.setItem(TECH_NAMES_KEY, String(next));
    } catch {
      /* ignore quota / private mode */
    }
  }

  const lastMutateModId = useRef<string | undefined>(undefined);
  const jobDoneRef = useRef<string | null>(null);
  const jobClearTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  const detailModId = confirmKind === 'swap' ? selectedMod?.id || '' : '';
  const undoModId = confirmKind === 'undo' ? selectedMod?.id || '' : '';

  const jobQ = useQuery({
    queryKey: jobId ? keys.modsMutateJob(jobId) : keys.modsMutateJob('none'),
    queryFn: () => api.modsMutateJob(jobId!),
    enabled: !!jobId,
    retry: false,
    refetchInterval: (q) => {
      const state = str(asRecord(q.state.data).state);
      return state === 'done' || state === 'failed' || state === 'cancelled' ? false : 600;
    },
  });

  const versionsQ = useQuery({
    queryKey: keys.modsMutateVersions(detailModId || 'none'),
    queryFn: () => api.modsMutateVersions({ mod_id: detailModId }),
    enabled: confirmKind === 'swap' && !!detailModId,
    retry: false,
  });

  const backupsQ = useQuery({
    queryKey: keys.modsMutateBackups(undoModId || 'none'),
    queryFn: () => api.modsMutateBackups(undoModId),
    enabled: confirmKind === 'undo' && !!undoModId,
    retry: false,
  });

  const mutateStatusQ = useQuery({
    queryKey: keys.modsMutateStatus,
    queryFn: api.modsMutateStatus,
    retry: false,
    refetchInterval: 15_000,
  });

  function invalidateMutate(extra?: { jobId?: string; modId?: string }) {
    for (const key of invalidate.afterModMutate) {
      void queryClient.invalidateQueries({ queryKey: key });
    }
    if (extra?.jobId) void queryClient.invalidateQueries({ queryKey: keys.modsMutateJob(extra.jobId) });
    if (extra?.modId) void queryClient.invalidateQueries({ queryKey: keys.modsMutateBackups(extra.modId) });
  }

  useEffect(() => {
    if (!jobId) {
      jobDoneRef.current = null;
      return;
    }
    const rec = asRecord(jobQ.data);
    const state = str(rec.state);
    if (jobQ.isError || state === 'failed') {
      setMutateError(
        couldNotApply(str(rec.error || (jobQ.error as Error)?.message) || 'Could not apply update'),
      );
      return;
    }
    if (state !== 'done') return;
    if (jobDoneRef.current !== jobId) {
      jobDoneRef.current = jobId;
      const modId = lastMutateModId.current || str(rec.mod_id) || undefined;
      invalidateMutate({ jobId, modId });
    }
    // Keep the clear timer across invalidate refetch. Do not clearTimeout when
    // jobQ.data identity changes — that re-entry used to cancel the 900ms read.
    if (jobClearTimerRef.current == null) {
      jobClearTimerRef.current = setTimeout(() => {
        jobClearTimerRef.current = null;
        setJobId(null);
      }, 900);
    }
  }, [jobId, jobQ.data, jobQ.isError, jobQ.error, queryClient]);

  useEffect(() => {
    return () => {
      if (jobClearTimerRef.current == null) return;
      clearTimeout(jobClearTimerRef.current);
      jobClearTimerRef.current = null;
    };
  }, [jobId]);

  useEffect(() => {
    if (!params.mod) return;
    if (opsQ.isPending || factsQ.isPending) return;
    if (selectedMod) return;
    setRoute({ tab: 'mods', view: 'mods', mod: undefined, filter: params.filter }, true);
  }, [params.mod, params.filter, selectedMod, opsQ.isPending, factsQ.isPending, setRoute]);

  function goView(next: ModsView) {
    setRoute({
      tab: 'mods',
      view: next === 'mods' ? 'mods' : next,
      mod: undefined,
      panel: undefined,
      filter: next === 'mods' ? params.filter : undefined,
    });
  }

  function setFilterChip(next: CatalogFilter) {
    setRoute({
      tab: 'mods',
      view: 'mods',
      mod: undefined,
      panel: undefined,
      filter: next === 'all' ? undefined : next,
    });
  }

  function openMod(id: string) {
    setRoute({ tab: 'mods', view: 'mods', mod: id, filter: params.filter, panel: undefined });
  }

  function closeConfirm() {
    if (mutateBusy) return;
    setConfirmKind(null);
    setConfirmWorldRisk(false);
    setWorldRiskGate(false);
    setAllowNonSafe(false);
  }

  function deskItemFor(row: CatalogRow | undefined, extra?: Partial<DeskMutateItem>): DeskMutateItem {
    return {
      mod_id: row?.id || extra?.mod_id || '',
      label: extra?.label || str(row?.display_name || row?.id),
      fromVersion: extra?.fromVersion,
      toVersion: extra?.toVersion,
    };
  }

  function openBatch(selectedIds: string[]) {
    const byId = new Map(deskUpdates.map((u) => [u.id, u]));
    const items: DeskMutateItem[] = [];
    for (const id of selectedIds) {
      const u = byId.get(id);
      if (!u) continue;
      items.push({
        mod_id: id,
        label: u.display_name,
        fromVersion: u.version,
        toVersion: u.latest,
      });
    }
    setBatchSelectedIds(selectedIds);
    setAllowNonSafe(false);
    setMutateError(null);
    setConfirmItems(items);
    setConfirmKind('batch');
  }

  function openSwap() {
    if (!selectedMod) return;
    const updateRow = updateRows.find((r) => str(r.mod_id || r.id) === selectedMod.id);
    const sides = updatesVersionSides(updateRow);
    setMutateError(null);
    setAllowNonSafe(false);
    lastMutateModId.current = selectedMod.id;
    setConfirmItems([
      deskItemFor(selectedMod, {
        fromVersion: sides.current || str(selectedMod.version) || undefined,
        toVersion: sides.latest || undefined,
      }),
    ]);
    setConfirmKind('swap');
  }

  function mutateRow(row?: CatalogRow): CatalogRow | undefined {
    if (row) return row;
    const id = lastMutateModId.current || confirmItems[0]?.mod_id || selectedMod?.id;
    if (!id) return selectedMod;
    return catalogRows.find((r) => r.id === id) ?? selectedMod;
  }

  function openEnable(row?: CatalogRow) {
    const target = mutateRow(row);
    if (!target) return;
    setMutateError(null);
    setWorldRiskGate(false);
    setConfirmWorldRisk(false);
    lastMutateModId.current = target.id;
    setConfirmItems([deskItemFor(target)]);
    setConfirmKind('enable');
  }

  function openDisable(row?: CatalogRow) {
    const target = mutateRow(row);
    if (!target) return;
    setMutateError(null);
    setWorldRiskGate(rowHighWorldRisk(target, badgeMaps.worldRiskById));
    setConfirmWorldRisk(false);
    lastMutateModId.current = target.id;
    setConfirmItems([deskItemFor(target)]);
    setConfirmKind('disable');
  }

  function openUndo() {
    if (!selectedMod) return;
    setMutateError(null);
    lastMutateModId.current = selectedMod.id;
    setConfirmItems([deskItemFor(selectedMod)]);
    setConfirmKind('undo');
  }

  function openQuarantine() {
    if (!selectedMod) return;
    setMutateError(null);
    setWorldRiskGate(rowHighWorldRisk(selectedMod, badgeMaps.worldRiskById));
    setConfirmWorldRisk(false);
    lastMutateModId.current = selectedMod.id;
    setConfirmItems([deskItemFor(selectedMod)]);
    setConfirmKind('quarantine');
  }

  async function runQuarantine() {
    if (!selectedMod) return;
    setMutateError(null);
    try {
      const body = await api.modsMutateQuarantine({
        mod_id: selectedMod.id,
        confirm: true,
        jar: catalogJarRaw(selectedMod) || undefined,
        confirm_world_risk: worldRiskGate ? true : undefined,
      });
      const id = jobIdFromAccepted(asRecord(body));
      setJobId(id || null);
      invalidateMutate({ jobId: id || undefined, modId: selectedMod.id });
      setConfirmKind(null);
    } catch (e) {
      const msg = (e as Error)?.message || 'Could not apply update';
      if (msg.includes('world_risk_confirm_required')) {
        setWorldRiskGate(true);
        setConfirmWorldRisk(false);
        setMutateError(couldNotApply(msg));
        return;
      }
      setMutateError(couldNotApply(msg));
    }
  }

  async function runBatch(
    steps: Array<{ mod_id: string; modrinth_version_id: string }>,
    rows: Record<string, unknown>[],
    allow: boolean,
  ) {
    setMutateError(null);
    try {
      const fingerprint = fingerprintForBatch(steps, rows);
      const body = await api.modsMutateBatch({
        steps,
        impact_fingerprint: fingerprint,
        confirm: true,
        allow_non_safe: allow || undefined,
        continue_on_failure: false,
      });
      const id = jobIdFromAccepted(asRecord(body));
      setJobId(id || null);
      invalidateMutate({ jobId: id || undefined });
      setConfirmKind(null);
    } catch (e) {
      setMutateError(couldNotApply((e as Error)?.message || 'Could not apply update'));
    }
  }

  async function runSwap() {
    if (!selectedMod) return;
    const updateRow = updateRows.find((r) => str(r.mod_id || r.id) === selectedMod.id);
    const versionList = asArray<Record<string, unknown>>(asRecord(versionsQ.data).versions);
    const modrinth_version_id =
      versionIdFromUpdateRow(updateRow) || str(asRecord(versionList[0]).id);
    if (!modrinth_version_id) {
      setMutateError(
        couldNotApply('Selected updates are missing Modrinth version ids. Re-run a Modrinth scan.'),
      );
      return;
    }
    setMutateError(null);
    try {
      const body = await api.modsMutateSwap({
        mod_id: selectedMod.id,
        modrinth_version_id,
        impact_fingerprint: impactFingerprint({
          mod_id: selectedMod.id,
          version_id: modrinth_version_id,
          verdict: str(updateRow?.impact_verdict),
          summary: str(updateRow?.impact_summary),
          blockers: updateRow?.blockers,
        }),
        confirm: true,
        jar: catalogJarRaw(selectedMod) || undefined,
      });
      const id = jobIdFromAccepted(asRecord(body));
      setJobId(id || null);
      invalidateMutate({ jobId: id || undefined, modId: selectedMod.id });
      setConfirmKind(null);
    } catch (e) {
      setMutateError(couldNotApply((e as Error)?.message || 'Could not apply update'));
    }
  }

  async function runEnable() {
    const target = mutateRow();
    if (!target) return;
    const jar = catalogJarRaw(target);
    if (!jar) {
      setMutateError(couldNotApply('Missing jar name'));
      return;
    }
    setMutateError(null);
    try {
      await api.modsEnable({ jar });
      invalidateMutate({ modId: target.id });
      setConfirmKind(null);
    } catch (e) {
      setMutateError(couldNotApply((e as Error)?.message || 'Could not apply update'));
    }
  }

  async function runDisable() {
    const target = mutateRow();
    if (!target) return;
    const jar = catalogJarRaw(target);
    if (!jar) {
      setMutateError(couldNotApply('Missing jar name'));
      return;
    }
    setMutateError(null);
    try {
      await api.modsDisable({
        jar,
        confirm_world_risk: worldRiskGate ? true : undefined,
      });
      invalidateMutate({ modId: target.id });
      setConfirmKind(null);
    } catch (e) {
      const msg = (e as Error)?.message || 'Could not apply update';
      if (msg.includes('world_risk_confirm_required')) {
        setWorldRiskGate(true);
        setConfirmWorldRisk(false);
        setMutateError(couldNotApply(msg));
        return;
      }
      setMutateError(couldNotApply(msg));
    }
  }

  async function runUndo() {
    if (!selectedMod) return;
    setMutateError(null);
    try {
      const backups = asArray<Record<string, unknown>>(asRecord(backupsQ.data).backups);
      const backupId = str(asRecord(backups[0]).id || asRecord(backups[0]).backup_id);
      const body = backupId
        ? await api.modsMutateUndo({ backup_id: backupId, confirm: true })
        : await api.modsMutateUndo({ mod_id: selectedMod.id, confirm: true });
      const id = jobIdFromAccepted(asRecord(body));
      setJobId(id || null);
      invalidateMutate({ jobId: id || undefined, modId: selectedMod.id });
      setConfirmKind(null);
    } catch (e) {
      setMutateError(couldNotApply((e as Error)?.message || 'Could not apply update'));
    }
  }

  async function onConfirmMutate() {
    if (confirmKind === 'batch') {
      const rows: Record<string, unknown>[] = [];
      const steps: Array<{ mod_id: string; modrinth_version_id: string }> = [];
      for (const id of batchSelectedIds) {
        const row = updateRows.find((r) => str(r.mod_id || r.id) === id);
        if (row) rows.push(row);
        steps.push({
          mod_id: id,
          modrinth_version_id: versionIdFromUpdateRow(row),
        });
      }
      if (steps.some((s) => !s.modrinth_version_id)) {
        setMutateError(
          'Selected updates are missing Modrinth version ids. Re-run a Modrinth scan.',
        );
        return;
      }
      setMutateBusy(true);
      try {
        await runBatch(steps, rows, allowNonSafe);
      } finally {
        setMutateBusy(false);
      }
      return;
    }
    setMutateBusy(true);
    try {
      if (confirmKind === 'swap') await runSwap();
      else if (confirmKind === 'enable') await runEnable();
      else if (confirmKind === 'disable') await runDisable();
      else if (confirmKind === 'undo') await runUndo();
      else if (confirmKind === 'quarantine') await runQuarantine();
    } finally {
      setMutateBusy(false);
    }
  }

  const batchSelectableRows = useMemo(
    () => updateRows.map((r) => ({
      mod_id: str(r.mod_id || r.id),
      impact_verdict: str(r.impact_verdict),
    })),
    [updateRows],
  );
  const needsNonSafe =
    confirmKind === 'batch' ? selectionHasNonSafe(batchSelectedIds, batchSelectableRows) : false;
  const liveServer = asRecord(mutateStatusQ.data).live_server !== false;
  const jobRec = asRecord(jobQ.data);
  const jobState = str(jobRec.state);
  const jobFailed = jobQ.isError || jobState === 'failed';
  const jobLabel = jobFailed
    ? couldNotApply(str(jobRec.error || (jobQ.error as Error)?.message) || 'Could not apply update')
    : MUTATE_STAGE_LABELS[jobState] || jobState || 'Queued';
  const swapUpdateRow = confirmKind === 'swap' && selectedMod
    ? updateRows.find((r) => str(r.mod_id || r.id) === selectedMod.id)
    : undefined;
  const confirmImpactSummary =
    confirmKind === 'batch'
      ? needsNonSafe
        ? 'Selection includes Caution or Break updates. Confirm allow non-safe before applying.'
        : undefined
      : confirmKind === 'swap'
        ? str(swapUpdateRow?.impact_summary) || undefined
        : undefined;
  const confirmImpactVerdict =
    confirmKind === 'batch'
      ? needsNonSafe
        ? 'caution'
        : 'safe'
      : confirmKind === 'swap'
        ? str(swapUpdateRow?.impact_verdict) || undefined
        : undefined;

  const scannedAtRaw = str(
    get(ops, 'mods_scanned_at') ||
      asRecord(modrinthQ.data).checked_at ||
      asRecord(asRecord(modrinthQ.data).last_run).finished_at,
  );
  const scannedAt = Number.isFinite(Date.parse(scannedAtRaw)) ? timeAgo(scannedAtRaw) : null;
  const loaderLine = str(factsOptional.loader || ops.loader || get(ops, 'server', 'loader'));
  const catalogError = opsQ.isError || factsQ.isError;
  const detailPending = showDetail && !selectedMod && (opsQ.isPending || factsQ.isPending);

  const scanBusy = scanM.isPending || modrinthRunning;
  const scanDisabled = !scanAllowed || scanBusy;
  const scanHint = settingsQ.isError
    ? 'Could not load settings — scan disabled.'
    : modrinthLookupEnabled === false
      ? 'Modrinth lookup is off in Settings.'
      : undefined;

  const modrinthStats = asRecord(modrinthStatus.stats);
  const scanMods = asArray<Record<string, unknown>>(get(ops, 'modrinth_scan', 'mods'));
  const topOutdated = asArray<Record<string, unknown>>(modrinthStats.top_outdated);
  const modrinthMatchRows = scanMods.length ? scanMods : topOutdated;

  const modsStrip = (
    <div className="flex flex-wrap items-center gap-1.5">
      {MODS_STRIP.map((tab) => {
        const Icon = STRIP_ICONS[tab.id];
        const isActive = view === tab.id;
        const count =
          tab.id === 'mods' ? catalogRows.length : tab.id === 'updates' ? deskUpdates.length : undefined;
        return (
          <button
            key={tab.id}
            type="button"
            onClick={() => goView(tab.id)}
            className={cn(
              'flex items-center gap-2 border px-3 py-1.5 font-mono text-xs font-bold transition-all cursor-pointer select-none',
              isActive
                ? 'border-primary bg-primary/10 text-primary shadow-sm'
                : 'border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] text-[color:var(--wt-text-low)] hover:border-primary/40 hover:text-foreground',
            )}
          >
            <Icon
              size={14}
              className={
                isActive
                  ? 'text-primary'
                  : tab.id === 'updates' && deskUpdates.length > 0
                    ? 'text-emerald-400'
                    : 'text-muted-foreground'
              }
            />
            <span>{tab.label}</span>
            {count != null && (
              <span
                className={cn(
                  'rounded-none px-1.5 py-0.2 text-[0.68rem] tabular-nums',
                  isActive
                    ? 'bg-primary/20 text-primary'
                    : tab.id === 'updates' && deskUpdates.length > 0
                      ? 'bg-emerald-500/20 text-emerald-400 font-bold'
                      : 'bg-[color:var(--wt-bg1)] text-[color:var(--wt-text-low)]',
                )}
              >
                {count}
              </span>
            )}
          </button>
        );
      })}
    </div>
  );

  const mutateModals = (
    <>
      <DeskConfigsModal
        open={configsOpen}
        preferredPath={configPanel}
        onClose={() => {
          setConfigsOpen(false);
          if (configPanel) {
            setRoute({ tab: 'mods', view: 'mods', mod: params.mod, panel: undefined });
          }
        }}
        mod={
          selectedMod
            ? { id: selectedMod.id, modrinth_slug: selectedMod.modrinth_slug ?? null }
            : null
        }
      />

      <DeskMutateConfirm
        open={!!confirmKind}
        kind={confirmKind || 'swap'}
        items={confirmItems}
        impactSummary={confirmImpactSummary}
        impactVerdict={confirmImpactVerdict}
        liveServer={liveServer}
        needsNonSafe={needsNonSafe}
        allowNonSafe={allowNonSafe}
        onAllowNonSafeChange={needsNonSafe ? setAllowNonSafe : undefined}
        worldRisk={(confirmKind === 'disable' || confirmKind === 'quarantine') && worldRiskGate}
        confirmWorldRisk={confirmWorldRisk}
        onConfirmWorldRiskChange={
          (confirmKind === 'disable' || confirmKind === 'quarantine') && worldRiskGate
            ? setConfirmWorldRisk
            : undefined
        }
        busy={mutateBusy}
        error={mutateError}
        onCancel={closeConfirm}
        onConfirm={() => void onConfirmMutate()}
      />
    </>
  );

  return (
    <DeskPage>
      <ModsRestartBanner />
      <PageHeader
        group="Ops"
        title="Installed Mods"
        sub="Manage installed mods, check Modrinth updates, configure TOML settings, and triage compatibility."
        aside={
          <div className="flex flex-col items-end gap-1">
            <div className="flex items-center gap-3">
              <div className="text-right">
                <p className="wt-meta text-[color:var(--wt-text-low)] m-0">
                  {loaderLine ? `${loaderLine} · ` : null}
                  <span className="font-mono font-bold text-foreground">{catalogRows.length} mods</span>
                </p>
                <p className="text-[0.68rem] font-mono text-muted-foreground m-0 mt-0.5">
                  {scannedAt ? `Modrinth sync: ${scannedAt} · ` : null}
                  {deskUpdates.length} updates found
                </p>
              </div>

              <span title={scanDisabled ? scanHint : undefined} className="inline-flex">
                <MetaButton
                  type="button"
                  disabled={scanDisabled}
                  onClick={() => {
                    if (scanAllowed) scanM.mutate();
                  }}
                  aria-busy={scanBusy}
                  className="text-xs py-1 px-3 font-bold"
                >
                  <RotateCcw size={11} className="inline mr-1 text-primary" />
                  {scanBusy ? 'Checking…' : 'Check for Updates'}
                </MetaButton>
              </span>
            </div>
            {scanError ? (
              <p className="m-0 max-w-sm text-right font-mono text-[0.68rem] text-rose-400" role="alert">
                Could not start Modrinth scan. {scanError}
              </p>
            ) : null}
          </div>
        }
      />

      <div className="flex flex-wrap items-center gap-2 border-b border-[color:var(--wt-line)] pb-3">
        {modsStrip}
      </div>

      {jobId ? (
        <div className="border border-[color:var(--wt-line)] bg-[color:var(--wt-bg1)] px-4 py-2.5 font-mono text-xs" role="status">
          {jobLabel}
        </div>
      ) : null}

      {mutateError && !confirmKind && !jobId ? (
        <Plate className="border-rose-500/40 bg-rose-500/10 px-4 py-3">
          <p className="m-0 font-mono text-xs font-bold text-rose-400">{mutateError}</p>
        </Plate>
      ) : null}

      {detailPending ? (
        <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
          <div className="p-16 text-center text-muted-foreground font-mono text-xs">
            <Boxes size={28} className="mx-auto mb-2 opacity-40" />
          </div>
        </Plate>
      ) : null}

      {showDetail && selectedMod ? (
        <ModDetailPage
          mod={selectedMod}
          badgeMaps={badgeMaps}
          factsMods={factsMods}
          updateRow={
            updateRows.find((r) => str(r.mod_id || r.id) === selectedMod.id) ??
            (selectedMod.modrinth_outdated === true
              ? {
                  mod_id: selectedMod.id,
                  current_version: str(selectedMod.version) || undefined,
                  changelog: str(selectedMod.modrinth_compatible_changelog) || undefined,
                }
              : null)
          }
          showTechNames={showTechNames}
          onBack={() => setRoute({ tab: 'mods', view: 'mods', mod: undefined, filter: params.filter })}
          onSelectMod={(id) => setRoute({ tab: 'mods', view: 'mods', mod: id, filter: params.filter })}
          onOpenUpdateDetail={(modId) =>
            setRoute({ tab: 'mods', view: 'updates', mod: modId, filter: undefined })
          }
          onOpenSwap={openSwap}
          onOpenEnable={openEnable}
          onOpenDisable={openDisable}
          onOpenUndo={openUndo}
          onOpenQuarantine={openQuarantine}
          onOpenConfigs={() => setConfigsOpen(true)}
          mutateBusy={mutateBusy || !!jobId}
          canMutate={canMutate}
          canDisableMods={canDisableMods}
          canEditConfigs={canEditConfigs}
          viewOnlyTitle={VIEW_ONLY_TITLE}
        />
      ) : null}

      {view === 'updates' && params.mod && selectedMod ? (
        <DeskModUpdateDetail
          mod={selectedMod}
          badgeMaps={badgeMaps}
          factsMods={factsMods}
          updateRow={
            updateRows.find((r) => str(r.mod_id || r.id) === selectedMod.id) ??
            (selectedMod.modrinth_outdated === true
              ? {
                  mod_id: selectedMod.id,
                  current_version: str(selectedMod.version) || undefined,
                  changelog: str(selectedMod.modrinth_compatible_changelog) || undefined,
                }
              : null)
          }
          updateModIds={new Set(updateRows.map((r) => str(r.mod_id || r.id)).filter(Boolean))}
          showTechNames={showTechNames}
          onBack={() => setRoute({ tab: 'mods', view: 'updates', mod: undefined, filter: undefined })}
          onOpenProject={(id) => setRoute({ tab: 'mods', view: 'mods', mod: id, filter: params.filter })}
          onSelectRelated={(nextView, modId) =>
            setRoute({ tab: 'mods', view: nextView, mod: modId, filter: undefined })
          }
          onOpenSwap={openSwap}
          onOpenUndo={openUndo}
          mutateBusy={mutateBusy || !!jobId}
          canMutate={canMutate}
          viewOnlyTitle={VIEW_ONLY_TITLE}
        />
      ) : null}

      {view === 'updates' && params.mod && !selectedMod && !opsQ.isPending && !factsQ.isPending ? (
        <Plate className="p-8 space-y-3">
          <p className="m-0 font-mono text-xs font-bold text-foreground">Mod not found</p>
          <p className="m-0 font-mono text-xs text-muted-foreground">
            That id is not in the current catalog. Go back to updates and pick another mod.
          </p>
          <MetaButton
            type="button"
            onClick={() => setRoute({ tab: 'mods', view: 'updates', mod: undefined })}
            className="text-xs py-1 px-3 font-bold"
          >
            Back to updates
          </MetaButton>
        </Plate>
      ) : null}

      {view === 'updates' && !params.mod ? (
        <ModUpdateManager
          updates={deskUpdates}
          onOpenMod={(id) => setRoute({ tab: 'mods', view: 'updates', mod: id, filter: undefined })}
          onOpenBatch={openBatch}
          applyDisabled={mutateBusy || !!jobId || !canMutate}
          canMutate={canMutate}
          viewOnlyTitle={VIEW_ONLY_TITLE}
        />
      ) : null}
      {view === 'conflicts' ? (
        <DeskConflictsPlate rows={conflictSource} onOpenMod={openMod} />
      ) : null}
      {view === 'log-errors' ? (
        <DeskLogErrorsPlate
          opsBlock={modLogErrors}
          factsErrors={factsOptional.mod_log_errors}
          recommendations={recommendations}
          modIssues={modIssues}
          hasReport={!!factsQ.data}
        />
      ) : null}
      {view === 'changes' ? (
        hasChanges ? (
          <DeskChangesPlate
            added={added}
            removed={removed}
            changed={changed}
            catalogRows={catalogRows}
            onOpenMod={openMod}
          />
        ) : (
          <EmptyCopyPlate copy="No jar changes since last boot." />
        )
      ) : null}
      {view === 'modrinth' ? (
        <DeskModrinthConsole
          loadError={modrinthQ.isError}
          status={modrinthStatus}
          matchRows={modrinthMatchRows}
          scanError={scanError}
          lookupEnabled={modrinthLookupEnabled !== false}
          scanBusy={scanBusy}
          scanDisabled={scanDisabled}
          scanHint={scanHint}
          onScan={() => {
            if (scanAllowed) scanM.mutate();
          }}
          onOpenUpdate={(id) => setRoute({ tab: 'mods', view: 'updates', mod: id })}
          onOpenMod={openMod}
          onOpenUpdatesList={() => goView('updates')}
          onOpenSettings={() => setRoute({ tab: 'settings', panel: 'integrations' })}
        />
      ) : null}
      {view === 'forensics' ? (
        <DeskForensicsPlate
          factsOptional={factsOptional}
          hasReport={!!factsQ.data}
          onOpenSettings={() => setRoute({ tab: 'settings', panel: 'integrations' })}
          onOpenConfigPath={(path, modId) => {
            const id = modId || guessModIdFromConfigPath(path);
            if (!id) return;
            setRoute({ tab: 'mods', view: 'mods', mod: id, panel: path });
          }}
        />
      ) : null}

      {view === 'mods' && !showDetail && catalogError ? (
        <Plate className="border-rose-500/40 bg-rose-500/10 px-4 py-3">
          <p className="m-0 font-mono text-xs font-bold text-rose-400">Could not load mods</p>
        </Plate>
      ) : null}

      {view === 'mods' && !showDetail && !catalogError ? (
        <DeskCatalogList
          catalogRows={catalogRows}
          badgeMaps={badgeMaps}
          filter={filter}
          onFilter={setFilterChip}
          updatesCount={deskUpdates.length}
          onUpdatesJump={() => goView('updates')}
          showTechNames={showTechNames}
          onShowTechNamesChange={handleTechNames}
          onOpenMod={openMod}
          onOpenEnable={openEnable}
          onOpenDisable={openDisable}
          canMutate={canMutate}
          canDisableMods={canDisableMods}
          mutateBusy={mutateBusy || !!jobId}
          viewOnlyTitle={VIEW_ONLY_TITLE}
        />
      ) : null}

      {mutateModals}
    </DeskPage>
  );
}
