import { asArray, asRecord, str } from '@/lib/utils';

export const CHANGE_TYPES = new Set([
  'mod_jar_added',
  'mod_jar_removed',
  'mod_jar_updated',
  'mod_disabled',
  'mod_enabled',
  'config_changed',
]);

export type ActivityEvent = {
  id: string;
  type: string;
  detail: string;
  player: string | null;
  time: string | null;
  source: string | null;
  incidentId: string | null;
};

export function parseActivityEvents(ops: Record<string, unknown>): ActivityEvent[] {
  const activity = asRecord(ops.activity);
  return asArray<Record<string, unknown>>(activity.events).map((raw, i) => {
    const type = str(raw.type, 'event');
    const time = str(raw.time) || null;
    return {
      id: `${time ?? 't'}-${type}-${i}`,
      type,
      detail: str(raw.detail),
      player: str(raw.player) || null,
      time,
      source: str(raw.source) || null,
      incidentId: str(raw.incident_id) || null,
    };
  });
}

export function activityHoursForRange(range: '24h' | '7d' | 'all'): number {
  if (range === '24h') return 24;
  if (range === '7d') return 168;
  return 720;
}

export function parseActivityPayload(raw: Record<string, unknown>): ActivityEvent[] {
  if (Array.isArray(raw.events)) {
    return parseActivityEvents({ activity: { events: raw.events } });
  }
  return parseActivityEvents(raw);
}
