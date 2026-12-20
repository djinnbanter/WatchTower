import type { ModMutateJob, ModMutateKind } from './modsTypes';
import type { ModHistoryEntry, UpdateBand } from './view';
import { bandWord } from './updatesView';
import { ApiError } from '../../api/client';

/** What the popup needs to know about one mod. A subset of ModMutateItem, so this file does not import the component. */
export type MutateItemInfo = {
  modId: string;
  label: string;
  jar?: string;
  fromVersion?: string;
  toVersion?: string;
  band?: UpdateBand;
  /** The reason label from the server ("Needs another mod"). */
  reasonLabel?: string;
  /** The plain reason sentence from the server. */
  reasonText?: string;
  dependents?: string[];
};

export type ModMutateItem = {
  modId: string;
  label: string;
  jar?: string;
  fromVersion?: string;
  toVersion?: string;
  versionId?: string;
  impactFingerprint?: string;
  expectedSha512?: string;
  projectId?: string;
  backupId?: string;
  backupKind?: string;
  worldRisk?: { high: boolean; level: string; reasons: string[] };
  dependents?: string[];
  /** Modrinth icon, when the page has one. */
  iconUrl?: string;
  /** The update band and the server's reason for it, so the popup can say why a row needs a look. */
  band?: UpdateBand;
  reasonLabel?: string;
  reasonText?: string;
};

export type ModMutateRequest = {
  kind: ModMutateKind;
  items: ModMutateItem[];
  impactSummary?: string;
  impactVerdict?: string;
  needsNonSafe?: boolean;
  allowNonSafeInitial?: boolean;
  continueOnFailure?: boolean;
};

export type MutatePhase = 'confirm' | 'running' | 'done' | 'failed';

export const JOB_RANK: Record<string, number> = {
  queued: 0,
  fetching: 1,
  verifying: 2,
  checking: 3,
  backing_up: 4,
  applying: 5,
  done: 6,
  failed: 6,
  cancelled: 6,
};

export const STEP_ORDER: Record<ModMutateKind, Array<{ key: string; label: string; verb: string }>> = {
  swap: [
    { key: 'fetching', label: 'Download from Modrinth', verb: 'Downloading' },
    { key: 'verifying', label: 'Check the file hash', verb: 'Checking' },
    { key: 'checking', label: 'Check what each new version needs', verb: 'Checking requirements' },
    { key: 'backing_up', label: 'Back up the old jar', verb: 'Backing up' },
    { key: 'applying', label: 'Swap the jar in mods/', verb: 'Swapping in' },
  ],
  batch: [
    { key: 'fetching', label: 'Download from Modrinth', verb: 'Downloading' },
    { key: 'verifying', label: 'Check each file hash', verb: 'Checking' },
    { key: 'checking', label: 'Check what each new version needs', verb: 'Checking requirements' },
    { key: 'backing_up', label: 'Back up the old jars', verb: 'Backing up' },
    { key: 'applying', label: 'Swap the jars in mods/', verb: 'Swapping in' },
  ],
  disable: [{ key: 'applying', label: 'Rename jar to .jar.disabled', verb: 'Turning off' }],
  enable: [{ key: 'applying', label: 'Rename .jar.disabled back to .jar', verb: 'Turning on' }],
  quarantine: [
    { key: 'backing_up', label: 'Back up the jar', verb: 'Backing up' },
    { key: 'applying', label: 'Move it to watchtower/quarantine/', verb: 'Moving' },
  ],
  undo: [
    { key: 'backing_up', label: 'Back up the current jar', verb: 'Backing up' },
    { key: 'applying', label: 'Restore the old jar from watchtower/mod-backups/', verb: 'Restoring' },
  ],
};

const count = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;

/** "Update 3 mods", "Turn off Create". The title says what and how many. */
export function mutateTitle(kind: ModMutateKind, items: ReadonlyArray<Pick<MutateItemInfo, 'label'>>): string {
  const n = items.length;
  const name = items[0]?.label ?? 'mod';
  switch (kind) {
    case 'swap':
      return `Update ${name}`;
    case 'batch':
      return `Update ${count(n, 'mod', 'mods')}`;
    case 'disable':
      return `Turn off ${name}`;
    case 'enable':
      return `Turn on ${name}`;
    case 'quarantine':
      return `Quarantine ${name}`;
    case 'undo':
      return `Undo the change to ${name}`;
  }
}

/** The label on the main button. Carries the count when more than one mod is in play. */
export function mutateActionLabel(kind: ModMutateKind, items: ReadonlyArray<Pick<MutateItemInfo, 'label'>>): string {
  return mutateTitle(kind, items);
}

/** The one summary line under the title. Says when the files change and that WatchTower never restarts the server. */
export function restartLine(liveServer: boolean): string {
  return liveServer
    ? "Files change now and load at the next restart. WatchTower won't restart the server."
    : 'Files change now and load at the next start.';
}

/** Why a disable, quarantine or undo needs a second look, in one line. Empty when there is nothing to add. */
export function kindNote(kind: ModMutateKind): string {
  switch (kind) {
    case 'swap':
    case 'batch':
      return 'Each old jar is backed up first. You can undo from Activity.';
    case 'disable':
      return 'The jar stays in mods/ as .jar.disabled, so the server skips it.';
    case 'enable':
      return 'The jar loads again at the next start.';
    case 'quarantine':
      return 'The jar moves to watchtower/quarantine/. You can restore it later.';
    case 'undo':
      return 'The current jar is backed up before the old one comes back.';
  }
}

export type MutateRowView = {
  modId: string;
  label: string;
  /** "1.2.0 → 1.3.0", or null when the change has no version pair. */
  versionPill: string | null;
  band: UpdateBand;
  bandWord: string;
  chipLabel: string;
  reasonText: string;
};

export function mutateRows(items: readonly MutateItemInfo[]): MutateRowView[] {
  return items.map((i) => {
    const band: UpdateBand = i.band ?? 'safe';
    return {
      modId: i.modId,
      label: i.label,
      versionPill: i.fromVersion && i.toVersion ? `${i.fromVersion} → ${i.toVersion}` : null,
      band,
      bandWord: bandWord(band),
      chipLabel: band === 'caution' && i.reasonLabel?.trim() === 'Update together' ? 'Update together' : bandWord(band),
      reasonText: i.reasonText?.trim() || (band === 'safe' ? '' : (i.reasonLabel ?? '')),
    };
  });
}

/** Safe rows first; every other band goes under its own heading. */
export function groupMutateRows(rows: readonly MutateRowView[]): { safe: MutateRowView[]; other: MutateRowView[] } {
  return { safe: rows.filter((r) => r.band === 'safe'), other: rows.filter((r) => r.band !== 'safe') };
}

export type BeforeYouGo = { blockers: string[]; relyOn: string[]; worldRisk: string[] };

/**
 * The "Before you go" box. Null when there is nothing to know, so the box does not show. Blockers are the
 * reasons of non-safe updates; reliedOn lists the mods that need the one being turned off or removed.
 */
export function beforeYouGo(input: {
  kind: ModMutateKind;
  items: readonly MutateItemInfo[];
  worldRiskReasons: readonly string[];
}): BeforeYouGo | null {
  const blockers =
    input.kind === 'swap' || input.kind === 'batch'
      ? input.items
          .filter((i) => i.band && i.band !== 'safe' && (i.reasonText || i.reasonLabel))
          .map((i) => `${i.label}: ${i.reasonText || i.reasonLabel}`)
      : [];
  const relyOn =
    input.kind === 'disable' || input.kind === 'quarantine'
      ? [...new Set(input.items.flatMap((i) => i.dependents ?? []).filter(Boolean))]
      : [];
  const worldRisk = [...input.worldRiskReasons];
  if (blockers.length === 0 && relyOn.length === 0 && worldRisk.length === 0) return null;
  return { blockers, relyOn, worldRisk };
}

export type StepState = 'pending' | 'active' | 'done' | 'failed';
export type StepView = { key: string; label: string; state: StepState };

/**
 * The checklist for the run. {@code lastKey} is the last step the job reported before it failed, so a failure
 * marks the step that broke, not every step.
 */
export function stepViews(
  kind: ModMutateKind,
  phase: MutatePhase,
  jobState: string | undefined,
  lastKey?: string,
): StepView[] {
  const steps = STEP_ORDER[kind];
  if (phase === 'confirm') return steps.map((s) => ({ key: s.key, label: s.label, state: 'pending' }));
  if (phase === 'done') return steps.map((s) => ({ key: s.key, label: s.label, state: 'done' }));
  if (phase === 'failed') {
    let failedIdx = steps.findIndex((s) => s.key === lastKey);
    if (failedIdx < 0) failedIdx = 0;
    return steps.map((s, i) => ({
      key: s.key,
      label: s.label,
      state: i < failedIdx ? 'done' : i === failedIdx ? 'failed' : 'pending',
    }));
  }
  const rank = jobState ? (JOB_RANK[jobState] ?? 1) : 1;
  const onlyOne = steps.length === 1;
  return steps.map((s, i) => {
    const stepRank = JOB_RANK[s.key] ?? i + 1;
    const state: StepState = onlyOne ? 'active' : rank > stepRank ? 'done' : rank === stepRank ? 'active' : 'pending';
    return { key: s.key, label: s.label, state };
  });
}

/** "Downloading 2 of 3". One mod: just the verb. Empty outside a run. */
export function progressLine(
  kind: ModMutateKind,
  phase: MutatePhase,
  job: Pick<ModMutateJob, 'state' | 'steps'> | null,
  total: number,
): string {
  if (phase !== 'running') return '';
  const verb = STEP_ORDER[kind].find((s) => s.key === job?.state)?.verb ?? STEP_ORDER[kind][0]?.verb ?? 'Working';
  if (kind !== 'batch' || total <= 1) return `${verb}…`;
  const finished = (job?.steps ?? []).filter((s) => s.state === 'done' || s.state === 'failed').length;
  return `${verb} ${Math.min(total, finished + 1)} of ${total}`;
}

export type MutateOutcome = 'updated' | 'skipped' | 'failed';
export type MutateResultRow = { modId: string; label: string; outcome: MutateOutcome; why: string };

/** The per-mod result after the run. A mod the job never reached is skipped, with the reason. */
export function resultRows(
  kind: ModMutateKind,
  items: ReadonlyArray<Pick<MutateItemInfo, 'modId' | 'label'>>,
  job: Pick<ModMutateJob, 'state' | 'error' | 'steps'> | null,
  phase: MutatePhase,
): MutateResultRow[] {
  const steps = job?.steps ?? [];
  return items.map((item) => {
    const step = steps.find((s) => s.mod_id === item.modId);
    if (step) {
      if (step.state === 'done') return { modId: item.modId, label: item.label, outcome: 'updated', why: '' };
      if (step.state === 'failed') {
        return { modId: item.modId, label: item.label, outcome: 'failed', why: step.error || 'The change did not finish.' };
      }
      return {
        modId: item.modId,
        label: item.label,
        outcome: 'skipped',
        why: 'Not run, because an earlier update failed.',
      };
    }
    if (phase === 'done') return { modId: item.modId, label: item.label, outcome: 'updated', why: '' };
    return { modId: item.modId, label: item.label, outcome: 'failed', why: job?.error || 'The change did not finish.' };
  });
}

/** A one-line count of the outcomes: "2 updated, 1 failed". */
export function resultSummary(rows: readonly MutateResultRow[]): string {
  const n = (o: MutateOutcome) => rows.filter((r) => r.outcome === o).length;
  const parts = [
    n('updated') ? `${n('updated')} updated` : '',
    n('skipped') ? `${n('skipped')} skipped` : '',
    n('failed') ? `${n('failed')} failed` : '',
  ].filter(Boolean);
  return parts.join(', ');
}

/** Can the dialog be closed right now? Never while a run is going. */
export function canDismiss(phase: MutatePhase): boolean {
  return phase !== 'running';
}

/** Cancel turns into a disabled "Running…" while the run goes. */
export function cancelLabel(phase: MutatePhase): string {
  return phase === 'running' ? 'Running…' : 'Cancel';
}

export type SuggestedAdditionView = {
  modId: string;
  displayName: string;
  jarBasename?: string;
  currentVersion?: string;
  projectId?: string;
  versionId: string;
  versionNumber: string;
  impactFingerprint?: string;
  neededBy: string[];
  buttonLabel: string;
};

export type RequirementsRefusalView = {
  title: string;
  lead: string;
  problems: string[];
  additions: SuggestedAdditionView[];
  addAllLabel: string | null;
};

/** View model when a swap or batch stops at the last-guard pre-swap check. */
export function requirementsRefusalView(
  job: Pick<ModMutateJob, 'state' | 'error_code' | 'error' | 'requirements_problems' | 'suggested_additions'> | null | undefined,
): RequirementsRefusalView | null {
  if (!job || job.state !== 'failed' || job.error_code !== 'requirements_unmet') return null;
  const problems = (job.requirements_problems ?? [])
    .map((p) => (p.message ?? '').trim())
    .filter(Boolean);
  if (problems.length === 0 && job.error) problems.push(job.error);
  return {
    title: 'Stopped before changing any jars',
    lead: 'The update plan changed. Check for updates again.',
    problems,
    additions: [],
    addAllLabel: null,
  };
}

/** Builds a new batch request adding the chosen S2 libraries so the user can retry immediately. */
export function withAddedLibraries(
  request: ModMutateRequest,
  additions: readonly SuggestedAdditionView[],
): ModMutateRequest {
  const existing = new Set(request.items.map((i) => i.modId.toLowerCase()));
  const addedItems: ModMutateItem[] = additions
    .filter((a) => !existing.has(a.modId.toLowerCase()))
    .map((a) => {
      existing.add(a.modId.toLowerCase());
      return {
        modId: a.modId,
        label: a.displayName,
        jar: a.jarBasename,
        fromVersion: a.currentVersion,
        toVersion: a.versionNumber,
        versionId: a.versionId,
        impactFingerprint: a.impactFingerprint,
        projectId: a.projectId,
        band: 'caution',
        reasonLabel: 'Required library',
        reasonText: a.neededBy.length > 0 ? `Needed by ${a.neededBy.join(', ')}.` : undefined,
      };
    });
  return {
    ...request,
    kind: 'batch',
    items: [...request.items, ...addedItems],
    needsNonSafe: true,
    allowNonSafeInitial: true,
  };
}

const HISTORY_ACTION_KIND: Record<string, ModMutateKind> = {
  update: 'swap',
  batch_update: 'batch',
  quarantine: 'quarantine',
  undo: 'undo',
};

/** Only WatchTower rows with a real job id can be reopened. Command-line undo rows have no job id, so they get no button. */
export function canViewResult(entry: ModHistoryEntry): boolean {
  if (entry.source !== 'watchtower' || !entry.jobId) return false;
  return Boolean(HISTORY_ACTION_KIND[entry.action]);
}

/** Rebuilds the popup request from a Mod history row, so a stored job can be shown again. */
export function requestFromHistoryEntry(entry: ModHistoryEntry): ModMutateRequest | null {
  const kind = HISTORY_ACTION_KIND[entry.action];
  if (!kind) return null;
  return {
    kind,
    items: entry.items.map((i) => ({
      modId: i.modId,
      label: i.displayName,
      jar: i.jar,
      ...(i.prevVersion ? { fromVersion: i.prevVersion } : {}),
      ...(i.version ? { toVersion: i.version } : {}),
    })),
  };
}

/** Only a 404 means the server forgot the job. Any other failure is a fetch problem the owner can retry. */
export function reopenFailure(err: unknown): { notKept: boolean; message: string } {
  if (err instanceof ApiError && err.status === 404) return { notKept: true, message: '' };
  return { notKept: false, message: 'Could not load the result, try again.' };
}
