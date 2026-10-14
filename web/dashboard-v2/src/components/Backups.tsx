import { Input } from '@/components/ui/input';
import { Label } from '@/components/ui/label';
import { MetaButton, MetaLink } from '@/components/ui/desk';
import { Badge } from '@/components/ui/badge';
import { useMemo, useState, useEffect, useCallback } from 'react';
import {
  type BackupArchive,
  type BackupFreshness,
  type BackupVerifyStatus,
  type Tone,
} from '../fixtures';
import { PageHeader } from './PageHero';
import { Plate } from './Plate';
import { DeskPage } from './layout/DeskPage';
import { toneColor, HashMeter } from './charts';
import { FolderBrowseModal } from './modals/FolderBrowseModal';
import {
  FolderOpen,
  RefreshCw,
  FlaskConical,
  HardDrive,
  Check,
  Search,
  Calendar as CalendarIcon,
  ChevronLeft,
  ChevronRight,
} from 'lucide-react';
import { useNav } from '../nav';
import { cn, timeAgo, asRecord, str, bool, num } from '@/lib/utils';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from '@/api/client';
import { keys, invalidate } from '@/api/query-keys';
import {
  listBackupArchives,
  buildBackupWeek,
  utcMondayOf,
  type ArchiveRow,
} from '@/features/backups/archives';
import { useCanWrite, VIEW_ONLY_TITLE } from '@/app/permissions';
import { isCleanupDisabled } from '@/features/backups/cleanup-busy';

const HEAD = 'flex h-11 shrink-0 items-center border-b border-[color:var(--wt-line)] px-4 bg-[color:var(--wt-bg3)]';
const FOOT = 'mt-auto flex h-12 shrink-0 items-center border-t border-[color:var(--wt-line)] px-4 bg-[color:var(--wt-bg3)]';
const VERIFY_MIN_MS = 900;

function freshnessTone(f: BackupFreshness): Tone {
  if (f === 'fresh') return 'ok';
  if (f === 'aging') return 'warn';
  return 'danger';
}

function freshnessWord(f: BackupFreshness) {
  if (f === 'fresh') return 'Fresh';
  if (f === 'aging') return 'Aging';
  return 'Stale';
}

function verifyTone(v: BackupVerifyStatus): Tone {
  if (v === 'verified') return 'ok';
  if (v === 'suspicious') return 'warn';
  if (v === 'broken') return 'danger';
  return 'default';
}

function verifyWord(v: BackupVerifyStatus) {
  if (v === 'verified') return 'Verified';
  if (v === 'suspicious') return 'Suspicious';
  if (v === 'broken') return 'Broken';
  return 'Unchecked';
}

function ageLabel(hours: number) {
  if (hours < 24) return `${Math.round(hours)}h`;
  const days = hours / 24;
  if (days < 10) return `${days.toFixed(1)}d`;
  return `${Math.round(days)}d`;
}

function freshnessPct(ageHours: number, staleHours: number) {
  return Math.max(0, Math.min(100, Math.round(100 - (ageHours / staleHours) * 100)));
}

function rowTone(freshness: BackupFreshness, verify: BackupVerifyStatus): Tone {
  if (verify === 'broken') return 'danger';
  if (verify === 'suspicious') return 'warn';
  if (freshness === 'stale') return 'danger';
  if (freshness === 'aging') return 'warn';
  if (verify === 'unchecked') return 'default';
  return freshnessTone(freshness);
}

function rowStatus(freshness: BackupFreshness, verify: BackupVerifyStatus) {
  if (verify === 'broken') return 'Broken';
  if (verify === 'suspicious') return 'Suspect';
  if (freshness === 'stale') return 'Stale';
  if (freshness === 'aging') return 'Aging';
  if (verify === 'unchecked') return 'Unchecked';
  return freshnessWord(freshness);
}

function resolveStaleHours(raw: unknown): number {
  const n = typeof raw === 'number' ? raw : Number(raw);
  if (!Number.isFinite(n) || n <= 0) return 24;
  return Math.max(1, Math.min(720, n));
}

function mapVerifyStatus(v: string | null, pending: boolean): BackupVerifyStatus {
  if (pending) return 'suspicious';
  if (v === 'verified') return 'verified';
  if (v === 'suspicious' || v === 'pending') return 'suspicious';
  if (v === 'broken') return 'broken';
  return 'unchecked';
}

function mapFreshness(ageHours: number | null, staleHours: number): BackupFreshness {
  if (ageHours == null || !Number.isFinite(ageHours)) return 'stale';
  const freshGate = staleHours / 4;
  if (ageHours <= freshGate) return 'fresh';
  if (ageHours <= staleHours) return 'aging';
  return 'stale';
}

function findingLabel(code: string): string {
  const c = code.trim();
  if (c === 'archive_ok') return 'Archive opens';
  if (c === 'has_level.dat') return 'World metadata present';
  if (c === 'has_region_mca') return 'Region chunks present';
  if (c === 'missing:level.dat') return 'Missing level.dat';
  if (c === 'missing:region_mca') return 'No region/*.mca files';
  if (c === 'truncated_or_unreadable') return "Can't open archive";
  if (c === 'unsupported_format') return 'not checked';
  if (c === 'missing_path') return 'Path missing';
  if (c === 'not_a_file') return 'Not a file or folder';
  return c.replace(/_/g, ' ');
}

function archiveToDesk(row: ArchiveRow, staleHours: number): BackupArchive {
  const ageHours = row.ageHours ?? 0;
  const sizeGb = row.sizeMb != null && Number.isFinite(row.sizeMb) ? row.sizeMb / 1024 : 0;
  const mtimeLabel =
    row.mtime != null
      ? timeAgo(new Date(row.mtime * 1000).toISOString())
      : ageHours > 0
        ? `${ageLabel(ageHours)} ago`
        : '—';
  return {
    id: row.id,
    file: row.file,
    path: row.path ?? '',
    sizeGb,
    ageHours,
    mtimeLabel,
    freshness: mapFreshness(row.ageHours, staleHours),
    verify: mapVerifyStatus(row.verifyStatus, false),
    findings: row.verifyFindings.map(findingLabel),
    newest: row.newest,
  };
}

function formatWeekRange(weekStartMs: number): string {
  const weekEndMs = weekStartMs + 6 * 86_400_000;
  const fmt = (ms: number) =>
    new Date(ms).toLocaleDateString(undefined, { month: 'short', day: 'numeric', timeZone: 'UTC' });
  return `${fmt(weekStartMs)} – ${fmt(weekEndMs)}`;
}

/**
 * Backups Desk — purpose-built, high-density Minecraft storage & disaster recovery desk.
 */
export function Backups() {
  const { setPage } = useNav();
  const qc = useQueryClient();
  const canWrite = useCanWrite();

  const opsQ = useQuery({
    queryKey: keys.opsCache,
    queryFn: api.opsCache,
    refetchInterval: 15_000,
    retry: false,
  });
  const settingsQ = useQuery({ queryKey: keys.settings, queryFn: api.settings, retry: false });
  const factsQ = useQuery({ queryKey: keys.facts, queryFn: api.facts, retry: false });
  const restoreStatusQ = useQuery({
    queryKey: keys.backupTestRestore,
    queryFn: api.backupsTestRestoreStatus,
    retry: false,
    refetchInterval: (q) => {
      const job = asRecord(asRecord(q.state.data).job);
      return str(job.status) === 'running' ? 1500 : false;
    },
  });

  const [query, setQuery] = useState('');
  const [selectedId, setSelectedId] = useState('');
  const [verifyingPath, setVerifyingPath] = useState<string | null>(null);
  const [verifyStep, setVerifyStep] = useState(0);
  const [showFolderBrowse, setShowFolderBrowse] = useState(false);
  const [selectedWeekIndex, setSelectedWeekIndex] = useState(0);
  const [actionError, setActionError] = useState<string | null>(null);

  const ops = asRecord(opsQ.data);
  const settings = asRecord(settingsQ.data);
  const facts = asRecord(factsQ.data);
  const optional = asRecord(facts.optional);
  const backupsLive = asRecord(ops.backups_live);
  const lastBackup = asRecord(backupsLive.last_backup);
  const inventory = asRecord(backupsLive.inventory_summary);
  const staleHours = resolveStaleHours(settings.backup_stale_hours);

  const archiveRows = useMemo(
    () => listBackupArchives(ops, optional),
    [ops, optional],
  );

  const deskArchives = useMemo(
    () => archiveRows.map((row) => archiveToDesk(row, staleHours)),
    [archiveRows, staleHours],
  );

  const scanMutation = useMutation({
    mutationFn: () => api.backupsScan(),
    onSuccess: () => {
      for (const k of invalidate.afterBackupsMutate) void qc.invalidateQueries({ queryKey: k });
    },
    onError: (e) => setActionError(e instanceof Error ? e.message : 'Could not scan backups'),
  });

  const verifyMutation = useMutation({
    mutationFn: (path: string) => api.backupsVerify(path),
    onSuccess: () => {
      for (const k of invalidate.afterBackupsMutate) void qc.invalidateQueries({ queryKey: k });
      void qc.invalidateQueries({ queryKey: keys.issuesPeek });
    },
    onError: (e) => setActionError(e instanceof Error ? e.message : 'Verify failed'),
  });

  const restoreMutation = useMutation({
    mutationFn: (path: string) => api.backupsTestRestore(path),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: keys.backupTestRestore });
    },
    onError: (e) => setActionError(e instanceof Error ? e.message : 'Test restore failed'),
  });

  const cleanupMutation = useMutation({
    mutationFn: (id?: string) => api.backupsTestRestoreCleanup(id),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: keys.backupTestRestore });
    },
    onError: (e) => setActionError(e instanceof Error ? e.message : 'Cleanup failed'),
  });

  const saveDirsMutation = useMutation({
    mutationFn: (dirs: string[]) => api.saveBackupDirs(dirs),
    onSuccess: () => {
      for (const k of invalidate.afterBackupsMutate) void qc.invalidateQueries({ queryKey: k });
    },
    onError: (e) => setActionError(e instanceof Error ? e.message : 'Could not save folder'),
  });

  useEffect(() => {
    if (!verifyingPath) {
      setVerifyStep(0);
      return;
    }
    setVerifyStep(0);
    const timers = [
      window.setTimeout(() => setVerifyStep(1), 280),
      window.setTimeout(() => setVerifyStep(2), 560),
    ];
    return () => timers.forEach((t) => window.clearTimeout(t));
  }, [verifyingPath]);

  const trackedDirs = useMemo(() => {
    const fromList = str(settings.backup_dirs)
      .split(',')
      .map((d) => d.trim())
      .filter(Boolean);
    const primary = str(settings.backup_dir).trim();
    if (primary && !fromList.includes(primary)) fromList.unshift(primary);
    return fromList.map((path, i) => ({ path, primary: i === 0 }));
  }, [settings.backup_dirs, settings.backup_dir]);

  const trackingOn =
    settings.backup_tracking_enabled === true || bool(settings.backup_tracking);

  const checklist = [
    {
      id: 'tracking',
      label: 'Local tracking enabled',
      done: trackingOn,
      hint: 'Turn on tracking so Watchtower can spot fresh archives.',
    },
    {
      id: 'dir',
      label: 'Backup directory configured',
      done: !!str(settings.backup_dir) || trackedDirs.length > 0,
      hint: 'Point Watchtower at the folder where zip archives land.',
    },
    {
      id: 'external',
      label: 'External storage configured',
      done: bool(settings.backup_external_configured),
      hint: "Mark offsite / NAS copies so freshness isn't judged on local alone.",
    },
    {
      id: 'webhook',
      label: 'Webhook notifications',
      done: bool(settings.backup_webhook_enabled),
      hint: 'Get pinged when a backup job finishes or fails.',
    },
    {
      id: 'suppress',
      label: 'Suppress local-missing warnings',
      done: bool(settings.backup_suppress_local_missing),
      hint: 'Only if backups live entirely off-box and local gaps are expected.',
    },
  ];
  const checklistDone = checklist.filter((c) => c.done).length;

  const weekStart = utcMondayOf(Date.now()) - selectedWeekIndex * 7 * 86_400_000;
  const weekDays = useMemo(
    () => buildBackupWeek(archiveRows, weekStart, Date.now()),
    [archiveRows, weekStart],
  );
  const weekRangeLabel = formatWeekRange(weekStart);

  const archives = useMemo(() => {
    const q = query.trim().toLowerCase();
    return deskArchives.filter((a) =>
      q ? a.file.toLowerCase().includes(q) || a.path.toLowerCase().includes(q) : true,
    );
  }, [deskArchives, query]);

  useEffect(() => {
    if (!archives.length) {
      setSelectedId('');
      return;
    }
    if (selectedId && archives.some((a) => a.id === selectedId)) return;
    const prefer = archives.find((a) => a.newest) ?? archives[0];
    if (prefer) setSelectedId(prefer.id);
  }, [archives, selectedId]);

  const selected = archives.find((a) => a.id === selectedId) ?? archives[0] ?? null;
  const selectedIndex = selected ? Math.max(0, archives.findIndex((a) => a.id === selected.id)) : 0;

  const selectAt = useCallback(
    (idx: number) => {
      const target = archives[idx];
      if (target) setSelectedId(target.id);
    },
    [archives],
  );

  useEffect(() => {
    const handleKeyDown = (e: KeyboardEvent) => {
      if (['input', 'textarea', 'select'].includes((e.target as HTMLElement)?.tagName?.toLowerCase()))
        return;
      if (e.key === 'j' || e.key === 'ArrowDown') {
        if (selectedIndex < archives.length - 1) {
          e.preventDefault();
          selectAt(selectedIndex + 1);
        }
      } else if (e.key === 'k' || e.key === 'ArrowUp') {
        if (selectedIndex > 0) {
          e.preventDefault();
          selectAt(selectedIndex - 1);
        }
      }
    };
    window.addEventListener('keydown', handleKeyDown);
    return () => window.removeEventListener('keydown', handleKeyDown);
  }, [selectedIndex, archives.length, selectAt]);

  const isVerifyingSelected =
    !!verifyingPath && !!selected?.path && selected.path === verifyingPath;
  const verifyStatus = selected
    ? mapVerifyStatus(
        archiveRows.find((r) => r.id === selected.id)?.verifyStatus ?? null,
        isVerifyingSelected,
      )
    : 'unchecked';
  const findings = selected?.findings ?? [];

  const largest = Math.max(...deskArchives.map((a) => a.sizeGb), 1);
  const pct = selected ? freshnessPct(selected.ageHours, staleHours) : 0;

  const lastAgeHours = lastBackup.age_hours != null ? num(lastBackup.age_hours) : null;
  const lastSizeGb =
    lastBackup.size_mb != null
      ? num(lastBackup.size_mb) / 1024
      : lastBackup.size_gb != null
        ? num(lastBackup.size_gb)
        : null;
  const lastAgeLabel =
    lastAgeHours != null
      ? `${ageLabel(lastAgeHours)} ago`
      : lastBackup.mtime
        ? timeAgo(new Date(num(lastBackup.mtime) * 1000).toISOString())
        : '—';
  const scannedAtLabel = backupsLive.scanned_at
    ? timeAgo(str(backupsLive.scanned_at))
    : '—';
  const fileCount =
    inventory.file_count != null ? num(inventory.file_count) : deskArchives.length || null;

  const restoreJob = asRecord(asRecord(restoreStatusQ.data).job);
  const restoreJobId = str(restoreJob.id);
  const restoreJobStatus = str(restoreJob.status);
  const restoreRunning = restoreJobStatus === 'running' || restoreMutation.isPending;

  const runVerify = () => {
    if (!canWrite || !selected?.path || verifyingPath) return;
    setActionError(null);
    setVerifyingPath(selected.path);
    const started = Date.now();
    verifyMutation.mutate(selected.path, {
      onSettled: () => {
        const remain = Math.max(0, VERIFY_MIN_MS - (Date.now() - started));
        window.setTimeout(() => setVerifyingPath(null), remain);
      },
    });
  };

  const runTestRestore = () => {
    if (!canWrite || !selected?.path || restoreRunning) return;
    setActionError(null);
    restoreMutation.mutate(selected.path);
  };

  if (opsQ.isError && archiveRows.length === 0) {
    return (
      <DeskPage>
        <PageHeader group="Ops" title="Backups" sub="Track freshness, archive integrity, and disaster recovery readiness." />
        <Plate className="p-8 text-center">
          <p className="m-0 font-mono text-sm text-[color:var(--wt-danger)]">Could not load backups</p>
          {opsQ.error instanceof Error ? (
            <p className="mt-2 m-0 text-xs font-mono text-[color:var(--wt-text-low)]">{opsQ.error.message}</p>
          ) : null}
        </Plate>
      </DeskPage>
    );
  }

  return (
    <DeskPage>
      <PageHeader
        group="Ops"
        title="Backups"
        sub="Track freshness, archive integrity, and disaster recovery readiness. WatchTower does not create backups."
        aside={
          <div className="flex items-center gap-3">
            <div className="text-right">
              <p className="wt-meta text-[color:var(--wt-text-low)] m-0">
                Last archive:{' '}
                <span className="font-mono font-bold text-foreground">{lastAgeLabel}</span>
                {lastSizeGb != null ? (
                  <>
                    {' '}
                    ({lastSizeGb.toFixed(1)} GB)
                  </>
                ) : null}
              </p>
              <p className="text-xs font-mono text-muted-foreground m-0 mt-0.5">
                Scanned {scannedAtLabel} · Stale after {staleHours}h
              </p>
            </div>
            <MetaButton
              type="button"
              disabled={!canWrite || scanMutation.isPending}
              title={canWrite ? undefined : VIEW_ONLY_TITLE}
              onClick={() => {
                setActionError(null);
                scanMutation.mutate();
              }}
              className="text-xs py-1 px-3 font-bold active:scale-[0.98]"
            >
              <RefreshCw
                size={11}
                className={cn('inline mr-1 text-primary', scanMutation.isPending ? 'animate-spin' : '')}
              />
              {scanMutation.isPending ? 'Scanning…' : 'Scan Folders'}
            </MetaButton>
            <MetaButton
              type="button"
              disabled={!canWrite}
              title={canWrite ? undefined : VIEW_ONLY_TITLE}
              onClick={() => setShowFolderBrowse(true)}
              className="text-xs py-1 px-3 font-bold active:scale-[0.98]"
            >
              <FolderOpen size={12} className="inline mr-1 text-primary" />
              Browse Folder
            </MetaButton>
          </div>
        }
      />

      {actionError ? (
        <p className="m-0 px-1 font-mono text-xs text-[color:var(--wt-danger)]">{actionError}</p>
      ) : null}

      <Plate className="grid gap-px overflow-hidden bg-[color:var(--wt-line)] lg:grid-cols-[minmax(18rem,0.92fr)_minmax(0,1.08fr)]">
        <div className="flex min-h-0 flex-col bg-[color:var(--wt-bg1)]">
          <div className={`${HEAD} justify-between gap-3`}>
            <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)] uppercase font-bold">
              Archives Inventory
            </p>
            <p className="m-0 font-mono text-xs font-medium tabular-nums text-[color:var(--wt-text)]">
              {archives.length}
              {fileCount != null ? (
                <span className="ml-1 text-[0.7rem] text-[color:var(--wt-text-low)]">/ {fileCount}</span>
              ) : null}
            </p>
          </div>

          <div className="border-b border-[color:var(--wt-line)] px-4 py-3 bg-[color:var(--wt-bg0)] relative">
            <Search size={14} className="absolute left-6 top-1/2 -translate-y-1/2 text-muted-foreground" />
            <Label className="sr-only" htmlFor="bu-search">
              Search archives
            </Label>
            <Input
              id="bu-search"
              type="search"
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder="Filter by filename or disk path..."
              className="h-9 font-mono text-xs bg-[color:var(--wt-bg1)] border-[color:var(--wt-line)] pl-9"
            />
          </div>

          <ul
            className="m-0 flex list-none flex-col gap-px bg-[color:var(--wt-line)] p-0"
            role="listbox"
            aria-label="Backup archives"
          >
            {archives.length === 0 ? (
              <li className="bg-[color:var(--wt-bg1)] px-4 py-8 text-center text-xs font-mono text-[color:var(--wt-text-low)]">
                No matching archives
              </li>
            ) : (
              archives.map((a, i) => {
                const on = a.id === selected?.id;
                const pending = !!verifyingPath && a.path === verifyingPath;
                const row = archiveRows.find((r) => r.id === a.id);
                const v = mapVerifyStatus(row?.verifyStatus ?? null, pending);
                const ink = toneColor(rowTone(a.freshness, v));

                return (
                  <li key={a.id}>
                    <button
                      type="button"
                      role="option"
                      aria-selected={on}
                      onClick={() => setSelectedId(a.id)}
                      className={cn(
                        'grid w-full cursor-pointer grid-cols-[2rem_minmax(0,1fr)_auto] items-baseline gap-x-3 px-4 py-3 text-left transition-colors duration-150',
                        on
                          ? 'bg-[color:var(--wt-bg0)] shadow-inner'
                          : 'bg-[color:var(--wt-bg1)] hover:bg-[color:var(--wt-bg0)]',
                      )}
                    >
                      <span className="font-mono text-xs tabular-nums text-[color:var(--wt-text-low)]">
                        {String(i + 1).padStart(2, '0')}
                      </span>
                      <span className="min-w-0 space-y-1">
                        <span
                          className={cn(
                            'block truncate font-mono text-xs font-bold',
                            on ? 'text-primary' : 'text-[color:var(--wt-text)]',
                          )}
                        >
                          {a.file}
                        </span>
                        <span className="flex flex-wrap items-center gap-x-2 gap-y-0.5">
                          <span className="wt-meta text-xs text-[color:var(--wt-text-low)]">
                            {ageLabel(a.ageHours)} ago
                          </span>
                          {a.newest ? (
                            <span className="wt-meta text-xs font-bold text-[color:var(--wt-accent)]">★ Newest</span>
                          ) : null}
                          <span className="wt-meta text-xs font-bold" style={{ color: ink }}>
                            {rowStatus(a.freshness, v)}
                          </span>
                        </span>
                      </span>
                      <span className="shrink-0 self-center font-mono text-xs tabular-nums text-[color:var(--wt-text-mid)] font-semibold">
                        {a.sizeGb.toFixed(1)}
                        <span className="ml-0.5 text-[0.68rem] text-[color:var(--wt-text-low)]">GB</span>
                      </span>
                    </button>
                  </li>
                );
              })
            )}
          </ul>
        </div>

        {selected ? (
          <ArchiveDetail
            archive={selected}
            verifyStatus={verifyStatus}
            findings={findings}
            pct={pct}
            largest={largest}
            staleHours={staleHours}
            verifyBusy={isVerifyingSelected}
            verifyStep={verifyStep}
            onVerify={runVerify}
            canWrite={canWrite}
            restoreRunning={restoreRunning}
            restoreJobStatus={restoreJobStatus}
            restoreJobProgress={restoreJob.progress_pct != null ? num(restoreJob.progress_pct) : null}
            restoreJobId={restoreJobId}
            onRunTestRestore={runTestRestore}
            onCleanupRestore={() => {
              if (restoreJobId) cleanupMutation.mutate(restoreJobId);
            }}
            cleanupPending={cleanupMutation.isPending}
          />
        ) : (
          <div className="flex min-h-[20rem] items-center justify-center bg-[color:var(--wt-bg1)] p-8">
            <p className="m-0 font-mono text-xs text-[color:var(--wt-text-low)]">Select an archive to inspect</p>
          </div>
        )}
      </Plate>

      <Plate className="grid gap-px overflow-hidden bg-[color:var(--wt-line)] lg:grid-cols-2">
        <div className="flex flex-col bg-[color:var(--wt-bg1)]">
          <div className={`${HEAD} justify-between gap-3`}>
            <div className="flex items-center gap-2">
              <HardDrive size={14} className="text-primary" />
              <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)] uppercase font-bold">
                Tracked Storage & Disk Runway
              </p>
            </div>
            <p className="m-0 font-mono text-xs tabular-nums text-[color:var(--wt-text)]">
              {trackedDirs.length} target {trackedDirs.length === 1 ? 'directory' : 'directories'}
            </p>
          </div>

          <div className="border-b border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)] p-4">
            <dl className="m-0 grid grid-cols-2 gap-3">
              <div>
                <dt className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)]">Disk runway estimate</dt>
                <dd className="mt-1 m-0 font-mono text-xs font-bold text-[color:var(--wt-text-low)]">—</dd>
              </div>
              <div>
                <dt className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)]">Last scan pass</dt>
                <dd className="mt-1 m-0 font-mono text-xs text-[color:var(--wt-text)]">{scannedAtLabel}</dd>
                <span className="text-xs font-mono text-muted-foreground block mt-0.5">Poller active (15s cadence)</span>
              </div>
            </dl>
          </div>

          <ul className="m-0 flex list-none flex-col gap-px bg-[color:var(--wt-line)] p-0">
            {trackedDirs.length === 0 ? (
              <li className="bg-[color:var(--wt-bg1)] px-4 py-6 text-center text-xs font-mono text-[color:var(--wt-text-low)]">
                No backup directories configured
              </li>
            ) : (
              trackedDirs.map((p, i) => (
                <li
                  key={p.path}
                  className="grid grid-cols-[2rem_minmax(0,1fr)_auto] items-baseline gap-x-2 bg-[color:var(--wt-bg1)] px-4 py-3"
                >
                  <span className="font-mono text-xs tabular-nums text-[color:var(--wt-text-low)]">
                    {String(i + 1).padStart(2, '0')}
                  </span>
                  <p className="m-0 truncate font-mono text-xs text-[color:var(--wt-text)] select-all">{p.path}</p>
                  <Badge
                    variant="outline"
                    className={cn(
                      'text-xs uppercase font-bold px-1.5 py-0.5',
                      p.primary
                        ? 'border-primary/40 text-primary bg-primary/10'
                        : 'border-[color:var(--wt-line)] text-muted-foreground',
                    )}
                  >
                    {p.primary ? 'Primary' : 'Tracked'}
                  </Badge>
                </li>
              ))
            )}
          </ul>

          <div className={FOOT}>
            <MetaButton
              type="button"
              disabled={!canWrite}
              title={canWrite ? undefined : VIEW_ONLY_TITLE}
              onClick={() => setShowFolderBrowse(true)}
              className="text-xs py-1.5 px-3 active:scale-[0.98]"
            >
              <FolderOpen size={12} className="inline mr-1 text-primary" />
              Browse & Add Directory
            </MetaButton>
          </div>
        </div>

        <div className="flex flex-col bg-[color:var(--wt-bg1)]">
          <div className={`${HEAD} justify-between gap-3`}>
            <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)] uppercase font-bold">
              Disaster Recovery Checklist
            </p>
            <p className="m-0 font-mono text-xs tabular-nums text-[color:var(--wt-text)]">
              {checklistDone} / {checklist.length} complete
            </p>
          </div>

          <ul className="m-0 flex list-none flex-col gap-px bg-[color:var(--wt-line)] p-0">
            {checklist.map((c) => (
              <li
                key={c.id}
                className="grid grid-cols-[1.75rem_minmax(0,1fr)] items-start gap-3 bg-[color:var(--wt-bg1)] px-4 py-3"
              >
                <span
                  className={cn(
                    'mt-0.5 flex h-4 w-4 shrink-0 items-center justify-center font-mono text-xs font-bold border',
                    c.done
                      ? 'text-emerald-400 border-emerald-500/40 bg-emerald-500/10'
                      : 'text-muted-foreground border-[color:var(--wt-line)] bg-[color:var(--wt-bg0)]',
                  )}
                >
                  {c.done ? <Check size={11} /> : '·'}
                </span>
                <div>
                  <p className="m-0 font-sans text-xs font-bold text-[color:var(--wt-text)]">{c.label}</p>
                  <p className="mt-0.5 m-0 font-sans text-xs leading-relaxed text-[color:var(--wt-text-low)]">
                    {c.hint}
                  </p>
                </div>
              </li>
            ))}
          </ul>

          <div className={FOOT}>
            <MetaLink type="button" onClick={() => setPage('settings' as never)} className="text-xs font-bold cursor-pointer">
              Open backup settings →
            </MetaLink>
          </div>
        </div>
      </Plate>

      <Plate className="overflow-hidden bg-[color:var(--wt-bg1)]">
        <div className="flex flex-col sm:flex-row sm:items-center justify-between gap-2.5 border-b border-[color:var(--wt-line)] px-4 py-3 bg-[color:var(--wt-bg3)]">
          <div className="flex items-center gap-2">
            <CalendarIcon size={14} className="text-primary shrink-0" />
            <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)] uppercase font-bold tracking-wider">
              Backup Schedule · Week View
            </p>
          </div>

          <div className="flex flex-wrap items-center gap-3 font-mono text-xs">
            <div className="flex items-center gap-2.5 text-[0.7rem] text-muted-foreground">
              <span className="flex items-center gap-1">
                <span className="h-2 w-2 bg-emerald-400 inline-block" /> Verified
              </span>
              <span className="flex items-center gap-1">
                <span className="h-2 w-2 bg-amber-400 inline-block" /> Suspect
              </span>
              <span className="flex items-center gap-1">
                <span className="h-2 w-2 bg-rose-400 inline-block" /> Broken
              </span>
              <span className="flex items-center gap-1">
                <span className="h-2 w-2 bg-zinc-600 inline-block" /> Missed
              </span>
            </div>

            <div className="flex items-center gap-1 bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)] px-1.5 py-0.5">
              <button
                type="button"
                onClick={() => setSelectedWeekIndex((i) => i + 1)}
                className="p-0.5 text-muted-foreground hover:text-foreground cursor-pointer transition-colors"
                title="Previous week"
              >
                <ChevronLeft size={15} />
              </button>
              <span className="font-bold px-1.5 text-foreground text-xs whitespace-nowrap">
                {weekRangeLabel}
                {selectedWeekIndex === 0 ? ' (Current)' : ''}
              </span>
              <button
                type="button"
                disabled={selectedWeekIndex <= 0}
                onClick={() => setSelectedWeekIndex((i) => Math.max(0, i - 1))}
                className={cn(
                  'p-0.5 text-muted-foreground hover:text-foreground cursor-pointer transition-colors',
                  selectedWeekIndex <= 0 ? 'opacity-30 cursor-not-allowed' : '',
                )}
                title="Next week"
              >
                <ChevronRight size={15} />
              </button>
            </div>
          </div>
        </div>

        <div className="overflow-x-auto">
          <div className="grid grid-cols-7 min-w-[56rem] gap-px bg-[color:var(--wt-line)] p-0">
            {weekDays.map((day) => {
              const hasSnapshots = day.snapshots.length > 0;
              const hasBroken = day.snapshots.some((s) => s.status === 'broken');
              const hasSuspect = day.snapshots.some((s) => s.status === 'suspicious');

              return (
                <div
                  key={day.dayName}
                  className={cn(
                    'p-3 flex flex-col justify-between space-y-2.5 min-h-[14rem] transition-colors',
                    day.isToday
                      ? 'bg-[color:var(--wt-bg0)] ring-1 ring-inset ring-primary'
                      : 'bg-[color:var(--wt-bg0)]',
                  )}
                >
                  <div className="border-b border-[color:var(--wt-line)] pb-2 space-y-1">
                    <div className="flex items-center justify-between">
                      <span
                        className={cn(
                          'text-xs font-mono font-bold uppercase tracking-wider',
                          day.isToday ? 'text-primary font-black' : 'text-muted-foreground',
                        )}
                      >
                        {day.dayName}
                      </span>
                      {hasBroken ? (
                        <span className="h-2 w-2 bg-rose-400" title="Corrupted snapshot found" />
                      ) : null}
                      {!hasBroken && hasSuspect ? (
                        <span className="h-2 w-2 bg-amber-400" title="Suspicious snapshot found" />
                      ) : null}
                    </div>
                    <div className="flex items-baseline justify-between">
                      <span
                        className={cn(
                          'text-sm font-bold font-mono',
                          day.isToday ? 'text-primary' : 'text-foreground',
                        )}
                      >
                        {day.dateLabel}
                        {day.isToday ? (
                          <span className="ml-1 text-[0.62rem] uppercase font-mono text-primary font-bold">
                            (Today)
                          </span>
                        ) : null}
                      </span>
                      {day.totalSizeGb ? (
                        <span className="text-[0.68rem] font-mono text-muted-foreground tabular-nums font-semibold">
                          ~{day.totalSizeGb.toFixed(0)} GB
                        </span>
                      ) : null}
                    </div>
                  </div>

                  <div className="space-y-1.5 flex-1">
                    {hasSnapshots ? (
                      day.snapshots.map((snap, sIdx) => {
                        const isSelected = snap.archiveId && snap.archiveId === selected?.id;

                        return (
                          <button
                            key={sIdx}
                            type="button"
                            disabled={!snap.archiveId}
                            onClick={() => {
                              if (snap.archiveId) {
                                setSelectedId(snap.archiveId);
                                window.scrollTo({ top: 0, behavior: 'smooth' });
                              }
                            }}
                            className={cn(
                              'w-full p-2 text-left text-xs font-mono transition-all border block',
                              snap.archiveId
                                ? 'cursor-pointer hover:bg-[color:var(--wt-bg2)] active:scale-[0.98]'
                                : 'opacity-40 cursor-default bg-[color:var(--wt-bg1)]/60 border-dashed border-[color:var(--wt-line)]',
                              isSelected
                                ? 'bg-primary/15 border-primary text-primary font-bold shadow-sm'
                                : 'bg-[color:var(--wt-bg1)] border-[color:var(--wt-line)] text-foreground',
                            )}
                            title={`${snap.time} · ${snap.sizeGb} (${snap.statusLabel})`}
                          >
                            <div className="flex items-center justify-between">
                              <span className="font-bold flex items-center gap-1.5">
                                <span
                                  className={cn(
                                    'h-1.5 w-1.5 shrink-0',
                                    snap.status === 'verified'
                                      ? 'bg-emerald-400'
                                      : snap.status === 'suspicious'
                                        ? 'bg-amber-400'
                                        : snap.status === 'broken'
                                          ? 'bg-rose-400'
                                          : 'bg-zinc-600',
                                  )}
                                />
                                {snap.time}
                              </span>
                              <span className="text-muted-foreground font-semibold tabular-nums text-[0.72rem]">
                                {snap.sizeGb}
                              </span>
                            </div>
                            <div className="mt-1 flex items-center justify-between text-[0.68rem]">
                              <span
                                className={cn(
                                  'font-semibold truncate',
                                  snap.status === 'verified'
                                    ? 'text-emerald-400'
                                    : snap.status === 'suspicious'
                                      ? 'text-amber-400'
                                      : snap.status === 'broken'
                                        ? 'text-rose-400 font-bold'
                                        : 'text-zinc-500',
                                )}
                              >
                                {snap.statusLabel}
                              </span>
                            </div>
                          </button>
                        );
                      })
                    ) : day.isFuture ? (
                      <div className="h-full flex flex-col items-center justify-center p-3 text-center text-xs font-mono text-muted-foreground opacity-40 border border-dashed border-[color:var(--wt-line)]">
                        <span>Upcoming</span>
                      </div>
                    ) : (
                      <div className="h-full flex items-center justify-center p-3 text-center text-xs font-mono text-muted-foreground opacity-40">
                        No snapshots
                      </div>
                    )}
                  </div>
                </div>
              );
            })}
          </div>
        </div>
      </Plate>

      <FolderBrowseModal
        open={showFolderBrowse}
        onOpenChange={setShowFolderBrowse}
        onSelectPath={(path) => {
          if (!canWrite) return;
          setActionError(null);
          saveDirsMutation.mutate([path]);
        }}
      />
    </DeskPage>
  );
}

function ArchiveDetail({
  archive,
  verifyStatus,
  findings,
  pct,
  largest,
  staleHours,
  verifyBusy,
  verifyStep,
  onVerify,
  canWrite,
  restoreRunning,
  restoreJobStatus,
  restoreJobProgress,
  restoreJobId,
  onRunTestRestore,
  onCleanupRestore,
  cleanupPending,
}: {
  archive: BackupArchive;
  verifyStatus: BackupVerifyStatus;
  findings: string[];
  pct: number;
  largest: number;
  staleHours: number;
  verifyBusy: boolean;
  verifyStep: number;
  onVerify: () => void;
  canWrite: boolean;
  restoreRunning: boolean;
  restoreJobStatus: string;
  restoreJobProgress: number | null;
  restoreJobId: string;
  onRunTestRestore: () => void;
  onCleanupRestore: () => void;
  cleanupPending: boolean;
}) {
  const sizeShare = Math.round((archive.sizeGb / largest) * 100);
  const fTone = freshnessTone(archive.freshness);
  const vTone = verifyTone(verifyStatus);

  return (
    <div className="flex min-h-0 flex-col bg-[color:var(--wt-bg1)]">
      <div className={`${HEAD} justify-between gap-3`}>
        <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)] uppercase font-bold">
          Archive Forensics & Inspection
        </p>
        <div className="flex items-center gap-2 font-mono text-xs">
          {archive.newest ? (
            <Badge variant="outline" className="text-xs font-bold border-primary/40 text-primary bg-primary/10">
              ★ Newest
            </Badge>
          ) : null}
          <Badge
            variant="outline"
            className={cn(
              'text-xs uppercase font-bold px-2 py-0.5',
              archive.freshness === 'fresh'
                ? 'border-emerald-500/40 bg-emerald-500/10 text-emerald-400'
                : archive.freshness === 'aging'
                  ? 'border-amber-500/40 bg-amber-500/10 text-amber-400'
                  : 'border-rose-500/40 bg-rose-500/10 text-rose-400',
            )}
          >
            {freshnessWord(archive.freshness)}
          </Badge>
          <Badge
            variant="outline"
            className={cn(
              'text-xs uppercase font-bold px-2 py-0.5',
              verifyStatus === 'verified'
                ? 'border-emerald-500/40 bg-emerald-500/10 text-emerald-400'
                : verifyStatus === 'broken'
                  ? 'border-rose-500/40 bg-rose-500/10 text-rose-400'
                  : verifyStatus === 'suspicious'
                    ? 'border-amber-500/40 bg-amber-500/10 text-amber-400'
                    : 'border-[color:var(--wt-line)] text-muted-foreground',
            )}
          >
            {verifyWord(verifyStatus)}
          </Badge>
        </div>
      </div>

      <div className="border-b border-[color:var(--wt-line)] px-5 py-4 bg-[color:var(--wt-bg0)] space-y-1.5">
        <p className="m-0 break-all font-mono text-sm font-bold leading-snug text-[color:var(--wt-text)]">
          {archive.file}
        </p>
        <p className="m-0 break-all font-mono text-xs text-[color:var(--wt-text-low)] select-all">{archive.path}</p>
        <p className="m-0 wt-meta text-xs text-[color:var(--wt-text-mid)] pt-1">
          {archive.mtimeLabel}
          <span className="mx-2 text-[color:var(--wt-line)]">/</span>
          {ageLabel(archive.ageHours)} ago
          <span className="mx-2 text-[color:var(--wt-line)]">/</span>
          <span className="font-bold text-[color:var(--wt-text)]">{archive.sizeGb.toFixed(1)} GB</span>
        </p>
      </div>

      <div className="grid grid-cols-2 gap-px border-b border-[color:var(--wt-line)] bg-[color:var(--wt-line)]">
        <div className="bg-[color:var(--wt-bg0)] px-5 py-4">
          <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)]">Freshness</p>
          <p
            className="mt-1.5 m-0 wt-display text-[clamp(2rem,4vw,2.75rem)] leading-none tabular-nums"
            style={{ color: toneColor(fTone) }}
          >
            {pct}
            <span className="ml-0.5 text-sm text-[color:var(--wt-text-low)]">%</span>
          </p>
          <HashMeter value={pct} ink={toneColor(fTone)} className="mt-2.5" trackClassName="h-1.5" />
          <p className="mt-1.5 m-0 font-mono text-xs text-[color:var(--wt-text-low)]">Window {staleHours}h</p>
        </div>

        <div className="bg-[color:var(--wt-bg1)] px-5 py-4">
          <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)]">Size share</p>
          <p className="mt-1.5 m-0 wt-display text-[clamp(2rem,4vw,2.75rem)] leading-none tabular-nums text-[color:var(--wt-accent)]">
            {sizeShare}
            <span className="ml-0.5 text-sm text-[color:var(--wt-text-low)]">%</span>
          </p>
          <HashMeter value={sizeShare} className="mt-2.5" trackClassName="h-1.5" />
          <p className="mt-1.5 m-0 font-mono text-xs text-[color:var(--wt-text-low)]">
            Vs largest tracked ({largest.toFixed(1)} GB)
          </p>
        </div>
      </div>

      <dl className="m-0 grid grid-cols-2 sm:grid-cols-4 gap-px border-b border-[color:var(--wt-line)] bg-[color:var(--wt-line)] font-mono">
        {(
          [
            { label: 'Size', value: `${archive.sizeGb.toFixed(1)} GB`, ink: 'var(--wt-text)' },
            { label: 'Age', value: `${ageLabel(archive.ageHours)} ago`, ink: 'var(--wt-text)' },
            { label: 'Status', value: freshnessWord(archive.freshness), ink: toneColor(fTone) },
            { label: 'Integrity', value: verifyWord(verifyStatus), ink: toneColor(vTone) },
          ] as const
        ).map((cell) => (
          <div key={cell.label} className="bg-[color:var(--wt-bg1)] px-4 py-2.5">
            <dt className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)]">{cell.label}</dt>
            <dd className="mt-0.5 m-0 text-xs font-bold truncate" style={{ color: cell.ink }}>
              {cell.value}
            </dd>
          </div>
        ))}
      </dl>

      <div className="flex flex-1 flex-col px-5 py-4 space-y-3">
        <div className="flex items-center justify-between">
          <p className="wt-meta m-0 text-xs text-[color:var(--wt-text-low)] uppercase font-bold">
            Minecraft World Integrity Checks
          </p>
          {verifyBusy ? (
            <span className="font-mono text-xs text-primary font-bold flex items-center gap-1">
              <RefreshCw size={12} className="animate-spin" />
              Stage {verifyStep} of 3…
            </span>
          ) : null}
        </div>

        {findings.length === 0 ? (
          <p className="m-0 text-xs font-mono text-[color:var(--wt-text-low)]">
            No light-verify results yet. Run Verify now.
          </p>
        ) : (
          <ul className="m-0 flex list-none flex-col gap-2 p-0">
            {findings.map((f) => {
              const bad = /can.?t|missing|unreadable|no region|truncated/i.test(f) || verifyStatus === 'broken';
              const warn = verifyStatus === 'suspicious' && !bad;

              return (
                <li
                  key={f}
                  className="flex items-start gap-2.5 px-3.5 py-2.5 text-xs font-mono text-[color:var(--wt-text)] bg-[color:var(--wt-bg0)] border border-[color:var(--wt-line)]"
                >
                  <span
                    className="shrink-0 font-mono text-xs font-bold mt-0.5"
                    style={{
                      color: bad ? 'var(--wt-danger)' : warn ? 'var(--wt-warn)' : 'var(--wt-ok)',
                    }}
                  >
                    {bad ? '[✕]' : warn ? '[⚠]' : '[✓]'}
                  </span>
                  <span className="flex-1 leading-relaxed">{f}</span>
                </li>
              );
            })}
          </ul>
        )}

        {restoreJobStatus ? (
          <div className="mt-3 p-3 bg-zinc-950 border border-[color:var(--wt-line)] text-zinc-300 font-mono text-xs leading-relaxed space-y-1">
            <div className="text-zinc-500 border-b border-zinc-800 pb-1.5 flex justify-between">
              <span>TEST RESTORE (ALPHA)</span>
              <span className="font-bold">
                {restoreJobStatus.toUpperCase()}
                {restoreJobProgress != null ? ` ${restoreJobProgress}%` : ''}
              </span>
            </div>
            {restoreRunning ? (
              <p className="m-0 text-zinc-400">Running sandbox restore for {archive.file}…</p>
            ) : restoreJobStatus === 'ok' ? (
              <p className="m-0 text-emerald-400">Sandbox restore completed.</p>
            ) : restoreJobStatus === 'error' ? (
              <p className="m-0 text-rose-400">Sandbox restore failed.</p>
            ) : null}
          </div>
        ) : null}
      </div>

      <div className="mt-auto flex h-12 shrink-0 items-center justify-between border-t border-[color:var(--wt-line)] px-5 bg-[color:var(--wt-bg0)]">
        <MetaLink
          type="button"
          onClick={onVerify}
          disabled={!canWrite || verifyBusy || !archive.path}
          title={canWrite ? undefined : VIEW_ONLY_TITLE}
          className="text-xs font-bold cursor-pointer disabled:opacity-40"
        >
          {verifyBusy ? 'Checking archive…' : 'Verify now →'}
        </MetaLink>

        <div className="flex items-center gap-2">
          {restoreJobId ? (
            <MetaButton
              type="button"
              disabled={isCleanupDisabled({ canWrite, cleanupPending, jobStatus: restoreJobStatus })}
              title={canWrite ? undefined : VIEW_ONLY_TITLE}
              onClick={onCleanupRestore}
              className="text-xs py-1.5 px-3 active:scale-[0.98]"
            >
              {cleanupPending ? 'Cleaning…' : 'Cleanup'}
            </MetaButton>
          ) : null}
          <MetaButton
            type="button"
            onClick={onRunTestRestore}
            disabled={!canWrite || restoreRunning || !archive.path || verifyBusy}
            title={canWrite ? undefined : VIEW_ONLY_TITLE}
            className="text-xs py-1.5 px-3 active:scale-[0.98]"
          >
            <FlaskConical size={12} className="inline mr-1 text-sky-400" />
            {restoreRunning ? 'Running test…' : 'Test restore (Alpha)'}
          </MetaButton>
        </div>
      </div>
    </div>
  );
}
