import { useEffect, useMemo, useRef, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { getJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import { Button } from '../../kit/Button';
import { Dialog } from '../../kit/Dialog';
import { EmptyState, ErrorState, LoadingState } from '../../kit/States';
import { Tag } from '../../kit/Tag';
import { formatAgo, formatBytes } from '../../kit/format';
import { ModConfigsEditor } from './ModConfigsEditor';
import { ModIcon } from './ModIcon';
import {
  OTHER_GROUP_TITLE,
  configFileLabel,
  configKindLabel,
  configSide,
  filterConfigGroups,
  groupConfigsByMod,
  isRecentlyEdited,
  pickModGroup,
  type ConfigModRef,
  type ConfigSide,
} from './configGroups';
import type { ModsConfigListResponse } from './modsTypes';
import { NO_RIGHT_TITLE, type ModCapabilities } from './view';
import { configErrorMessage } from './tomlForm';
import './mods-configs.css';

const OTHER_KEY = '__other';

/**
 * Keeps the list's bottom edge on screen. The side column sticks below the page header but starts lower down the
 * page, so its height is the room left under wherever it sits now: it grows as the page scrolls it up to the header.
 */
function useSideFit(ref: React.RefObject<HTMLElement | null>, active: boolean) {
  useEffect(() => {
    const el = ref.current;
    if (!active || !el) return;
    let frame = 0;
    const measure = () => {
      frame = 0;
      const stick = parseFloat(getComputedStyle(el).top) || 0;
      const top = Math.max(el.getBoundingClientRect().top, stick);
      const room = Math.max(160, window.innerHeight - top - 16);
      el.style.setProperty('--mc-side-max', `${Math.floor(room)}px`);
    };
    const queue = () => {
      if (!frame) frame = requestAnimationFrame(measure);
    };
    measure();
    window.addEventListener('scroll', queue, { passive: true });
    window.addEventListener('resize', queue);
    const ro = new ResizeObserver(queue);
    ro.observe(document.body);
    return () => {
      if (frame) cancelAnimationFrame(frame);
      window.removeEventListener('scroll', queue);
      window.removeEventListener('resize', queue);
      ro.disconnect();
    };
  }, [ref, active]);
}

const SIDE_WORD: Record<ConfigSide, string> = {
  server: 'Server',
  both: 'Both sides',
  client: "Client only: the server doesn't use it",
  unknown: '',
};

const EDITED_LABEL = 'A file changed in the last 7 days';

function changedText(mtime: number, nowMs: number): string {
  if (!mtime) return '';
  const days = Math.floor((nowMs / 1000 - mtime) / 86400);
  if (days < 1) return 'changed today';
  if (days === 1) return 'changed 1 day ago';
  if (days < 60) return `changed ${days} days ago`;
  return `changed ${formatAgo(new Date(mtime * 1000).toISOString(), new Date(nowMs))}`;
}

type Props = {
  caps: ModCapabilities;
  mods: ConfigModRef[];
  /** A deep-linked file under config/ to open at once. */
  initialPath?: string | null;
  /** A mod id from the address (?mod=): that mod's group is selected first. */
  initialModId?: string | null;
  onSaved?: (path: string, message: string) => void;
  /** Called when the file window closes, so the page can drop a deep-linked file from the address. */
  onClose?: () => void;
};

export function ModsConfigsTab({ caps, mods, initialPath = null, initialModId = null, onSaved, onClose }: Props) {
  const listQ = useQuery({
    queryKey: KEYS.modsConfigs,
    queryFn: () => getJson<ModsConfigListResponse>('/api/mods/configs'),
    enabled: caps.canConfig,
    retry: false,
  });
  const files = useMemo(() => (Array.isArray(listQ.data?.files) ? listQ.data.files : []), [listQ.data]);
  const nowMs = Date.now();
  const grouped = useMemo(
    () => groupConfigsByMod(files, mods, Math.floor(Date.now() / 1000)),
    [files, mods],
  );

  const [query, setQuery] = useState('');
  const [picked, setPicked] = useState<string | null>(null);
  const [openPath, setOpenPath] = useState<string | null>(initialPath);
  const [dirty, setDirty] = useState(false);
  const sideRef = useRef<HTMLElement>(null);
  const ready = caps.canConfig && !listQ.isPending && !listQ.isError && files.length > 0;
  useSideFit(sideRef, ready);

  useEffect(() => {
    setOpenPath(initialPath);
  }, [initialPath]);

  useEffect(() => {
    setPicked(null);
  }, [initialModId]);

  const shown = useMemo(() => filterConfigGroups(grouped.groups, query), [grouped.groups, query]);
  const showOther =
    grouped.other.length > 0 &&
    (!query.trim() || 'other files'.includes(query.trim().toLowerCase()) ||
      grouped.other.some((f) => f.path.toLowerCase().includes(query.trim().toLowerCase())));

  // The mod that owns the deep-linked file is selected first.
  const linkedKey = useMemo(() => {
    if (!initialPath) return pickModGroup(grouped, initialModId);
    const hit = grouped.groups.find((g) => g.files.some((f) => f.path === initialPath));
    if (hit) return hit.mod.id;
    return grouped.other.some((f) => f.path === initialPath) ? OTHER_KEY : null;
  }, [initialPath, initialModId, grouped]);

  const firstKey = shown[0]?.mod.id ?? (showOther ? OTHER_KEY : null);
  const selectedKey =
    picked && (shown.some((g) => g.mod.id === picked) || (picked === OTHER_KEY && showOther))
      ? picked
      : (linkedKey ?? firstKey);
  const selectedGroup = shown.find((g) => g.mod.id === selectedKey) ?? null;
  const selectedFiles = selectedKey === OTHER_KEY ? grouped.other : (selectedGroup?.files ?? []);

  if (!caps.canConfig) {
    return <EmptyState title="Config access is restricted">{caps.configBlockedTitle ?? NO_RIGHT_TITLE}</EmptyState>;
  }
  if (listQ.isPending) return <LoadingState what="config files" />;
  if (listQ.isError) {
    const info = configErrorMessage(listQ.error);
    if (info.isDisabled) return <EmptyState title="Config editing is turned off">{info.message}</EmptyState>;
    return (
      <ErrorState
        error={listQ.error}
        action={
          <Button kind="ghost" small onClick={() => void listQ.refetch()}>
            Try again
          </Button>
        }
      />
    );
  }
  if (files.length === 0) {
    return <EmptyState title="No config files found">WatchTower looks for mod config files under config/.</EmptyState>;
  }

  const openFile = openPath ? files.find((f) => f.path === openPath) : undefined;

  return (
    <div className="mc-layout">
      <nav className="mc-side" ref={sideRef} aria-label="Mods with config files">
        <p className="mc-legend">
          <span className="mc-edited" aria-hidden="true" /> A file changed in the last 7 days
        </p>
        <input
          type="search"
          className="mc-search"
          placeholder="Search mods or files"
          aria-label="Search mods or files"
          value={query}
          onChange={(e) => setQuery(e.target.value)}
        />
        <ul className="mc-list">
          {shown.map((g) => (
            <li key={g.mod.id}>
              <button
                type="button"
                className="mc-item"
                aria-current={selectedKey === g.mod.id ? 'true' : undefined}
                onClick={() => setPicked(g.mod.id)}
              >
                <ModIcon mod={g.mod} size={28} />
                <span className="mc-item-name">{g.mod.displayName}</span>
                {g.edited ? <span className="mc-edited" title={EDITED_LABEL} aria-label={EDITED_LABEL} /> : null}
                <span className="mc-count">{g.files.length}</span>
              </button>
            </li>
          ))}
          {showOther ? (
            <li>
              <button
                type="button"
                className="mc-item"
                aria-current={selectedKey === OTHER_KEY ? 'true' : undefined}
                onClick={() => setPicked(OTHER_KEY)}
              >
                <span className="md-icon md-icon-fallback" style={{ width: 28, height: 28 }} aria-hidden="true">
                  ...
                </span>
                <span className="mc-item-name">{OTHER_GROUP_TITLE}</span>
                {grouped.otherEdited ? <span className="mc-edited" title={EDITED_LABEL} aria-label={EDITED_LABEL} /> : null}
                <span className="mc-count">{grouped.other.length}</span>
              </button>
            </li>
          ) : null}
        </ul>
        {shown.length === 0 && !showOther ? <p className="mc-none">No mod or file matches that search.</p> : null}
      </nav>

      <section className="mc-main" aria-label="Config files">
        {selectedKey === null ? (
          <p className="mc-none">Pick a mod to see its config files.</p>
        ) : (
          <>
            <header className="mc-main-head">
              {selectedGroup ? <ModIcon mod={selectedGroup.mod} size={36} /> : null}
              <h2 className="mc-main-title">{selectedGroup ? selectedGroup.mod.displayName : OTHER_GROUP_TITLE}</h2>
              <span className="md-muted">
                {selectedFiles.length} {selectedFiles.length === 1 ? 'file' : 'files'}
              </span>
              {selectedGroup && SIDE_WORD[selectedGroup.side] ? <Tag tone="neutral">{SIDE_WORD[selectedGroup.side]}</Tag> : null}
            </header>
            {selectedKey === OTHER_KEY ? (
              <p className="md-muted mc-note">Files in config/ that WatchTower could not tie to an installed mod.</p>
            ) : null}
            <ul className="mc-cards">
              {selectedFiles.map((file) => (
                <li key={file.path} className="mc-card">
                  <div className="mc-card-text">
                    <span className="mc-card-name">{configFileLabel(file.path)}</span>
                    <span className="md-muted mc-card-meta">
                      {configKindLabel(file.path)} · {formatBytes(file.size)} · {changedText(file.mtime, nowMs)}
                      {SIDE_WORD[configSide(file.path)] ? ` · ${SIDE_WORD[configSide(file.path)]}` : ''}
                      {file.has_backup ? ' · backup ready' : ''}
                    </span>
                  </div>
                  {isRecentlyEdited(file, Math.floor(nowMs / 1000)) ? <Tag tone="neutral">Edited</Tag> : null}
                  <Button kind="ghost" small onClick={() => setOpenPath(file.path)}>
                    Edit
                  </Button>
                </li>
              ))}
            </ul>
            {selectedFiles.length > 0 && selectedFiles.length <= 2 ? (
              <p className="md-muted mc-note mc-about">
                <strong>About configs.</strong> Open a file to see which settings differ from their defaults.
              </p>
            ) : null}
          </>
        )}
      </section>

      <Dialog
        open={openPath !== null}
        title={openPath ? configFileLabel(openPath) : 'Config file'}
        subtitle={openFile?.path}
        dirty={dirty}
        onClose={() => {
          setDirty(false);
          setOpenPath(null);
          onClose?.();
        }}
      >
        {openPath ? (
          <ModConfigsEditor
            caps={caps}
            preferredPath={openPath}
            hideFileList
            inDialog
            onDirtyChange={setDirty}
            onSaved={onSaved}
          />
        ) : null}
      </Dialog>
    </div>
  );
}
