import { useQuery } from '@tanstack/react-query';
import { getJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import type { WireSamples } from '../../api/wire.gen';
import { useFirstDraw } from '../../kit/charts/frame';
import {
  crashTimeline,
  hostMemoryAt,
  occurrenceList,
  repeatView,
  type ActivityEventLite,
  type DaySeg,
  type HistoryDay,
  type HostMemory,
  type RepeatView,
  type Timeline,
  type TimelineLegend,
} from './board';
import type { CrashGroupCard } from './view';

const fill = (t: string) => ({ background: `var(--${t})` });
const grow = (animate: boolean, i: number) => ({
  className: animate ? ' cr-v-grow' : '',
  delay: animate ? `${i * 80}ms` : undefined,
});

function Legend({ items }: { items: TimelineLegend[] }) {
  return (
    <ul className="cr-v-legend">
      {items.map((l) => (
        <li key={l.label}>
          <span aria-hidden="true" className="cr-v-key" style={fill(l.tone)} />
          <span className="cr-v-legend-name">{l.label}</span>
        </li>
      ))}
    </ul>
  );
}

function Head({ title, sub }: { title: string; sub: string }) {
  return (
    <div className="cr-v-head">
      <p className="cr-v-title">{title}</p>
      <p className="cr-v-sub">{sub}</p>
    </div>
  );
}

export function TimelineBlock({ tl }: { tl: Timeline }) {
  const { animate, onEnd } = useFirstDraw(tl.parts);
  return (
    <figure className="cr-v">
      <Head title={tl.title} sub={tl.sub} />
      <div className="cr-v-bar" role="img" aria-label={tl.aria}>
        {tl.parts.map((p, i) => {
          const g = grow(animate, i);
          return (
            <span
              key={`${i}-${p.label}`}
              className={`cr-v-seg${g.className}`}
              style={{ ...fill(p.tone), flex: `${p.minutes} 1 0`, animationDelay: g.delay }}
              onAnimationEnd={i === tl.parts.length - 1 ? onEnd : undefined}
            />
          );
        })}
      </div>
      <div className="cr-v-ticks" aria-hidden="true">
        {tl.parts.map((p, i) => (
          <span key={`${i}-${p.label}`} className="cr-v-tick" style={{ flex: `${p.minutes} 1 0` }}>
            {p.label}
          </span>
        ))}
        <span className="cr-v-tick-end">{tl.endLabel}</span>
      </div>
      <Legend items={tl.legend} />
    </figure>
  );
}

export function HostMemoryBlock({ hm }: { hm: HostMemory }) {
  const { animate, onEnd } = useFirstDraw(hm.segments);
  return (
    <figure className="cr-v">
      <Head title={hm.title} sub={hm.sub} />
      <div className="cr-v-bar" role="img" aria-label={hm.aria}>
        {hm.segments.map((s, i) => {
          const g = grow(animate, i);
          return (
            <span
              key={s.label}
              className={`cr-v-seg${s.tone === 'faint' ? ' cr-v-seg-open' : ''}${g.className}`}
              style={{ ...(s.tone === 'faint' ? undefined : fill(s.tone)), flex: `${s.value} 1 0`, animationDelay: g.delay }}
              onAnimationEnd={i === hm.segments.length - 1 ? onEnd : undefined}
            />
          );
        })}
      </div>
      <ul className="cr-v-legend">
        {hm.segments.map((s) => (
          <li key={s.label}>
            <span
              aria-hidden="true"
              className={`cr-v-key${s.tone === 'faint' ? ' cr-v-key-open' : ''}`}
              style={s.tone === 'faint' ? undefined : fill(s.tone)}
            />
            <span className="cr-v-legend-name">{s.label}</span>
            <span className="cr-v-legend-val">{`${Number.isInteger(s.value) ? s.value : s.value.toFixed(1)} GB`}</span>
          </li>
        ))}
      </ul>
    </figure>
  );
}

export function RepeatBlock({ rv }: { rv: RepeatView }) {
  const { animate, onEnd } = useFirstDraw(rv.markers);
  return (
    <figure className="cr-v">
      <Head title={rv.title} sub={rv.sub} />
      <div className="cr-v-bar cr-v-rep" role="img" aria-label={rv.aria}>
        {rv.markers.map((m, i) => (
          <span
            key={`${i}-${m.pct}`}
            className={`cr-v-mark${animate ? ' cr-v-fade' : ''}`}
            style={{ left: `${m.pct}%`, animationDelay: animate ? `${i * 120}ms` : undefined }}
            onAnimationEnd={i === rv.markers.length - 1 ? onEnd : undefined}
          />
        ))}
      </div>
      <div className="cr-v-reprow" aria-hidden="true">
        {rv.markers.map((m, i) =>
          m.label ? (
            <span key={`${i}-${m.label}`} className="cr-v-replabel" style={{ left: `${m.pct}%` }}>
              {m.label}
            </span>
          ) : null,
        )}
        <span className="cr-v-tick-end">{rv.endLabel}</span>
      </div>
      <Legend items={rv.legend} />
    </figure>
  );
}

const SEG_CLASS: Record<DaySeg, string> = {
  open: 'cr-hc-blk cr-hc-open',
  reviewed: 'cr-hc-blk cr-hc-done',
  dim: 'cr-hc-blk cr-hc-dim',
};

export function HistoryChart({ days, aria }: { days: HistoryDay[]; aria: string }) {
  const filled = days.filter((d) => d.segs.length > 0);
  const { animate, onEnd } = useFirstDraw(filled);
  const lastFilled = filled[filled.length - 1];
  return (
    <div className="cr-hc">
      <div className="cr-hc-plot" role="img" aria-label={aria}>
        {days.map((d) => (
          <div key={d.key} className={d.today ? 'cr-hc-col cr-hc-today' : 'cr-hc-col'}>
            {d.segs.map((s, i) => (
              <span
                key={i}
                className={`${SEG_CLASS[s]}${animate ? ' cr-hc-grow' : ''}`}
                style={{ animationDelay: animate ? `${i * 60}ms` : undefined }}
                onAnimationEnd={d === lastFilled && i === d.segs.length - 1 ? onEnd : undefined}
              />
            ))}
          </div>
        ))}
      </div>
      <div className="cr-hc-labels" aria-hidden="true">
        {days.map((d) => (
          <span key={d.key} className="cr-hc-lab">
            {d.label}
          </span>
        ))}
      </div>
      <ul className="cr-v-legend">
        <li>
          <span aria-hidden="true" className="cr-v-key cr-hc-open" />
          <span className="cr-v-legend-name">Still needs you</span>
        </li>
        <li>
          <span aria-hidden="true" className="cr-v-key cr-hc-done" />
          <span className="cr-v-legend-name">Reviewed</span>
        </li>
      </ul>
    </div>
  );
}

/**
 * The board visual for one crash group. Host memory for kills, the repeat line when the same
 * fingerprint happened again, otherwise the timeline of the lead occurrence. A failed start
 * has no phase field on the server, so nothing is drawn (see startPathWaits).
 */
export function CrashVisual({
  card,
  events,
  now,
  tz,
  enabled = true,
}: {
  card: CrashGroupCard;
  events: ReadonlyArray<ActivityEventLite>;
  now: number;
  tz: string;
  enabled?: boolean;
}) {
  const occ = occurrenceList(card, events);
  const lead = occ.find((o) => o.file === card.leadFile) ?? occ[0];
  const killed = card.tag === 'Killed';
  const minutes = lead ? Math.min(10080, Math.max(60, Math.ceil((now - lead.ms) / 60000) + 30)) : 60;
  const samplesQ = useQuery({
    queryKey: KEYS.samples(minutes, 420),
    queryFn: () => getJson<WireSamples>('/api/samples', { minutes: String(minutes), max_points: '420' }),
    enabled: enabled && killed && Boolean(lead),
    retry: false,
  });
  if (!lead) return null;
  if (killed) {
    const hm = hostMemoryAt(samplesQ.data, lead.ms, tz);
    return hm ? <HostMemoryBlock hm={hm} /> : null;
  }
  if (card.tag === 'Start') {
    // NEEDS DATA: no server field for the phase a start stopped at (board.ts startPathWaits).
    return null;
  }
  const rv = repeatView(card, occ, now, tz);
  if (rv) return <RepeatBlock rv={rv} />;
  const tl = crashTimeline({ crashMs: lead.ms, backMs: lead.backMs, watchdogMs: lead.watchdogMs, tz });
  return tl ? <TimelineBlock tl={tl} /> : null;
}
