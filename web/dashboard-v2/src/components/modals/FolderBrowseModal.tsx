import { useEffect, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { MetaButton } from '@/components/ui/desk';
import { Badge } from '@/components/ui/badge';
import {
  Dialog,
  DialogContent,
  DialogTitle,
} from '@/components/ui/dialog';
import {
  Folder,
  FolderOpen,
  ChevronRight,
  HardDrive,
  Check,
} from 'lucide-react';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import { asArray, asRecord, num, str } from '@/lib/utils';

type FsRoot = { path: string; label?: string; archive_count?: number };
type FsEntry = { name: string; path: string; kind?: string; archive_count?: number };

export function FolderBrowseModal({
  open,
  onOpenChange,
  onSelectPath,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  onSelectPath: (path: string) => void;
}) {
  const [browsePath, setBrowsePath] = useState<string | null>(null);

  useEffect(() => {
    if (!open) setBrowsePath(null);
  }, [open]);

  const rootsQ = useQuery({
    queryKey: keys.fsRoots,
    queryFn: api.fsRoots,
    enabled: open && !browsePath,
    retry: false,
  });

  const listQ = useQuery({
    queryKey: keys.fsList(browsePath ?? ''),
    queryFn: () => api.fsList(browsePath!),
    enabled: open && !!browsePath,
    retry: false,
  });

  const roots = asArray<FsRoot>(asRecord(rootsQ.data).roots);
  const listing = asRecord(listQ.data);
  const breadcrumbs = asArray<string>(listing.breadcrumbs);
  const entries = asArray<FsEntry>(listing.entries).filter(
    (e) => e.kind === 'dir' || !e.kind,
  );
  const listingArchiveCount = num(listing.archive_count, 0);
  const loading = browsePath ? listQ.isLoading : rootsQ.isLoading;
  const fetchError = browsePath ? listQ.error : rootsQ.error;
  const selectedPath = browsePath ? str(listing.path, browsePath) : '';

  const handleSelect = () => {
    if (!selectedPath) return;
    onSelectPath(selectedPath);
    onOpenChange(false);
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-w-xl border border-border bg-card p-0 rounded-none text-foreground shadow-2xl">
        <div className="border-b border-border p-4 bg-[color:var(--wt-bg3)] flex items-center gap-2">
          <HardDrive size={18} className="text-primary" />
          <DialogTitle className="font-heading text-base font-semibold">
            Select Server Backup Directory
          </DialogTitle>
        </div>

        <div className="p-5 space-y-3">
          {browsePath && breadcrumbs.length > 0 ? (
            <div className="flex flex-wrap items-center gap-1 font-mono text-xs text-muted-foreground border border-border p-2 bg-muted/20">
              {breadcrumbs.map((crumb, i) => {
                const leaf = crumb.split(/[/\\]/).filter(Boolean).pop() || crumb;
                return (
                  <span key={crumb} className="flex items-center gap-1">
                    {i > 0 ? <ChevronRight size={12} /> : null}
                    <button
                      type="button"
                      className="hover:text-foreground transition-colors"
                      onClick={() => setBrowsePath(crumb)}
                    >
                      {leaf}
                    </button>
                  </span>
                );
              })}
            </div>
          ) : (
            <p className="font-mono text-xs text-muted-foreground border border-border p-2 bg-muted/20">
              Choose a starting location
            </p>
          )}

          <div className="border border-border divide-y divide-border max-h-60 overflow-y-auto">
            {loading ? (
              <p className="p-3 text-xs font-mono text-muted-foreground">Loading…</p>
            ) : fetchError ? (
              <p className="p-3 text-xs font-mono text-destructive">
                {fetchError instanceof Error ? fetchError.message : 'Could not list folder'}
              </p>
            ) : !browsePath ? (
              roots.length === 0 ? (
                <p className="p-3 text-xs font-mono text-muted-foreground">No browse roots available.</p>
              ) : (
                roots.map((root) => (
                  <button
                    key={root.path}
                    type="button"
                    onClick={() => setBrowsePath(root.path)}
                    className="w-full flex items-center justify-between p-2.5 text-xs font-mono transition-colors text-left hover:bg-muted/40 text-muted-foreground"
                  >
                    <div className="flex items-center gap-2 min-w-0">
                      <Folder size={14} className="text-muted-foreground shrink-0" />
                      <span className="text-foreground truncate">{root.label ?? root.path}</span>
                    </div>
                    {num(root.archive_count, 0) > 0 ? (
                      <Badge variant="outline" className="text-[0.62rem] py-0 shrink-0">
                        {root.archive_count} archives
                      </Badge>
                    ) : null}
                  </button>
                ))
              )
            ) : entries.length === 0 ? (
              <p className="p-3 text-xs font-mono text-muted-foreground">
                No subfolders here. You can still select this folder.
              </p>
            ) : (
              entries.map((entry) => (
                <button
                  key={entry.path}
                  type="button"
                  onClick={() => setBrowsePath(entry.path)}
                  className="w-full flex items-center justify-between p-2.5 text-xs font-mono transition-colors text-left hover:bg-muted/40 text-muted-foreground"
                >
                  <div className="flex items-center gap-2 min-w-0">
                    <FolderOpen size={14} className="text-primary shrink-0" />
                    <span className="text-foreground truncate">{str(entry.name)}</span>
                  </div>
                  {num(entry.archive_count, 0) > 0 ? (
                    <Badge variant="outline" className="text-[0.62rem] py-0 shrink-0">
                      {entry.archive_count} archives
                    </Badge>
                  ) : null}
                </button>
              ))
            )}
          </div>

          {browsePath && listingArchiveCount > 0 ? (
            <p className="font-mono text-[0.68rem] text-muted-foreground">
              {listingArchiveCount} backup archive{listingArchiveCount === 1 ? '' : 's'} in this folder
            </p>
          ) : null}

          {selectedPath ? (
            <p className="font-mono text-[0.68rem] text-muted-foreground">
              Selected: <code className="text-foreground">{selectedPath}</code>
            </p>
          ) : null}
        </div>

        <div className="flex items-center justify-end gap-2 border-t border-border p-4 bg-[color:var(--wt-bg3)]">
          <MetaButton type="button" onClick={() => onOpenChange(false)} className="text-xs">
            Cancel
          </MetaButton>
          <button
            type="button"
            onClick={handleSelect}
            disabled={!selectedPath}
            className="bg-primary text-primary-foreground font-heading text-xs px-4 py-2 hover:bg-primary/90 transition-colors flex items-center gap-1.5 disabled:opacity-40"
          >
            <Check size={13} />
            <span>Select Directory</span>
          </button>
        </div>
      </DialogContent>
    </Dialog>
  );
}
