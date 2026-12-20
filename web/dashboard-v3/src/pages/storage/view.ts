import type {
  WireLive,
  WireOpsCache,
  WirePerformanceDashboard,
  WirePerformanceRollups,
} from '../../api/wire.gen';
import { aggregateDailyFreeSpace, type DailyFreeSpacePoint, type KpiItem } from '../insights/view';
import { buildStorageTree, formatStorageGb, type StorageTreeResult } from '../insights/storageTree';

export type StorageViewInput = {
  live?: WireLive;
  ops?: WireOpsCache;
  dash?: WirePerformanceDashboard;
  rollups?: WirePerformanceRollups;
  includeBackups?: boolean;
};

export type StorageViewModel = {
  answer: { head: string; sub?: string };
  diskKpis: KpiItem[];
  diskMessage: string;
  freeSpace14d: DailyFreeSpacePoint[];
  /** "Down about 1.5 GB a day", or the plain fallback when the fill rate is unknown. */
  freeNote: string;
  tree: StorageTreeResult;
};

function num(v: unknown): number | undefined {
  return typeof v === 'number' && Number.isFinite(v) ? v : undefined;
}

/** "about 19 days" under four weeks, "about 14 weeks" after. Nothing for a count that is not a real runway (zero, negative, missing). */
export function runwayPhrase(days: number | undefined): string | null {
  if (days === undefined || !(days > 0)) return null;
  if (days < 28) {
    const d = Math.max(1, Math.round(days));
    return `about ${d} ${d === 1 ? 'day' : 'days'}`;
  }
  if (days >= 365) return 'more than a year';
  const w = Math.round(days / 7);
  return `about ${w} ${w === 1 ? 'week' : 'weeks'}`;
}

/** The Runway tile: the same words as the answer line, first letter up. */
function runwayWords(days: number | undefined): string | null {
  const p = runwayPhrase(days);
  return p ? p.charAt(0).toUpperCase() + p.slice(1) : null;
}

type Projection = { verdict?: string; days_until_full?: number; confidence?: string };

/** The line at the top of the page, from the real free space, the real total and the projection when it gives a number. */
export function storageAnswer(
  freeGb: number | undefined,
  totalGb: number | undefined,
  dp: Projection | undefined,
): { head: string; sub?: string } {
  if (freeGb === undefined) {
    return {
      head: 'Disk numbers are not reported yet.',
      sub: 'They show up once WatchTower has read the server drive.',
    };
  }
  const first = totalGb !== undefined && totalGb > 0
    ? `${formatStorageGb(freeGb)} free of ${formatStorageGb(totalGb)}.`
    : `${formatStorageGb(freeGb)} free.`;
  const runway = dp?.verdict === 'filling' ? runwayPhrase(num(dp?.days_until_full)) : null;
  if (runway) {
    return {
      head: `${first} At this rate it lasts ${runway}.`,
      sub: dp?.confidence === 'low' ? 'This is an early estimate. It firms up as more days are recorded.' : undefined,
    };
  }
  if (dp?.verdict === 'stable') return { head: first, sub: 'Free space is holding steady.' };
  if (dp?.verdict === 'filling' && num(dp?.days_until_full) === 0) {
    return { head: first, sub: 'The disk is filling faster than the estimate can count. Clear space soon.' };
  }
  return { head: first, sub: 'There is not enough history yet to say how long the space will hold.' };
}

export function buildStorageView(input: StorageViewInput, timeZone?: string): StorageViewModel {
  const { live, ops, dash, rollups } = input;
  const dpDisk = dash?.disk_projection ?? ops?.disk_projection;
  const freeGb = num(dpDisk?.disk_free_gb) ?? num(live?.latest?.disk_free_gb);
  const totalGb = num(live?.latest?.disk_total_gb) ?? num(live?.storage?.total_gb);
  const daysLeft = num(dpDisk?.days_until_full);
  const fillPerDay = num(dpDisk?.fill_rate_gb_per_day);
  const hint = (dpDisk as { driver_hint?: string } | undefined)?.driver_hint;

  const diskKpis: KpiItem[] = [
    {
      label: 'Free',
      value: formatStorageGb(freeGb),
      note: totalGb !== undefined ? `of ${formatStorageGb(totalGb)}` : 'On server drive',
    },
    {
      label: 'Runway',
      value: runwayWords(daysLeft) ?? 'Not reported',
      note: daysLeft !== undefined && daysLeft > 0 ? 'if nothing is cleared' : 'Needs more disk samples',
      tone: daysLeft !== undefined && daysLeft > 0 && daysLeft < 14 ? 'needs' : undefined,
    },
    {
      label: 'Falls by',
      value: fillPerDay !== undefined ? `${fillPerDay.toFixed(1)} GB a day` : 'Not reported',
      note: hint ? `Mainly ${hint}` : 'Recent fill rate',
    },
  ];

  return {
    answer: storageAnswer(freeGb, totalGb, dpDisk as Projection | undefined),
    diskKpis,
    diskMessage: dpDisk?.message || 'Disk projection updates as live storage samples are collected.',
    freeSpace14d: aggregateDailyFreeSpace(rollups, timeZone),
    freeNote: fillPerDay !== undefined && fillPerDay > 0 ? `Down about ${fillPerDay.toFixed(1)} GB a day` : 'Daily average',
    tree: buildStorageTree({ live, ops, includeBackups: input.includeBackups ?? true }),
  };
}
