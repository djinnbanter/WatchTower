import type { WireLive, WireOpsCache } from '../../api/wire.gen';
import { hrefFor } from '../../app/pages';

export type StorageTone = 'backups' | 'world' | 'mods' | 'logs' | 'other';

export type StorageNode = {
  id: string;
  label: string;
  path: string;
  gb: number;
  note?: string;
  tone: StorageTone;
  fileCount?: number;
  href?: string;
  hrefLabel?: string;
  /** True for the "N smaller folders" tile the space map builds. It holds the small ones as children. */
  isGroup?: boolean;
  children?: StorageNode[];
};

export type DiskSegment = {
  id: string;
  label: string;
  gb: number;
  tone: 'backups' | 'world' | 'rest' | 'disk-other' | 'free';
};

export type TreemapTile = {
  id: string;
  x: number;
  y: number;
  w: number;
  h: number;
};

export type StorageTreeResult = {
  root: StorageNode | null;
  serverDirGb?: number;
  backupsGb?: number;
  diskTotalGb?: number;
  diskFreeGb?: number;
  otherOnDiskGb?: number;
  diskSegments: DiskSegment[];
};

function finiteNonNeg(v: unknown): number | undefined {
  return typeof v === 'number' && Number.isFinite(v) && v >= 0 ? v : undefined;
}

function finitePos(v: unknown): number | undefined {
  return typeof v === 'number' && Number.isFinite(v) && v > 0 ? v : undefined;
}

export function formatStorageGb(gb: number | undefined): string {
  if (typeof gb !== 'number' || !Number.isFinite(gb) || gb < 0) return 'Not reported';
  if (gb > 0 && gb < 0.1) return `${Math.max(1, Math.round(gb * 1024))} MB`;
  if (gb < 1) return `${Math.round(gb * 1024)} MB`;
  return `${(Math.round(gb * 10) / 10).toLocaleString('en-US', { maximumFractionDigits: 1 })} GB`;
}

/**
 * Derives "Other files on the disk" strictly from finite disk_total_gb, disk_free_gb,
 * and server_dir_gb (subtracting backups_gb when available). Returns undefined if any
 * of the three primary disk bounds is absent or non-finite.
 */
export function computeOtherDiskGb(
  diskTotalGb: number | undefined,
  diskFreeGb: number | undefined,
  serverDirGb: number | undefined,
  backupsGb?: number,
): number | undefined {
  if (finiteNonNeg(diskTotalGb) === undefined) return undefined;
  if (finiteNonNeg(diskFreeGb) === undefined) return undefined;
  if (finiteNonNeg(serverDirGb) === undefined) return undefined;
  const used = diskTotalGb! - diskFreeGb!;
  const bak = finitePos(backupsGb) ?? 0;
  const rem = used - serverDirGb! - bak;
  return Math.max(0, Math.round(rem * 100) / 100);
}

type ShareEntry = {
  id?: string;
  label?: string;
  path?: string;
  gb?: number;
  mb?: number;
};

function toChildNodes(rows: ShareEntry[] | undefined, tone: StorageTone): StorageNode[] {
  if (!Array.isArray(rows)) return [];
  const out: StorageNode[] = [];
  for (let i = 0; i < rows.length; i++) {
    const r = rows[i];
    if (!r) continue;
    const gb = finitePos(r.gb) ?? (finitePos(r.mb) !== undefined ? r.mb! / 1024 : undefined);
    if (gb === undefined) continue;
    const rawLabel = (r.label || r.id || r.path || `Item ${i + 1}`).replace(/^minecraft:/, '');
    out.push({
      id: r.id || `${tone}-${i}`,
      label: rawLabel,
      path: r.path || '-',
      gb,
      tone,
    });
  }
  return out.sort((a, b) => b.gb - a.gb);
}

export function buildStorageTree(input: {
  live?: WireLive;
  ops?: WireOpsCache;
  includeBackups: boolean;
}): StorageTreeResult {
  const liveLatest = input.live?.latest;
  const liveStorage = input.live?.storage;
  const backupsLive = input.ops?.backups_live;

  const worldGb = finitePos(liveStorage?.world_gb) ?? finitePos(liveLatest?.world_gb);
  const modsGb = finitePos(liveStorage?.mods_gb) ?? finitePos(liveLatest?.mods_gb);
  const logsGb =
    finitePos(liveStorage?.logs_gb) ??
    (finitePos(liveStorage?.logs_mb) !== undefined ? liveStorage!.logs_mb! / 1024 : undefined);
  const serverDirGb = finitePos(liveStorage?.server_dir_gb) ?? finitePos(liveLatest?.server_dir_gb);

  const accounted = (worldGb ?? 0) + (modsGb ?? 0) + (logsGb ?? 0);
  const rawOther =
    finitePos(liveStorage?.other_gb) ??
    (serverDirGb !== undefined && serverDirGb - accounted >= 0.05 ? Math.round((serverDirGb - accounted) * 100) / 100 : undefined);

  const worldChildren = toChildNodes(
    liveStorage?.by_dimension?.length ? liveStorage.by_dimension : liveLatest?.by_dimension,
    'world',
  );
  const modsChildren = toChildNodes(
    liveStorage?.by_mods?.length ? liveStorage.by_mods : liveLatest?.by_mods,
    'mods',
  );
  const logsChildren = toChildNodes(liveStorage?.by_logs, 'logs');
  const otherChildren = toChildNodes(liveStorage?.by_other, 'other');

  const backupsGb = finitePos(backupsLive?.inventory_summary?.total_gb);
  const backupsFileCount = finiteNonNeg(backupsLive?.inventory_summary?.file_count);
  const backupChildren: StorageNode[] = (backupsLive?.inventory ?? [])
    .map((item, idx): StorageNode | null => {
      const gb = finitePos(item.size_mb / 1024);
      if (gb === undefined) return null;
      return {
        id: `backup-${idx}-${item.file}`,
        label: item.file,
        path: item.path || item.file,
        gb,
        tone: 'backups',
        fileCount: finiteNonNeg(item.file_count),
        href: hrefFor('backups'),
        hrefLabel: 'Open Backups',
      };
    })
    .filter((n): n is StorageNode => n !== null)
    .sort((a, b) => b.gb - a.gb);

  const categories: StorageNode[] = [];
  if (input.includeBackups && backupsGb !== undefined) {
    categories.push({
      id: 'backups',
      label: 'Backups',
      path: backupsLive?.last_backup?.path ? backupsLive.last_backup.path.replace(/\/[^/]+$/, '') : 'backups',
      gb: backupsGb,
      tone: 'backups',
      fileCount: backupsFileCount,
      href: hrefFor('backups'),
      hrefLabel: 'Open Backups',
      ...(backupChildren.length ? { children: backupChildren } : {}),
    });
  }
  if (worldGb !== undefined) {
    categories.push({
      id: 'world',
      label: 'World',
      path: 'world',
      gb: worldGb,
      tone: 'world',
      ...(worldChildren.length ? { children: worldChildren } : {}),
    });
  }
  if (rawOther !== undefined) {
    categories.push({
      id: 'other',
      label: 'Rest of the server',
      path: '.',
      gb: rawOther,
      tone: 'other',
      ...(otherChildren.length ? { children: otherChildren } : {}),
    });
  }
  if (modsGb !== undefined) {
    categories.push({
      id: 'mods',
      label: 'Mods',
      path: 'mods',
      gb: modsGb,
      tone: 'mods',
      href: hrefFor('mods'),
      hrefLabel: 'Open Mods',
      ...(modsChildren.length ? { children: modsChildren } : {}),
    });
  }
  if (logsGb !== undefined) {
    categories.push({
      id: 'logs',
      label: 'Logs',
      path: 'logs',
      gb: logsGb,
      tone: 'logs',
      href: hrefFor('logs'),
      hrefLabel: 'Open Logs',
      ...(logsChildren.length ? { children: logsChildren } : {}),
    });
  }

  categories.sort((a, b) => b.gb - a.gb);

  const diskTotalGb = finitePos(liveLatest?.disk_total_gb) ?? finitePos(liveStorage?.total_gb);
  const diskFreeGb = finiteNonNeg(liveLatest?.disk_free_gb);
  const otherOnDiskGb = computeOtherDiskGb(diskTotalGb, diskFreeGb, serverDirGb, backupsGb);

  const diskSegments: DiskSegment[] = [];
  if (diskTotalGb !== undefined && diskFreeGb !== undefined) {
    if (backupsGb !== undefined) {
      diskSegments.push({ id: 'seg-backups', label: 'Backups', gb: backupsGb, tone: 'backups' });
    }
    if (worldGb !== undefined) {
      diskSegments.push({ id: 'seg-world', label: 'World', gb: worldGb, tone: 'world' });
    }
    if (serverDirGb !== undefined) {
      const restGb = Math.max(0, Math.round((serverDirGb - (worldGb ?? 0)) * 100) / 100);
      if (restGb > 0) {
        diskSegments.push({ id: 'seg-rest', label: 'Rest of the server', gb: restGb, tone: 'rest' });
      }
    }
    if (otherOnDiskGb !== undefined && otherOnDiskGb > 0) {
      diskSegments.push({ id: 'seg-disk-other', label: 'Other files on the disk', gb: otherOnDiskGb, tone: 'disk-other' });
    }
    diskSegments.push({ id: 'seg-free', label: 'Free', gb: diskFreeGb, tone: 'free' });
  }

  if (categories.length === 0) {
    return {
      root: null,
      serverDirGb,
      backupsGb,
      diskTotalGb,
      diskFreeGb,
      otherOnDiskGb,
      diskSegments,
    };
  }

  const totalTreeGb = categories.reduce((s, c) => s + c.gb, 0);
  const root: StorageNode = {
    id: 'root',
    label: input.includeBackups && backupsGb !== undefined ? 'Server and backups' : 'Server folder',
    path: '.',
    gb: Math.round(totalTreeGb * 100) / 100,
    tone: 'other',
    children: categories,
  };

  return {
    root,
    serverDirGb,
    backupsGb,
    diskTotalGb,
    diskFreeGb,
    otherOnDiskGb,
    diskSegments,
  };
}

function worstAspectRatio(areas: number[], sum: number, side: number): number {
  if (areas.length === 0 || sum <= 0 || side <= 0) return Infinity;
  const s2 = side * side;
  const sum2 = sum * sum;
  let worst = 0;
  for (const a of areas) {
    const r1 = (s2 * a) / sum2;
    const r2 = sum2 / (s2 * a);
    const ratio = r1 > r2 ? r1 : r2;
    if (ratio > worst) worst = ratio;
  }
  return worst;
}

/** Pure TypeScript squarified treemap layout filling [0, width] x [0, height]. */
export function squarifyLayout(
  items: Array<{ id: string; value: number }>,
  width: number,
  height: number,
): TreemapTile[] {
  if (!Number.isFinite(width) || !Number.isFinite(height) || width <= 0 || height <= 0) return [];
  const positive = items
    .filter((item) => typeof item.value === 'number' && Number.isFinite(item.value) && item.value > 0)
    .sort((a, b) => b.value - a.value);
  if (positive.length === 0) return [];

  const totalValue = positive.reduce((s, i) => s + i.value, 0);
  const scale = (width * height) / totalValue;
  const queue = positive.map((item) => ({ id: item.id, area: item.value * scale }));

  const out: TreemapTile[] = [];
  let x = 0;
  let y = 0;
  let w = width;
  let h = height;
  let idx = 0;

  while (idx < queue.length && w > 0 && h > 0) {
    const shortSide = Math.min(w, h);
    const first = queue[idx]!;
    const row = [first];
    let rowSum = first.area;
    idx += 1;

    while (idx < queue.length) {
      const next = queue[idx]!;
      const curWorst = worstAspectRatio(row.map((r) => r.area), rowSum, shortSide);
      const nextWorst = worstAspectRatio([...row.map((r) => r.area), next.area], rowSum + next.area, shortSide);
      if (nextWorst <= curWorst) {
        row.push(next);
        rowSum += next.area;
        idx += 1;
      } else {
        break;
      }
    }

    if (w >= h) {
      const stripW = h > 0 ? Math.min(w, rowSum / h) : w;
      let curY = y;
      for (let i = 0; i < row.length; i++) {
        const item = row[i]!;
        const isLast = i === row.length - 1;
        const tileH = isLast ? Math.max(0, y + h - curY) : stripW > 0 ? item.area / stripW : 0;
        out.push({ id: item.id, x, y: curY, w: stripW, h: tileH });
        curY += tileH;
      }
      x += stripW;
      w = Math.max(0, w - stripW);
    } else {
      const stripH = w > 0 ? Math.min(h, rowSum / w) : h;
      let curX = x;
      for (let i = 0; i < row.length; i++) {
        const item = row[i]!;
        const isLast = i === row.length - 1;
        const tileW = isLast ? Math.max(0, x + w - curX) : stripH > 0 ? item.area / stripH : 0;
        out.push({ id: item.id, x: curX, y, w: tileW, h: stripH });
        curX += tileW;
      }
      y += stripH;
      h = Math.max(0, h - stripH);
    }
  }

  return out;
}
