import { asArray, asRecord, num, str } from '@/lib/utils';

export type ArchiveRow = {
  id: string;
  file: string;
  sizeMb: number | null;
  ageHours: number | null;
  mtime: number | null;
  path: string | null;
  newest: boolean;
  verifyStatus: string | null;
  verifyFindings: string[];
};

export function normalizeArchive(raw: unknown, newestFile: string | null): ArchiveRow | null {
  const f = asRecord(raw);
  const file = str(f.file || f.filename).trim();
  if (!file) return null;

  let sizeMb: number | null = f.size_mb != null ? num(f.size_mb) : null;
  if (sizeMb == null && f.size_gb != null) sizeMb = num(f.size_gb) * 1024;

  let ageHours: number | null = f.age_hours != null ? num(f.age_hours) : null;
  if (ageHours == null && f.age_days != null) ageHours = num(f.age_days) * 24;

  let mtime: number | null = f.mtime != null ? num(f.mtime) : null;
  if (mtime == null && f.time) {
    const ms = Date.parse(str(f.time));
    if (!Number.isNaN(ms)) mtime = ms / 1000;
  }
  if (ageHours == null && mtime != null) {
    ageHours = (Date.now() / 1000 - mtime) / 3600;
  }

  const path = str(f.path).trim() || null;
  const verify = asRecord(f.verify);
  const verifyStatus = str(verify.status).trim() || null;
  const verifyFindings = asArray(verify.findings).map((x) => String(x));
  return {
    id: path ? `${path}::${file}` : file,
    file,
    sizeMb,
    ageHours,
    mtime,
    path,
    newest: !!newestFile && file === newestFile,
    verifyStatus,
    verifyFindings,
  };
}

export function listBackupArchives(
  ops: Record<string, unknown>,
  factsOptional: Record<string, unknown>,
): ArchiveRow[] {
  const backupsLive = asRecord(ops.backups_live);
  const lastBackup = asRecord(backupsLive.last_backup);
  const newestFile = str(lastBackup.file || lastBackup.filename).trim() || null;
  const liveList = asArray(backupsLive.inventory);
  const liveSummaryList = Array.isArray(backupsLive.inventory_summary)
    ? (backupsLive.inventory_summary as unknown[])
    : [];
  const factsList = asArray(factsOptional.backup_inventory).length
    ? asArray(factsOptional.backup_inventory)
    : asArray(factsOptional.backups);
  const raw = liveList.length ? liveList : liveSummaryList.length ? liveSummaryList : factsList;
  const rows = raw
    .map((row) => normalizeArchive(row, newestFile))
    .filter((row): row is ArchiveRow => !!row);
  if (newestFile && !rows.some((r) => r.file === newestFile)) {
    const extra = normalizeArchive(
      {
        file: newestFile,
        size_mb: lastBackup.size_mb,
        age_hours: lastBackup.age_hours,
        mtime: lastBackup.mtime,
        path: lastBackup.path || lastBackup.dir,
      },
      newestFile,
    );
    if (extra) rows.unshift(extra);
  }
  return rows;
}

export type BackupWeekSnapshot = {
  time: string;
  sizeGb: string;
  status: 'verified' | 'suspicious' | 'broken' | 'missed';
  statusLabel: string;
  archiveId?: string;
};

export type BackupWeekDay = {
  dayName: string;
  dateLabel: string;
  isToday: boolean;
  isFuture: boolean;
  totalSizeGb?: number;
  snapshots: BackupWeekSnapshot[];
};

const DAY_NAMES = ['Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday', 'Sunday'];

function verifyToStatus(v: string | null): BackupWeekSnapshot['status'] {
  if (v === 'verified') return 'verified';
  if (v === 'suspicious' || v === 'pending') return 'suspicious';
  if (v === 'broken') return 'broken';
  return 'missed';
}

export function buildBackupWeek(
  archives: ArchiveRow[],
  weekStartMs: number,
  nowMs: number,
): BackupWeekDay[] {
  const days: BackupWeekDay[] = [];
  for (let i = 0; i < 7; i++) {
    const start = weekStartMs + i * 86_400_000;
    const end = start + 86_400_000;
    const date = new Date(start);
    const isToday = nowMs >= start && nowMs < end;
    const isFuture = start > nowMs;
    const hits = archives.filter((a) => {
      if (a.mtime == null) return false;
      const ms = a.mtime * 1000;
      return ms >= start && ms < end;
    });
    const snapshots: BackupWeekSnapshot[] = hits.map((a) => {
      const ms = (a.mtime ?? 0) * 1000;
      const d = new Date(ms);
      const hh = String(d.getUTCHours()).padStart(2, '0');
      const mm = String(d.getUTCMinutes()).padStart(2, '0');
      const status = verifyToStatus(a.verifyStatus);
      const sizeGb =
        a.sizeMb != null && Number.isFinite(a.sizeMb) ? `${(a.sizeMb / 1024).toFixed(1)} GB` : '—';
      return {
        time: `${hh}:${mm}`,
        sizeGb,
        status,
        statusLabel: status === 'missed' ? 'Unchecked' : status[0].toUpperCase() + status.slice(1),
        archiveId: a.id,
      };
    });
    const totalMb = hits.reduce((s, a) => s + (a.sizeMb ?? 0), 0);
    days.push({
      dayName: DAY_NAMES[i]!,
      dateLabel: date.toLocaleDateString(undefined, { month: 'short', day: 'numeric', timeZone: 'UTC' }),
      isToday,
      isFuture,
      totalSizeGb: hits.length ? totalMb / 1024 : undefined,
      snapshots,
    });
  }
  return days;
}

/** Monday 00:00 UTC of the week containing `nowMs`. */
export function utcMondayOf(nowMs: number): number {
  const d = new Date(nowMs);
  const day = d.getUTCDay(); // 0 Sun
  const offset = day === 0 ? 6 : day - 1;
  return Date.UTC(d.getUTCFullYear(), d.getUTCMonth(), d.getUTCDate() - offset);
}
