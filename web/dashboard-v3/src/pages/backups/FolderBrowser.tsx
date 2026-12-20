import { useEffect, useRef, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { getJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import { Button } from '../../kit/Button';
import { ErrorState, LoadingState } from '../../kit/States';
import type { FsListing, FsRoot } from './types';

type Props = { open: boolean; busy: boolean; onPick: (path: string) => void; onClose: () => void };

function crumbLabel(path: string): string {
  return path.split(/[\\/]/).filter(Boolean).pop() || path;
}

/** Browse server folders (GET /api/fs/roots and /api/fs/list, FsRoutes.java:29-58) and pick one for the backup list. */
export default function FolderBrowser({ open, busy, onPick, onClose }: Props) {
  const ref = useRef<HTMLDialogElement>(null);
  const [path, setPath] = useState<string | null>(null);

  useEffect(() => {
    const dlg = ref.current;
    if (!dlg) return;
    if (open && !dlg.open) {
      setPath(null);
      dlg.showModal();
    } else if (!open && dlg.open) dlg.close();
  }, [open]);

  const roots = useQuery({
    queryKey: KEYS.fsRoots,
    queryFn: () => getJson<{ roots?: FsRoot[] }>('/api/fs/roots'),
    enabled: open && path === null,
    retry: false,
  });
  const list = useQuery({
    queryKey: KEYS.fsList(path ?? ''),
    queryFn: () => getJson<FsListing>('/api/fs/list', { path: path ?? '' }),
    enabled: open && path !== null,
    retry: false,
  });

  const rootRows = roots.data?.roots ?? [];
  const listing = list.data;
  const crumbs = (listing?.breadcrumbs ?? []).filter((c) => c && c !== '.');
  const dirs = (listing?.entries ?? []).filter((e) => e.kind === 'dir');
  const archives = (listing?.entries ?? []).filter((e) => e.archive);
  const active = path === null ? roots : list;

  return (
    <dialog
      ref={ref}
      className="k-dialog bk-browser"
      aria-labelledby="bk-browser-title"
      onCancel={(e) => {
        e.preventDefault();
        if (!busy) onClose();
      }}
      onClose={() => open && onClose()}
    >
      <h2 id="bk-browser-title" className="k-dialog-title">
        Choose a backup folder
      </h2>
      <div className="k-dialog-body">
        {path !== null ? (
          <nav className="bk-crumbs" aria-label="Folder path">
            <button type="button" className="bk-crumb" onClick={() => setPath(null)}>
              Start
            </button>
            {crumbs.map((c, i) => (
              <span key={c}>
                <span aria-hidden="true"> / </span>
                {i === crumbs.length - 1 ? (
                  <span aria-current="page">{crumbLabel(c)}</span>
                ) : (
                  <button type="button" className="bk-crumb" onClick={() => setPath(c)}>
                    {crumbLabel(c)}
                  </button>
                )}
              </span>
            ))}
          </nav>
        ) : null}
        {active.isPending && active.fetchStatus !== 'idle' ? <LoadingState what="folders" /> : null}
        {active.isError ? <ErrorState error={active.error} /> : null}
        {path === null && roots.isSuccess ? (
          <ul className="bk-folders">
            {rootRows.length === 0 ? <li className="bk-muted">No folders are open to browse.</li> : null}
            {rootRows.map((r) => (
              <li key={r.path}>
                <button type="button" className="bk-folder" onClick={() => setPath(r.path)}>
                  <span>{r.label || crumbLabel(r.path)}</span>
                  <span className="bk-muted">{r.path}</span>
                </button>
              </li>
            ))}
          </ul>
        ) : null}
        {path !== null && list.isSuccess ? (
          <>
            <p className="bk-muted">
              {archives.length > 0
                ? `${archives.length} backup ${archives.length === 1 ? 'file is' : 'files are'} in this folder.`
                : 'No backup files in this folder.'}
              {listing?.truncated ? ' Only the first part of a long list is shown.' : ''}
            </p>
            <ul className="bk-folders">
              {dirs.length === 0 ? <li className="bk-muted">No folders inside.</li> : null}
              {dirs.map((d) => (
                <li key={d.path}>
                  <button type="button" className="bk-folder" onClick={() => setPath(d.path)}>
                    <span>{d.name}</span>
                    {d.archive_count ? <span className="bk-muted">{d.archive_count} backup files</span> : null}
                  </button>
                </li>
              ))}
            </ul>
          </>
        ) : null}
      </div>
      <div className="k-dialog-actions">
        <Button kind="ghost" onClick={onClose} disabled={busy}>
          Cancel
        </Button>
        <Button
          onClick={() => path !== null && onPick(listing?.path ?? path)}
          disabled={busy || path === null || !list.isSuccess}
          aria-busy={busy}
        >
          {busy ? 'Working' : 'Use this folder'}
        </Button>
      </div>
    </dialog>
  );
}
