export const SPARK_TREE_MAX_NODES = 250000;

export const SPARK_VIEWS = [
  'overview',
  'findings',
  'world',
  'map',
  'sources',
  'timeline',
  'calls',
  'technical',
  'compare',
] as const;

export type SparkViewId = (typeof SPARK_VIEWS)[number];

export function normalizeSparkView(value: string | undefined): SparkViewId {
  return SPARK_VIEWS.some((id) => id === value) ? (value as SparkViewId) : 'overview';
}

export function pickDefaultSparkPath(reportPath: string, readyPaths: string[]): string {
  if (reportPath && readyPaths.includes(reportPath)) return reportPath;
  return readyPaths[0] ?? '';
}

export function sparkProfileMissing(requested: string, knownPaths: string[]): boolean {
  return requested.length > 0 && !knownPaths.includes(requested);
}
