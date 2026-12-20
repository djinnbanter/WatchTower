import { Link } from 'wouter';
import type { ReactNode } from 'react';
import { SegmentBar, TickBars } from '../../kit/charts/boardCharts';
import { fmtNum } from '../../kit/charts/boardChartsView';
import { Tag } from '../../kit/Tag';
import type {
  BackupsCard,
  CardTile,
  LastStartCard,
  PregenCard,
  StorageCard,
  ThisWeekCard,
} from './view';

// DeskOverview "Everything else". Each card is self contained, with its own heading, so the phone page can reorder them.

function Card({
  label,
  title,
  watch,
  status,
  sub,
  wide,
  className,
  children,
  href,
  link,
}: {
  label: string;
  title: string;
  watch?: boolean;
  /** A word at the right of the head, in its own tone. Takes the place of the Watch tag. */
  status?: { word: string; tone: 'neutral' | 'needs' | 'serious' };
  sub?: string | null;
  wide?: boolean;
  className?: string;
  children: ReactNode;
  href: string;
  link: string;
}) {
  return (
    <section aria-label={label} className={`ov-card${wide ? ' ov-card-wide' : ''}${className ? ` ${className}` : ''}`}>
      <div className="ov-card-head">
        <h3 className="ov-card-title">{title}</h3>
        {status ? <span className={`ov-status ov-status-${status.tone}`}>{status.word}</span> : watch ? <Tag tone="needs">Watch</Tag> : null}
      </div>
      {sub ? <p className="ov-card-sub">{sub}</p> : null}
      {children}
      <p className="ov-card-foot">
        <Link href={href} className="ov-card-link">
          {link}
        </Link>
      </p>
    </section>
  );
}

function Tile({ label, value, note, tone, big }: { label: string; value: string; note?: string; tone?: CardTile['tone']; big?: boolean }) {
  return (
    <div className={`ov-tile${tone ? ` ov-tile-${tone}` : ''}`}>
      <p className="ov-tile-k">{label}</p>
      <p className={`ov-tile-v${big ? ' ov-tile-v-big' : ''}`}>{value}</p>
      {note ? <p className="ov-tile-n">{note}</p> : null}
    </div>
  );
}

export function StorageSection({ card }: { card: StorageCard }) {
  const pct = card.diskUsePct;
  return (
    <Card label="Storage" title="Storage" watch={card.watch} sub={card.sub} href={card.href} link="Open Storage">
      <div className="ov-tiles ov-tiles-storage">
        <Tile
          label="Disk used"
          value={pct !== null ? `${Math.round(pct)}%` : 'Not reported'}
          note={card.totalGb !== null ? `of ${fmtNum(card.totalGb)} GB` : undefined}
          big
        />
        <Tile label="Free" value={card.freeGb !== null ? `${Math.round(card.freeGb)} GB` : 'Not reported'} note="on the server disk" />
        {card.runwayText ? <Tile label="Runway" value={card.runwayText} note="at today's rate" /> : null}
      </div>
      {card.bar ? (
        <div className="ov-disk">
          <p className="ov-cap">{card.bar.caption}</p>
          <SegmentBar segments={card.bar.segments} unit="GB" aria={card.bar.aria} />
        </div>
      ) : card.dimensions.length > 0 ? (
        <ul className="ov-dims">
          {card.dimensions.map((d) => (
            <li key={d.id}>
              <span>{d.label}</span>
              <span className="ov-mono">{d.gb.toFixed(1)} GB</span>
            </li>
          ))}
        </ul>
      ) : null}
    </Card>
  );
}

export function LastStartSection({ card }: { card: LastStartCard }) {
  return (
    <Card label="Last start" title="Last start" watch={card.watch} sub={card.sub} href={card.href} link="Open Startup">
      <div className="ov-tiles">
        <Tile label="Took" value={card.took.value} note={card.took.note} />
        {card.change ? <Tile label="Change" value={card.change.value} note={card.change.note} /> : null}
        {card.slowestTile ? <Tile label="Slowest step" value={card.slowestTile.value} note={card.slowestTile.note} /> : null}
      </div>
      {card.bar ? (
        <div>
          <p className="ov-cap ov-cap-tight">{card.bar.caption}</p>
          <SegmentBar segments={card.bar.segments} unit="s" aria={card.bar.aria} />
        </div>
      ) : null}
    </Card>
  );
}

export function BackupsSection({ card }: { card: BackupsCard }) {
  return (
    <Card
      label="Backups"
      title="Backups"
      status={{ word: card.word, tone: card.tone }}
      href={card.href}
      link="Open Backups"
      className="ov-card-backups"
    >
      <p className="ov-bk-answer">{card.answer}</p>
      {card.big ? (
        <p className={`ov-bk-big${card.big.serious ? ' ov-bk-big-serious' : ''}`}>
          {card.big.value} <span className="ov-bk-unit">{card.big.unit}</span>
        </p>
      ) : null}
      {card.strip ? (
        <div>
          <div className="ov-bk-cap">
            <span>Last 14 days</span>
            <span>{card.strip.count}</span>
          </div>
          <ol aria-label={card.strip.aria} className="ov-bk-strip">
            {card.strip.cells.map((c) => (
              <li
                key={c.key}
                className={`ov-bk-cell ov-bk-cell-${c.state}${c.today ? ' ov-bk-cell-today' : ''}`}
                aria-label={c.aria}
                tabIndex={c.tip ? 0 : undefined}
                data-tip={c.tip || undefined}
              />
            ))}
          </ol>
          <div aria-hidden="true" className="ov-bk-axis">
            <span>{card.strip.from}</span>
            <span>Today</span>
          </div>
        </div>
      ) : null}
      <p className="ov-bk-detail">{card.detail}</p>
    </Card>
  );
}

export function PregenSection({ card }: { card: PregenCard }) {
  return (
    <Card label="Pregen jobs" title="Pregen jobs" watch={card.watch} sub={card.sub} href={card.href} link="Open Live">
      <div className="ov-tiles">
        <Tile label="Running" value={String(card.running)} note={card.running === 1 ? 'job' : 'jobs'} />
        {card.nextDone ? <Tile label="Next done" value={card.nextDone.value} note={card.nextDone.note} /> : null}
        {card.allDone ? <Tile label="All done" value={card.allDone.value} note={card.allDone.note} /> : null}
      </div>
      <div className="ov-jobs">
        {card.jobs.map((j) => (
          <div key={j.id} className="ov-job">
            <div className="ov-job-top">
              <p className="ov-job-name">
                <span className="ov-job-label">{j.label}</span> <span className="ov-job-dim">{j.dim}</span>
              </p>
              <span className="ov-job-pct">{j.pctText}</span>
            </div>
            <div role="img" aria-label={j.aria} className="ov-job-track">
              <div className={`ov-job-fill ov-job-fill-${j.barTone} bc-growx`} style={{ width: `${Math.min(100, Math.max(0, j.pct ?? 0))}%` }} />
            </div>
            <p className="ov-job-eta">{j.etaText}</p>
          </div>
        ))}
      </div>
      <p className="ov-card-note">
        {card.jobs.length === 1 ? 'This job runs' : 'Both jobs run'} in the background and finish on their own.
      </p>
    </Card>
  );
}

export function ThisWeekSection({ card }: { card: ThisWeekCard }) {
  const chart = card.chart;
  const points = chart ? chart.days.map((d) => ({ label: d.day, value: d.ms, ...(d.mark ? { mark: d.mark } : {}), ...(d.flag ? { flag: d.flag } : {}) })) : [];
  return (
    <Card
      label="This week"
      title="This week"
      status={{ word: card.statusWord, tone: card.tone === 'ok' ? 'neutral' : card.tone }}
      sub={card.verdict}
      wide
      href={card.href}
      link={card.link}
    >
      <div className={`ov-week${chart ? '' : ' ov-week-solo'}`}>
        <div className="ov-week-tiles">
          {card.stats.map((t) => (
            <Tile key={t.label} label={t.label} value={t.value} note={t.note} tone={t.tone} />
          ))}
        </div>
        {chart ? (
          <div>
            <p className="ov-cap ov-cap-tight">{chart.caption}</p>
            <TickBars points={points} label={chart.label} budget={chart.showBudget ? chart.budget : undefined} />
          </div>
        ) : card.historyNote ? (
          <p className="ov-cap" role="note">{card.historyNote}</p>
        ) : null}
      </div>
    </Card>
  );
}
