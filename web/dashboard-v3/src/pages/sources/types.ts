/** Shapes the Sources view-model hands to the page. The server shapes come from wire.gen.ts. */

export type RowState = 'on_time' | 'late' | 'idle' | 'ready';

export type SourceRow = {
  id: string;
  name: string;
  reads: string;
  howOften: string;
  /** A clock or date, or "Not yet". */
  lastRan: string;
  /** "in 34 s", "overdue", "on change", or null when WatchTower cannot work it out. */
  next: string | null;
  state: RowState;
  stateLabel: string;
  /** Only on a late row: how late and why. */
  lateNote?: string;
  /** Words for the How this is collected card. */
  info: JobInfo;
};

export type JobInfo = { does: string; feeds: string; setting: string };

export type SourceGroup = { id: string; title: string; rows: SourceRow[] };

export type RulebookSource = {
  id: string;
  title: string;
  where: string;
  version: string;
  rules: number;
  blurb: string;
  messages: string[];
  /** True when the source has notices to read. */
  flagged: boolean;
};

export type RulebookView = {
  headline: string;
  runningCount: number;
  totalCount: number;
  version: string;
  stateLine: string;
  /** "By source: 24 built in, 4 official." Empty until sources report. */
  sourceLine: string;
  sources: RulebookSource[];
};

export type JobState = 'running' | 'waiting' | 'stopped' | 'failed';

export type JobRow = {
  name: string;
  label: string;
  group: string;
  state: JobState;
  lastOk: string;
  /** The finished failure sentence the server sends, when the job has failed. */
  line: string;
};

export type JobsView = { summary: string; failed: number; rows: JobRow[] };
