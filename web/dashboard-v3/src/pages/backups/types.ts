/**
 * Hand types for the Backups page. The wire shapes cover ops-cache backups_live and backups-test-restore-status;
 * these add the optional fields Java sends that the shapes do not list. Each is cited where it is read in view.ts.
 */

export type VerifyWord = 'verified' | 'suspicious' | 'broken' | 'pending' | 'none';

/** One backup row after normalising the stored row (file, mtime, size_mb) and the collector row (filename, time, size_gb). */
export type BackupRow = {
  path: string;
  file: string;
  /** Seconds since 1970, or null when neither mtime nor time is readable. */
  mtime: number | null;
  /** Size of the archive itself in bytes, or null. */
  sizeBytes: number | null;
  ageHours: number | null;
  verify: VerifyWord;
  findings: string[];
  checkedAt: string | null;
  /** First-sight count of files inside, kept on the row once a check has counted them. */
  fileCount: number | null;
  unpackedBytes: number | null;
};

export type RestoreJob = {
  id?: string;
  status?: string;
  progress_pct?: number;
  error?: string;
  /** BackupTestRestore.newJob writes it; the wire shape does not list it. */
  path?: string;
  /** ISO time the job ended (BackupRoutes writes finished_at). */
  finished_at?: string;
  /** Light check of the unpacked tree: status plus findings such as has_level.dat and has_region_mca. */
  verify?: { status?: string; findings?: string[] };
};

export type DayState = 'made' | 'late' | 'cant_open' | 'none';

/** Colour of the status word on a week card. The word itself always says the same thing. */
export type DayTone = 'ink' | 'mute' | 'warn' | 'red';

export type WeekDay = {
  key: string;
  head: string;
  /** True for today's card in the current week (the board adds ", today" to the head). */
  today: boolean;
  tone: DayTone;
  state: DayState;
  path: string | null;
  time: string;
  size: string;
  delta: string;
  word: string;
};

export type BackupStatus = 'healthy' | 'late' | 'cant_open' | 'none';

export type FsRoot = { path: string; label?: string; archive_count?: number };
export type FsEntry = { name: string; path: string; kind?: string; archive?: boolean; archive_count?: number };
export type FsListing = {
  path: string;
  /** Absolute paths from the browse root down to this folder (FsBrowseService.java:149-164). */
  breadcrumbs?: string[];
  entries?: FsEntry[];
  archive_count?: number;
  truncated?: boolean;
};

export type StatTile = { label: string; value: string; unit?: string; /** A fact the server has no number for. Drawn quieter. */ muted?: boolean };
