import { useEffect, useMemo, useRef, useState } from 'react';
import { Link } from 'wouter';
import { navigate, useSearch } from 'wouter/use-browser-location';
import { WIKI } from '../../docs/wiki-content.js';
import { docsParams, hrefFor } from '../../app/pages';
import { Panel } from '../../kit/Panel';
import { EmptyState } from '../../kit/States';
import { WikiBlocks, type WikiActions } from './wikiRender';
import { docsLead, groupGuides, guideCount, parseBlocks, resolvePage } from './wikiView';
import './docs.css';

const MODRINTH = 'https://modrinth.com/mod/watchtower';
const GITHUB = 'https://github.com/djinnbanter/WatchTower';

function scrollToId(id: string): boolean {
  const el = document.getElementById(id);
  if (!el) return false;
  el.scrollIntoView({ block: 'start' });
  return true;
}

export default function DocsPage() {
  const search = useSearch();
  const wikiParam = docsParams(search).wiki;
  const [query, setQuery] = useState('');

  const count = guideCount(WIKI);
  const resolved = resolvePage(WIKI, wikiParam);
  const currentSlug = resolved.kind === 'page' ? resolved.page.slug : null;
  const groups = useMemo(() => groupGuides(WIKI, query), [query]);
  const shownCount = groups.reduce((n, g) => n + g.pages.length, 0);
  const blocks = useMemo(
    () => (resolved.kind === 'page' ? parseBlocks(resolved.page.markdown, (slug) => WIKI.pages[slug]?.title) : []),
    [resolved],
  );

  // A deep link or a [[Guide#Heading]] click lands on the heading once the guide has drawn.
  useEffect(() => {
    const anchor = window.location.hash.slice(1);
    if (anchor) window.requestAnimationFrame(() => scrollToId(anchor));
  }, [search]);

  // Back or Forward that changes only the hash does not change the search, so listen for it too.
  useEffect(() => {
    const onHash = () => {
      const anchor = window.location.hash.slice(1);
      if (anchor) scrollToId(anchor);
    };
    window.addEventListener('popstate', onHash);
    window.addEventListener('hashchange', onHash);
    return () => {
      window.removeEventListener('popstate', onHash);
      window.removeEventListener('hashchange', onHash);
    };
  }, []);

  // Moving to another guide puts focus on its heading. The first draw and anchor jumps keep their own place.
  const articleRef = useRef<HTMLElement>(null);
  const shownSlug = useRef<string | null>(currentSlug);
  useEffect(() => {
    if (shownSlug.current === currentSlug) return;
    shownSlug.current = currentSlug;
    if (window.location.hash) return;
    const h = articleRef.current?.querySelector<HTMLElement>('h2');
    if (h) {
      h.tabIndex = -1;
      h.focus({ preventScroll: true });
    }
  }, [currentSlug]);
  const announce = resolved.kind === 'page' ? resolved.page.title : resolved.kind === 'missing' ? 'Page not found' : '';

  const actions: WikiActions = useMemo(
    () => ({
      hrefFor: (slug, anchor) => hrefFor('docs', { wiki: slug }) + (anchor ? `#${anchor}` : ''),
      openGuide: (slug, anchor) => {
        if (slug === currentSlug && anchor) {
          history.replaceState(null, '', `${window.location.search}#${anchor}`);
          scrollToId(anchor);
          return;
        }
        navigate(hrefFor('docs', { wiki: slug }) + (anchor ? `#${anchor}` : ''));
        if (!anchor) window.scrollTo({ top: 0 });
      },
      jumpTo: (anchor) => {
        history.replaceState(null, '', `${window.location.search}#${anchor}`);
        scrollToId(anchor);
      },
    }),
    [currentSlug],
  );

  return (
    <div className="page dc">
      <header className="t-head">
        <div className="dc-head-text">
          <h1 className="t-title">Docs</h1>
          <p className="t-sub">{docsLead(count)}</p>
        </div>
        <nav className="dc-head-links" aria-label="Help links">
          <a className="k-btn k-btn-ghost k-btn-small" href={MODRINTH} target="_blank" rel="noopener noreferrer">
            Modrinth
          </a>
          <a className="k-btn k-btn-ghost k-btn-small" href={GITHUB} target="_blank" rel="noopener noreferrer">
            GitHub
          </a>
        </nav>
      </header>

      {count === 0 ? (
        <Panel>
          <EmptyState title="Could not load help">The guides did not come with this build. Reinstall the WatchTower jar and try again.</EmptyState>
        </Panel>
      ) : (
        <>
          <div className="dc-cols">
            <aside className="dc-list" aria-label="Guides">
              <label className="dc-search">
                <span className="sr-only">Search guides</span>
                <input
                  type="search"
                  value={query}
                  placeholder="Search guides"
                  autoComplete="off"
                  onChange={(e) => setQuery(e.target.value)}
                />
              </label>
              <p className="dc-list-count" aria-live="polite">
                {shownCount} {shownCount === 1 ? 'guide' : 'guides'}
              </p>
              {groups.length === 0 ? (
                <p className="dc-none">No guides match that search.</p>
              ) : (
                groups.map((g) => (
                  <section key={g.id} className="dc-group" aria-labelledby={`dc-g-${g.id}`}>
                    <h2 id={`dc-g-${g.id}`} className="dc-group-h">{g.label}</h2>
                    <ul>
                      {g.pages.map((p) => (
                        <li key={p.slug}>
                          <a
                            className="dc-item"
                            href={hrefFor('docs', { wiki: p.slug })}
                            aria-current={p.slug === currentSlug ? 'page' : undefined}
                            onClick={(e) => {
                              if (e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
                              e.preventDefault();
                              actions.openGuide(p.slug, null);
                            }}
                          >
                            {p.title}
                          </a>
                        </li>
                      ))}
                    </ul>
                  </section>
                ))
              )}
            </aside>

            <article className="dc-article" ref={articleRef}>
              <p className="sr-only" role="status">{announce}</p>
              {resolved.kind === 'missing' ? (
                <Panel>
                  <EmptyState
                    title="Page not found"
                    action={
                      <Link className="k-btn k-btn-ghost k-btn-small" href={hrefFor('docs', { wiki: 'Home' })}>
                        Back to the start
                      </Link>
                    }
                  >
                    No guide is called {resolved.slug}.
                  </EmptyState>
                </Panel>
              ) : resolved.kind === 'page' ? (
                <Panel level={2} title={resolved.page.title}>
                  <div key={resolved.page.slug} className="dc-body">
                    <WikiBlocks blocks={blocks} actions={actions} />
                  </div>
                </Panel>
              ) : null}
            </article>
          </div>
        </>
      )}
    </div>
  );
}
