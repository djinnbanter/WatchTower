export type StorageBrowseBreadcrumb = {
  label: string;
  path: string;
};

export type StorageBrowseEntry = {
  name: string;
  path: string;
  kind: 'dir' | 'file';
  bytes: number;
  files: number;
  has_children: boolean;
};

export type StorageBrowseResponse = {
  path: string;
  total_bytes: number;
  truncated?: boolean;
  breadcrumbs: StorageBrowseBreadcrumb[];
  entries: StorageBrowseEntry[];
};

export type FlatBrowseRow = {
  entry: StorageBrowseEntry;
  depth: number;
  parentBytes: number;
  open: boolean;
  hasKids: boolean;
};

const GB = 1024 * 1024 * 1024;

export function bytesToGb(bytes: number): number {
  return bytes / GB;
}

/**
 * Recursively flattens arbitrarily deep expanded folders from `GET /api/storage/browse`.
 */
export function flattenBrowseRows(
  rootDoc: StorageBrowseResponse | undefined,
  cacheByPath: Readonly<Record<string, StorageBrowseResponse>>,
  expanded: Readonly<Record<string, boolean>>,
): FlatBrowseRow[] {
  if (!rootDoc) return [];
  const out: FlatBrowseRow[] = [];
  const visit = (entries: readonly StorageBrowseEntry[], parentBytes: number, depth: number, seen: Set<string>) => {
    for (const entry of entries) {
      if (seen.has(entry.path)) continue;
      const hasKids = entry.kind === 'dir' && entry.has_children;
      const open = hasKids && Boolean(expanded[entry.path]);
      out.push({ entry, depth, parentBytes, open, hasKids });
      if (open) {
        const sub = cacheByPath[entry.path];
        if (sub && sub.entries.length > 0) {
          const nextSeen = new Set(seen);
          nextSeen.add(entry.path);
          visit(sub.entries, entry.bytes, depth + 1, nextSeen);
        }
      }
    }
  };
  visit(rootDoc.entries, rootDoc.total_bytes, 0, new Set());
  return out;
}
