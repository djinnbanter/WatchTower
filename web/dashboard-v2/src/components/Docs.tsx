import { useEffect, useMemo, useState } from 'react';
import { DeskPage } from './layout/DeskPage';
import { PageHeader } from './PageHero';
import { Plate } from './Plate';
import { MetaButton } from '@/components/ui/desk';
import { Search, ChevronRight, FileText, ExternalLink } from 'lucide-react';
import { cn } from '@/lib/utils';
import { WIKI } from '../wiki/content.js';
import { renderMarkdown } from '@/wiki/render';
import { getRoute, subscribeRoute } from '@/app/router';
import { useNav } from '../nav';
import '@/features/docs/docs.css';

const pageCount = Object.keys(WIKI.pages).length;

export function Docs() {
  const { params, setRoute } = useNav();
  const wikiParam = params.wiki;

  useEffect(() => {
    const unsubscribe = subscribeRoute(() => {
      const w = getRoute().wiki;
      if (w) setRoute({ tab: 'docs', wiki: w }, true);
    });
    return () => {
      unsubscribe();
    };
  }, [setRoute]);

  const [search, setSearch] = useState('');
  const [selectedCategory, setSelectedCategory] = useState<string | null>(null);

  const missingRequested =
    typeof wikiParam === 'string' && wikiParam.length > 0 && !WIKI.pages[wikiParam];

  const defaultSlug = WIKI.pages.Home ? 'Home' : Object.keys(WIKI.pages)[0];
  const currentSlug = missingRequested
    ? null
    : wikiParam && WIKI.pages[wikiParam]
      ? wikiParam
      : defaultSlug;
  const currentPage = currentSlug ? WIKI.pages[currentSlug] : undefined;

  const selectPage = (slug: string) => {
    setRoute({ tab: 'docs', wiki: slug });
  };

  const filteredPages = useMemo(() => {
    let pages = Object.values(WIKI.pages);
    if (selectedCategory) {
      const cat = WIKI.nav.find((c) => c.id === selectedCategory);
      if (cat) {
        const slugs = new Set(cat.pages.map((p) => p.slug));
        pages = pages.filter((p) => slugs.has(p.slug));
      }
    }
    const q = search.trim().toLowerCase();
    if (q) {
      pages = pages.filter(
        (p) => p.title.toLowerCase().includes(q) || p.markdown.toLowerCase().includes(q),
      );
    }
    return pages;
  }, [selectedCategory, search]);

  const sub =
    pageCount === 0
      ? 'No guides bundled'
      : `${pageCount} guide${pageCount === 1 ? '' : 's'} bundled in the jar`;

  return (
    <DeskPage>
      <PageHeader
        group="System"
        title="Help Center"
        sub={sub}
        aside={
          <div className="flex flex-wrap items-center justify-end gap-2">
            <MetaButton
              type="button"
              onClick={() => selectPage('Health-Reports')}
              className="text-xs"
            >
              Health reports
            </MetaButton>
            <a
              href="https://modrinth.com/mod/watchtower"
              target="_blank"
              rel="noreferrer"
              className="inline-flex items-center gap-1 font-mono text-xs text-muted-foreground hover:text-foreground"
            >
              Modrinth <ExternalLink size={12} />
            </a>
            <a
              href="https://github.com/djinnbanter/WatchTower"
              target="_blank"
              rel="noreferrer"
              className="inline-flex items-center gap-1 font-mono text-xs text-muted-foreground hover:text-foreground"
            >
              GitHub <ExternalLink size={12} />
            </a>
          </div>
        }
      />

      {pageCount === 0 ? (
        <Plate className="p-6 text-center font-mono text-xs text-muted-foreground bg-[color:var(--wt-bg1)]">
          Could not load help
        </Plate>
      ) : (
        <>
          <div className="flex flex-wrap items-center justify-between gap-2 border-b border-border pb-3">
            <div className="flex flex-wrap items-center gap-1">
              <MetaButton
                type="button"
                onClick={() => setSelectedCategory(null)}
                className={cn(
                  'text-xs py-1 px-2.5 transition-colors',
                  selectedCategory === null
                    ? 'border-primary bg-[color:var(--wt-accent-soft)] text-primary font-semibold'
                    : 'text-muted-foreground hover:text-foreground',
                )}
              >
                All Topics ({pageCount})
              </MetaButton>
              {WIKI.nav.map((cat) => (
                <MetaButton
                  key={cat.id}
                  type="button"
                  onClick={() => setSelectedCategory(cat.id)}
                  className={cn(
                    'text-xs py-1 px-2.5 transition-colors',
                    selectedCategory === cat.id
                      ? 'border-primary bg-[color:var(--wt-accent-soft)] text-primary font-semibold'
                      : 'text-muted-foreground hover:text-foreground',
                  )}
                >
                  {cat.label} ({cat.pages.length})
                </MetaButton>
              ))}
            </div>

            <div className="relative">
              <Search
                size={14}
                className="absolute left-2.5 top-1/2 -translate-y-1/2 text-muted-foreground"
              />
              <input
                type="text"
                placeholder="Search guides…"
                value={search}
                onChange={(e) => setSearch(e.target.value)}
                className="h-8 w-60 border border-border bg-[color:var(--wt-bg1)] pl-8 pr-3 font-mono text-xs text-foreground placeholder:text-muted-foreground focus:border-primary focus:outline-none"
              />
            </div>
          </div>

          <div className="grid grid-cols-1 gap-4 lg:grid-cols-4">
            <div className="space-y-2 lg:col-span-1">
              <span className="wt-meta text-xs text-muted-foreground">
                {filteredPages.length} {filteredPages.length === 1 ? 'guide' : 'guides'}
              </span>
              <Plate className="divide-y divide-border overflow-hidden bg-[color:var(--wt-bg1)]">
                {filteredPages.length === 0 ? (
                  <p className="p-4 font-mono text-xs text-muted-foreground">No matching guides.</p>
                ) : (
                  filteredPages.map((page) => (
                    <button
                      key={page.slug}
                      type="button"
                      onClick={() => selectPage(page.slug)}
                      className={cn(
                        'w-full p-2.5 text-left font-mono text-xs transition-colors flex items-center justify-between cursor-pointer',
                        currentSlug === page.slug
                          ? 'bg-[color:var(--wt-bg2)] font-semibold text-foreground'
                          : 'hover:bg-[color:var(--wt-bg0)] text-muted-foreground',
                      )}
                    >
                      <div className="flex items-center gap-2 truncate">
                        <FileText size={13} className="shrink-0" />
                        <span className="truncate">{page.title}</span>
                      </div>
                      <ChevronRight size={12} className="shrink-0 opacity-50" />
                    </button>
                  ))
                )}
              </Plate>
            </div>

            <div className="lg:col-span-3">
              {missingRequested ? (
                <Plate powerBeam className="p-6 space-y-3 bg-[color:var(--wt-bg1)]">
                  <h2 className="font-heading text-xl font-bold text-foreground">Page not found</h2>
                  <p className="font-mono text-xs text-muted-foreground">
                    No guide matches <code className="text-foreground">{wikiParam}</code>.
                  </p>
                </Plate>
              ) : currentPage ? (
                <Plate powerBeam className="p-6 space-y-4 bg-[color:var(--wt-bg1)]">
                  <div key={currentPage.slug} className="space-y-4 wt-tab-enter">
                    <div className="border-b border-border pb-3">
                      <h2 className="font-heading text-xl font-bold text-foreground">
                        {currentPage.title}
                      </h2>
                    </div>
                    <div className="wiki-content space-y-3">
                      {renderMarkdown(currentPage.markdown)}
                    </div>
                  </div>
                </Plate>
              ) : null}
            </div>
          </div>
        </>
      )}
    </DeskPage>
  );
}
