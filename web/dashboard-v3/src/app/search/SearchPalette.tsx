import { useCallback, useEffect, useId, useMemo, useRef, useState } from 'react';
import type { KeyboardEvent } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { navigate } from 'wouter/use-browser-location';
import { KEYS } from '../../api/keys';
import type { WireCrashes, WireOpsCache } from '../../api/wire.gen';
import { Dialog } from '../../kit/Dialog';
import { SETTINGS_TILES } from '../../pages/settings/settingsView';
import type { SettingsPanelId } from '../pages';
import { PAGES, isPlaceholder } from '../pages';
import { SEARCH_GLYPH } from '../icons';
import { Glyph } from '../Glyph';
import { useAuthSession } from '../shellData';
import { canSeeFor, rankSearch } from './rank';
import { buildSearchIndex } from './searchIndex';
import { isSearchShortcut } from './shortcut';
import type { SearchInput, SearchItem } from './searchIndex';
import './search.css';

const OPEN_EVENT = 'wt:open-search';

/** Opens the search box from anywhere, for example the Search row in the rail. */
export function openSearch(): void {
  window.dispatchEvent(new Event(OPEN_EVENT));
}

type WikiLike = { pages: Record<string, { slug: string; title: string }> };
const HIDDEN_MODS = new Set(['minecraft', 'neoforge', 'forge', 'fabric']);

/** Reads only what the pages already fetched. Nothing is requested here. */
function cachedInput(qc: ReturnType<typeof useQueryClient>, wiki: WikiLike | null): SearchInput {
  const ops = qc.getQueryData<WireOpsCache>(KEYS.opsCache);
  const crashes = qc.getQueryData<WireCrashes>(KEYS.crashes);
  const running = (ops?.running_mods as { mods?: Array<{ id?: string; display_name?: string }> } | undefined)?.mods ?? [];
  return {
    pages: PAGES.filter((p) => !isPlaceholder(p)).map((p) => ({ id: p.id, label: p.label })),
    settingsPanels: SETTINGS_TILES.flatMap((g) => g.tiles).map((t) => ({ id: t.id as SettingsPanelId, title: t.title, lead: t.lead })),
    mods: running.filter((m) => m.id && !HIDDEN_MODS.has(m.id)).map((m) => ({ id: m.id as string, name: m.display_name || (m.id as string) })),
    issues: (ops?.issues_list ?? []).filter((r) => r.title).map((r) => ({ key: r.key, title: r.title as string, ...(r.link_mod ? { mod: r.link_mod } : {}) })),
    crashes: (crashes?.groups ?? []).map((g) => ({ id: g.fingerprint, title: (g as { title?: string; label?: string }).title || (g as { label?: string }).label || g.failure_kind })),
    wiki: wiki ? Object.values(wiki.pages).map((p) => ({ slug: p.slug, title: p.title })) : [],
  };
}

export function SearchPalette() {
  const qc = useQueryClient();
  const role = useAuthSession().data?.role;
  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState('');
  const [active, setActive] = useState(0);
  const [wiki, setWiki] = useState<WikiLike | null>(null);
  const inputRef = useRef<HTMLInputElement>(null);
  const listId = useId();

  useEffect(() => {
    const onKey = (e: globalThis.KeyboardEvent) => {
      if (!isSearchShortcut(e)) return;
      e.preventDefault();
      setOpen((v) => !v);
    };
    const onOpen = () => setOpen(true);
    window.addEventListener('keydown', onKey);
    window.addEventListener(OPEN_EVENT, onOpen);
    return () => {
      window.removeEventListener('keydown', onKey);
      window.removeEventListener(OPEN_EVENT, onOpen);
    };
  }, []);

  useEffect(() => {
    if (!open) return;
    setQuery('');
    setActive(0);
    const t = window.requestAnimationFrame(() => inputRef.current?.focus());
    // The guides are a big file, so they load the first time the box opens.
    if (!wiki) void import('../../docs/wiki-titles.js').then((m) => setWiki(m.WIKI_TITLES as WikiLike)).catch(() => undefined);
    return () => window.cancelAnimationFrame(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open]);

  const items = useMemo(() => (open ? buildSearchIndex(cachedInput(qc, wiki)) : []), [open, qc, wiki]);
  const groups = useMemo(() => rankSearch(items, query, canSeeFor(role)), [items, query, role]);
  const flat = useMemo(() => groups.flatMap((g) => g.items), [groups]);

  const go = useCallback((item: SearchItem) => {
    setOpen(false);
    navigate(item.href);
  }, []);

  function onKeyDown(e: KeyboardEvent<HTMLInputElement>) {
    if (e.key === 'ArrowDown') {
      e.preventDefault();
      if (flat.length > 0) setActive((a) => (a + 1) % flat.length);
    } else if (e.key === 'ArrowUp') {
      e.preventDefault();
      if (flat.length > 0) setActive((a) => (a - 1 + flat.length) % flat.length);
    } else if (e.key === 'Enter') {
      e.preventDefault();
      const hit = flat[active];
      if (hit) go(hit);
    }
  }

  useEffect(() => {
    document.getElementById(`${listId}-${active}`)?.scrollIntoView({ block: 'nearest' });
  }, [active, listId]);

  const typed = query.trim();
  let index = -1;
  return (
    <Dialog open={open} onClose={() => setOpen(false)} title="Search" size="wide">
      <div className="sch">
        <div className="sch-box">
          <Glyph d={SEARCH_GLYPH} size={18} className="sch-glyph" />
          <input
            ref={inputRef}
            type="text"
            className="sch-input"
            role="combobox"
            aria-expanded={flat.length > 0}
            aria-controls={listId}
            aria-activedescendant={flat.length > 0 ? `${listId}-${active}` : undefined}
            aria-autocomplete="list"
            aria-label="Search pages, settings, mods, issues, crashes and guides"
            placeholder="Search pages, settings, mods, issues and guides"
            autoComplete="off"
            spellCheck={false}
            value={query}
            onChange={(e) => {
              setQuery(e.target.value);
              setActive(0);
            }}
            onKeyDown={onKeyDown}
          />
        </div>
        {typed !== '' && flat.length === 0 ? <p className="sch-empty">No matches for '{typed}'.</p> : null}
        <ul className="sch-list" id={listId} role="listbox" aria-label="Results" hidden={flat.length === 0}>
          {groups.map((g) => (
            <li key={g.kind} role="presentation" className="sch-group">
              <p className="sch-group-name" aria-hidden="true">{g.label}</p>
              <ul role="presentation" className="sch-items">
                {g.items.map((item) => {
                  index += 1;
                  const i = index;
                  return (
                    <li
                      key={item.id}
                      id={`${listId}-${i}`}
                      role="option"
                      aria-selected={i === active}
                      className="sch-item"
                      data-active={i === active}
                      onMouseMove={() => setActive(i)}
                      onClick={() => go(item)}
                    >
                      <span className="sch-title">{item.title}</span>
                      {item.hint && item.kind !== 'page' ? <span className="sch-hint">{item.hint}</span> : null}
                    </li>
                  );
                })}
              </ul>
            </li>
          ))}
        </ul>
        <p className="sr-only" role="status">{typed === '' ? '' : `${flat.length} ${flat.length === 1 ? 'result' : 'results'}`}</p>
      </div>
    </Dialog>
  );
}
