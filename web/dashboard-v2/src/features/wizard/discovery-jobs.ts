export const DISCOVERY_STAGE_IDS = [
  'window',
  'collect',
  'analyze',
  'enrich',
  'write',
  'finalize',
  'done',
] as const;

const DEFAULT_LABELS: Record<(typeof DISCOVERY_STAGE_IDS)[number], string> = {
  window: 'Determine time window',
  collect: 'Collect logs, crashes, mods, server stats',
  analyze: 'Analyze server health',
  enrich: 'Link incidents',
  write: 'Write a quick report',
  finalize: 'Save your info',
  done: 'Finish setup',
};

export type DiscoveryStageRow = {
  id: string;
  label: string;
  state: 'pending' | 'current' | 'done';
};

export function discoveryStagesFromStatus(
  status: Record<string, unknown> | null | undefined,
): DiscoveryStageRow[] {
  if (!status || typeof status !== 'object') return [];
  const id = typeof status.stage === 'string' ? status.stage : '';
  const idx = (DISCOVERY_STAGE_IDS as readonly string[]).indexOf(id);
  if (idx < 0) return [];
  const currentLabel =
    typeof status.stage_label === 'string' && status.stage_label.trim()
      ? status.stage_label
      : DEFAULT_LABELS[DISCOVERY_STAGE_IDS[idx]!];
  return DISCOVERY_STAGE_IDS.map((sid, i) => ({
    id: sid,
    label: i === idx ? currentLabel : DEFAULT_LABELS[sid],
    state: i < idx ? 'done' : i === idx ? 'current' : 'pending',
  }));
}
