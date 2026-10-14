export type Tone = 'ok' | 'warn' | 'danger' | 'info' | 'default';
export type IssueSeverity = 'critical' | 'warning' | 'info';

export type IssueRow = {
  id: string;
  title: string;
  detail: string;
  severity: IssueSeverity;
  band: string;
  age: string;
  next: string;
  /** Plain-English fix steps for the case file */
  steps: string[];
  /** Short evidence lines (log / metric crumbs) */
  evidence: string[];
  firstSeen: string;
  reviewed?: boolean;
};

export type LiveSeries = {
  id: string;
  label: string;
  /** 0–1 normalized for charting */
  series: number[];
  tone: Tone;
  /** Optional explicit ink (thermal heat/cool, etc.) */
  ink?: string;
};

export type LiveMetric = {
  id: string;
  /** Matches dashboard LIVE_SERIES_KEYS / Live chart titles where possible */
  label: string;
  group: 'game' | 'host' | 'network' | 'thermal';
  unit: string;
  value: string;
  tone: Tone;
  hint: string;
  /** Show in top KPI strip */
  kpi?: boolean;
  series: LiveSeries[];
};

export type BackupFreshness = 'fresh' | 'aging' | 'stale';
export type BackupVerifyStatus = 'verified' | 'suspicious' | 'broken' | 'unchecked';

export type BackupArchive = {
  id: string;
  file: string;
  path: string;
  sizeGb: number;
  ageHours: number;
  mtimeLabel: string;
  freshness: BackupFreshness;
  verify: BackupVerifyStatus;
  findings: string[];
  newest?: boolean;
};
