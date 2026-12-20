import { useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { Link, useLocation } from 'wouter';
import { PAGES, pageForPath } from './pages';
import { issuesBadge, railItems } from './railItems';
import type { RailItem } from './railItems';
import { PAGE_GLYPHS, SEARCH_GLYPH } from './icons';
import { openSearch } from './search/SearchPalette';
import { shortcutLabel } from './search/shortcut';
import { Glyph } from './Glyph';
import { Tip } from '../kit/Tip';
import { Mark, Wordmark } from './Wordmark';
import { useAuthSession, useOverviewMeta } from './shellData';
import { FOOTER_GLYPHS, railFooter } from './railFooter';
import { readCollapsed, toggleCollapsed } from './railCollapse';
import { signOutOn } from '../auth/useSession';

function browserStorage(): Storage | null {
  try {
    return window.localStorage;
  } catch {
    return null;
  }
}

function itemLabel(item: RailItem): string {
  return item.badgeLabel ?? (item.badge !== undefined ? `${item.label}, ${item.badge} to look at` : item.label);
}

export function Rail() {
  const [path] = useLocation();
  const qc = useQueryClient();
  const current = pageForPath(path);
  const meta = useOverviewMeta().data;
  const session = useAuthSession().data;
  const host = session?.hostname;
  const foot = railFooter(session);
  const [collapsed, setCollapsed] = useState(() => readCollapsed(browserStorage()));
  const [leaving, setLeaving] = useState(false);

  const groups = railItems(PAGES, {
    issues: issuesBadge(meta?.status),
    crashes: meta?.status.unreviewed_crash_groups ?? meta?.status.unreviewed_crashes,
  }, meta?.status.unreviewed_crashes);

  function leave() {
    setLeaving(true);
    signOutOn(qc).catch(() => setLeaving(false));
  }

  return (
    <aside className="rail" id="rail" data-collapsed={collapsed ? 'true' : 'false'}>
      <div className="rail-col">
        <div className="rail-top">
          <Link href="/" className="rail-logo" aria-label="WatchTower, Overview">
            <Mark height={32} className="rail-mark" />
            <span className="rail-logo-text">
              <Wordmark size={15} />
              {host ? <span className="rail-host">{host}</span> : null}
            </span>
          </Link>
          <button
            type="button"
            className="rail-btn"
            title="Collapse or expand the menu"
            aria-label="Collapse or expand the menu"
            aria-expanded={!collapsed}
            aria-controls="rail"
            onClick={() => setCollapsed((c) => toggleCollapsed(browserStorage(), c))}
          >
            <Glyph d="M12 5l-5 5 5 5" className="rail-chevron" />
          </button>
        </div>
        <button
          type="button"
          className="rail-search"
          title="Search"
          aria-label="Search"
          aria-keyshortcuts="Control+K Meta+K"
          onClick={openSearch}
        >
          <Glyph d={SEARCH_GLYPH} />
          <span className="rail-label">Search</span>
          <kbd className="rail-kbd rail-chev">{shortcutLabel(typeof navigator === 'undefined' ? '' : navigator.platform)}</kbd>
        </button>
        <nav aria-label="Pages" className="rail-groups">
          {groups.map((g) => (
            <div className="rail-group" key={g.group}>
              <p className="rail-group-name">{g.group}</p>
              <ul className="rail-list">
                {g.items.map((item) => (
                  <li key={item.id}>
                    <Tip text={itemLabel(item)} describes={false}>
                      <Link
                        href={item.href}
                        className="rail-link"
                        aria-label={itemLabel(item)}
                        aria-current={item.id === current ? 'page' : undefined}
                      >
                        <Glyph d={PAGE_GLYPHS[item.id]} />
                        <span className="rail-label">{item.label}</span>
                        {item.badge !== undefined ? <span className="rail-badge rail-badge-dot" aria-hidden="true" /> : null}
                      </Link>
                    </Tip>
                  </li>
                ))}
              </ul>
            </div>
          ))}
        </nav>
        <div className="rail-foot">
          <Link href={foot.support.href} className="rail-foot-link" title={foot.support.label} aria-label={foot.support.label} aria-current={current === 'support' ? 'page' : undefined}>
            <Glyph d={FOOTER_GLYPHS.support} />
            <span className="rail-label">{foot.support.label}</span>
          </Link>
          {foot.account ? (
            <Link
              href={foot.account.href}
              className="rail-foot-link rail-user"
              title={foot.account.label}
              aria-label={`${foot.account.label}, ${foot.account.name}, ${foot.account.role}`}
            >
              <span aria-hidden="true" className="rail-user-initial">{foot.account.initials}</span>
              <span className="rail-label rail-user-text">
                <span className="rail-user-name">{foot.account.name}</span>
                <span className="rail-user-role">{foot.account.role}</span>
              </span>
              <Glyph d={FOOTER_GLYPHS.chevron} size={14} className="rail-chev" />
            </Link>
          ) : null}
          {foot.signOut ? (
            <button
              type="button"
              className="rail-foot-link rail-signout"
              title={foot.signOut.label}
              aria-label={foot.signOut.label}
              disabled={leaving}
              onClick={leave}
            >
              <Glyph d={FOOTER_GLYPHS.signOut} />
              <span className="rail-label">{foot.signOut.label}</span>
            </button>
          ) : null}
        </div>
      </div>
    </aside>
  );
}
