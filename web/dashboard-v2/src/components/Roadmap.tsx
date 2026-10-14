import { ExternalLink } from 'lucide-react';
import { DeskPage } from './layout/DeskPage';
import { PageHeader } from './PageHero';
import { Plate } from './Plate';
import { ROADMAP } from '@/roadmap/content.js';

function isRoadmapEmpty(): boolean {
  return (
    ROADMAP.worksToday.length === 0 &&
    ROADMAP.comingNext.every((g) => g.items.length === 0 && g.note == null) &&
    ROADMAP.later.length === 0
  );
}

function hasComingNextContent(group: (typeof ROADMAP.comingNext)[number]): boolean {
  return group.items.length > 0 || group.note != null;
}

export function Roadmap() {
  const empty = isRoadmapEmpty();

  const introGroup = ROADMAP.comingNext[0];
  const showIntro =
    introGroup != null &&
    introGroup.items.length === 0 &&
    introGroup.note == null &&
    introGroup.theme.length > 0;

  const comingNextGroups = ROADMAP.comingNext.filter((group, index) => {
    if (index === 0 && showIntro) return false;
    return hasComingNextContent(group);
  });

  return (
    <DeskPage>
      <PageHeader
        group="System"
        title="Roadmap"
        sub="What WatchTower does today, what's next, and what we are not."
        aside={
          <div className="flex flex-wrap items-center justify-end gap-2">
            <a
              href="https://github.com/djinnbanter/WatchTower/blob/main/docs/ROADMAP.md"
              target="_blank"
              rel="noreferrer"
              className="inline-flex items-center gap-1 font-mono text-xs text-muted-foreground hover:text-foreground"
            >
              GitHub roadmap <ExternalLink size={12} />
            </a>
            <a
              href="https://github.com/djinnbanter/WatchTower/blob/main/CHANGELOG.md"
              target="_blank"
              rel="noreferrer"
              className="inline-flex items-center gap-1 font-mono text-xs text-muted-foreground hover:text-foreground"
            >
              Changelog <ExternalLink size={12} />
            </a>
          </div>
        }
      />

      {empty ? (
        <Plate className="p-6 text-center font-mono text-xs text-muted-foreground bg-[color:var(--wt-bg1)]">
          Could not load roadmap
        </Plate>
      ) : (
        <div className="space-y-6">
          {ROADMAP.howToRead.length > 0 ? (
            <div className="flex flex-wrap gap-x-4 gap-y-1 font-mono text-[0.65rem] text-muted-foreground">
              {ROADMAP.howToRead.map((row) => (
                <span key={row.section}>
                  <span className="font-semibold text-foreground">{row.section}</span>
                  {' — '}
                  {row.meaning}
                </span>
              ))}
            </div>
          ) : null}

          <section aria-labelledby="works-today-heading" className="space-y-3">
            <div className="flex items-center gap-2 border-b border-border pb-2">
              <h2
                id="works-today-heading"
                className="wt-display text-sm font-semibold text-foreground tracking-tight"
              >
                Works today
              </h2>
            </div>
            <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4">
              {ROADMAP.worksToday.map((item) => (
                <Plate
                  key={item.title}
                  className="p-3.5 flex flex-col justify-between bg-[color:var(--wt-bg1)]"
                >
                  <div>
                    <h3 className="font-heading text-xs font-semibold text-foreground">{item.title}</h3>
                    <p className="mt-1 font-mono text-xs text-muted-foreground leading-relaxed">
                      {item.body}
                    </p>
                  </div>
                </Plate>
              ))}
            </div>
          </section>

          <section aria-labelledby="coming-next-heading" className="space-y-3">
            <div className="flex items-center gap-2 border-b border-border pb-2">
              <h2
                id="coming-next-heading"
                className="wt-display text-sm font-semibold text-foreground tracking-tight"
              >
                Coming next
              </h2>
            </div>
            {showIntro ? (
              <p className="max-w-[75ch] font-mono text-xs text-muted-foreground leading-relaxed">
                {introGroup.theme}
              </p>
            ) : null}
            <div className="grid grid-cols-1 gap-4 md:grid-cols-2">
              {comingNextGroups.map((group) => (
                <Plate key={group.theme} className="p-4 space-y-3 bg-[color:var(--wt-bg1)]">
                  <span className="wt-meta text-primary font-semibold">{group.theme}</span>
                  {group.note ? (
                    <p className="font-mono text-xs text-muted-foreground leading-relaxed">{group.note}</p>
                  ) : null}
                  {group.items.length > 0 ? (
                    <div className="space-y-2">
                      {group.items.map((item) => (
                        <div
                          key={item.title}
                          className="border border-[color:var(--wt-line)] p-3 bg-[color:var(--wt-bg0)] font-mono text-xs"
                        >
                          <span className="font-semibold text-foreground">{item.title}</span>
                          <p className="mt-1 text-[0.7rem] text-muted-foreground leading-relaxed">
                            {item.body}
                          </p>
                        </div>
                      ))}
                    </div>
                  ) : null}
                </Plate>
              ))}
            </div>
          </section>

          <section aria-labelledby="later-heading" className="space-y-3">
            <div className="flex items-center gap-2 border-b border-border pb-2">
              <h2
                id="later-heading"
                className="wt-display text-sm font-semibold text-foreground tracking-tight"
              >
                Later
              </h2>
            </div>
            {ROADMAP.laterLead ? (
              <p className="font-mono text-xs text-muted-foreground leading-relaxed">{ROADMAP.laterLead}</p>
            ) : null}
            {ROADMAP.laterBetsLead ? (
              <p className="font-mono text-xs text-muted-foreground leading-relaxed">{ROADMAP.laterBetsLead}</p>
            ) : null}
            <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2 lg:grid-cols-4">
              {ROADMAP.later.map((item) => (
                <Plate key={item.title} className="p-3.5 bg-[color:var(--wt-bg1)]">
                  <h3 className="font-heading text-xs font-semibold text-foreground">{item.title}</h3>
                  <p className="mt-1 font-mono text-xs text-muted-foreground leading-relaxed">{item.body}</p>
                </Plate>
              ))}
            </div>
          </section>

          <section aria-labelledby="not-our-job-heading" className="space-y-3">
            <div className="flex items-center gap-2 border-b border-border pb-2">
              <h2
                id="not-our-job-heading"
                className="wt-display text-sm font-semibold text-destructive tracking-tight"
              >
                Not our job
              </h2>
            </div>
            <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
              {ROADMAP.notOurJob.map((row) => (
                <Plate
                  key={row.weDont}
                  className="p-4 bg-[color:var(--wt-bg1)] border border-[color:var(--wt-line)]"
                >
                  <h3 className="font-heading text-xs font-semibold text-foreground">{row.weDont}</h3>
                  <p className="mt-1.5 font-mono text-xs text-muted-foreground leading-relaxed">
                    {row.useInstead}
                  </p>
                </Plate>
              ))}
            </div>
          </section>

          <section aria-labelledby="promises-heading" className="space-y-3">
            <div className="flex items-center gap-2 border-b border-border pb-2">
              <h2
                id="promises-heading"
                className="wt-display text-sm font-semibold text-foreground tracking-tight"
              >
                Promises
              </h2>
            </div>
            <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2 lg:grid-cols-4">
              {ROADMAP.promises.map((item) => (
                <Plate key={item.title} className="p-3.5 bg-[color:var(--wt-bg1)]">
                  <h3 className="font-heading text-xs font-semibold text-foreground">{item.title}</h3>
                  <p className="mt-1 font-mono text-xs text-muted-foreground leading-relaxed">{item.body}</p>
                </Plate>
              ))}
            </div>
          </section>
        </div>
      )}
    </DeskPage>
  );
}
