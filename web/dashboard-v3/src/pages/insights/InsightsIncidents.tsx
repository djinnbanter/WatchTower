import { Link } from 'wouter';
import { hrefFor } from '../../app/pages';
import { EmptyState } from '../../kit/States';
import { Card, KpiBand, WordTag } from './Card';
import { incidentBand, lagTag } from './boardTabs';
import type { InsightsViewModel } from './view';

type Props = { vm: InsightsViewModel; generatedAt: string };

/** DeskInsights Incidents tab: band, what happened, lag stretches, slow ticks with nobody on. */
export function InsightsIncidents({ vm, generatedAt }: Props) {
  const { stickyLag, outliers, relatedEvents } = vm.incidents;
  const crashes = relatedEvents
    .filter((e) => e.type === 'crash_report')
    .map((e) => ({ whenLabel: e.whenLabel, detail: e.detail }));
  const band = incidentBand(stickyLag, generatedAt, crashes);

  return (
    <div className="in-stack">
      <KpiBand items={band} size="small" label="Incident summary" />

      <Card title="What happened, newest first" note="Crashes, restarts, changes and Spark">
        {relatedEvents.length === 0 ? (
          <EmptyState title="Nothing happened in this window" />
        ) : (
          <ol className="in-tl">
            {relatedEvents.map((e) => (
              <li key={`${e.ts}-${e.type}`}>
                <span className="in-when">{e.whenLabel}</span>
                <span>
                  <strong>{e.title}</strong> <span className="in-mute">{e.detail}</span>
                </span>
                <span>{e.href && e.linkLabel ? <Link href={e.href} className="in-link">{e.linkLabel}</Link> : null}</span>
              </li>
            ))}
          </ol>
        )}
      </Card>

      <Card
        title="Lag stretches"
        note="Tick time over budget for minutes at a time"
        aside={stickyLag.length > 0 ? <WordTag tone="needs">{`${stickyLag.length} in this window`}</WordTag> : undefined}
      >
        {stickyLag.length === 0 ? (
          <EmptyState title="No sustained lag stretches in this window" />
        ) : (
          <>
            <p className="in-note-line">{`Times when tick time stayed over the ${vm.msptBudget} ms budget for more than a few minutes.`}</p>
            <ul className="in-ep">
              {stickyLag.map((s) => {
                const tag = lagTag(s.endedAt, generatedAt);
                return (
                  <li key={s.startedAt}>
                    <span>
                      <strong>{s.whenLabel.split(' to ')[0]}</strong>
                      <span className="in-facts">{tag.text === 'Still going' ? `${s.durationText} so far` : s.durationText}</span>
                    </span>
                    <span>
                      <span className="in-block">{s.narrative}</span>
                      <span className="in-facts">{s.peakMsptText}</span>
                      {tag.tone === 'needs' ? (
                        <Link href={hrefFor('issues')} className="in-link">Open it in Issues</Link>
                      ) : null}
                    </span>
                    <WordTag tone={tag.tone}>{tag.text}</WordTag>
                  </li>
                );
              })}
            </ul>
          </>
        )}
      </Card>

      <Card
        title="Slow ticks with almost nobody on"
        note={outliers[0] ? `${outliers[0].whenLabel}, the newest one` : 'Quiet-hour lag points at farms, chunk loaders, or backups'}
      >
        {outliers.length === 0 ? (
          <EmptyState title="No quiet-hour slow ticks recorded" />
        ) : (
          <>
            <p className="in-note-line">Lag without players usually points at a farm, a chunk loader or a job running in the background.</p>
            <ul className="in-ep in-ep-2">
              {outliers.map((o) => (
                <li key={o.ts}>
                  <strong>{o.whenLabel}</strong>
                  <span>
                    <span className="in-block">{o.reason}</span>
                    <span className="in-facts">{`${o.playersText} · ${o.msptText} · ${o.memText}`}</span>
                  </span>
                </li>
              ))}
            </ul>
          </>
        )}
      </Card>
    </div>
  );
}
