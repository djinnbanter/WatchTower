export interface ModDependency {
  id: string;
  name: string;
  version: string;
  type: 'required' | 'optional';
  side?: 'server' | 'client' | 'both';
}

export interface ModDependent {
  id: string;
  name: string;
}

export interface NestedJar {
  id: string;
  name: string;
  jar: string;
  version: string;
}

export interface ModLogError {
  message: string;
  count: number;
  stack: string;
  level: 'ERROR' | 'WARN';
  time: string;
}

export interface UpdateBlocker {
  title: string;
  detail: string;
  kind: 'missing_dependency' | 'conflict' | 'breaking_nbt' | 'loader_mismatch';
  severity: 'danger' | 'warn';
  fixAction?: string;
}

export interface UpdateCoUpdate {
  modId: string;
  modName: string;
  currentVersion: string;
  requiredVersion: string;
  reason: string;
}

export interface UpdateDependentRisk {
  modId: string;
  modName: string;
  note: string;
}

export interface ModItem {
  id: string;
  name: string;
  version: string;
  latest: string;
  updateImpact: 'safe' | 'caution' | 'breaking' | null;
  impactReason?: string;
  blockers?: UpdateBlocker[];
  coUpdates?: UpdateCoUpdate[];
  dependentsAtRisk?: UpdateDependentRisk[];
  changelogNotes?: string[];
  side: 'both' | 'server' | 'client';
  jar: string;
  sizeMb: number;
  author: string;
  license: string;
  description: string;
  modrinthUrl?: string;
  sourceUrl?: string;
  issuesUrl?: string;
  dependencies: ModDependency[];
  dependents: ModDependent[];
  nestedJars?: NestedJar[];
  hasConfig: boolean;
  configPath?: string;
  rawToml?: string;
  logErrors?: ModLogError[];
  securityWarning?: string;
  connectorWarning?: string;
}

export interface ConflictEntry {
  id: string;
  title: string;
  severity: 'danger' | 'warn';
  modA: string;
  modB: string;
  reason: string;
  detail: string;
  affectedClass?: string;
}

export interface ModLogErrorGroup {
  modId: string;
  modName: string;
  totalCount: number;
  latestTime: string;
  entries: ModLogError[];
}

export interface ModBootChange {
  id: string;
  bootId: number;
  bootLabel: string;
  timestamp: string;
  type: 'added' | 'updated' | 'removed';
  modId: string;
  modName: string;
  oldVersion?: string;
  newVersion?: string;
  jar: string;
  reason?: string;
}

export interface ClassForensicEntry {
  className: string;
  package: string;
  modId: string;
  modName: string;
  jar: string;
  type: 'class' | 'mixin' | 'transformer';
}
