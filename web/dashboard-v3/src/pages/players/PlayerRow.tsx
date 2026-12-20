import { useMemo } from 'react';
import { Disclosure } from '../../kit/Disclosure';
import { Meter } from '../../kit/Meter';
import { Vital } from '../../kit/Vital';
import { Tag } from '../../kit/Tag';
import { Chev } from './Chev';
import { CantJoin } from './CantJoin';
import { PlayerHead } from './PlayerHead';
import { WeekTimeline } from './WeekTimeline';
import { buildTimeline, recentSessions, type AvatarGate, type RosterEntry } from './view';

type Props = {
  entry: RosterEntry;
  open: boolean;
  onToggle: () => void;
  gate: AvatarGate;
  nowMs: number;
  tz?: string;
};

const headState = (e: RosterEntry) => (e.online ? 'on' : e.cant ? 'cant' : 'off');

function Detail({ entry, gate, nowMs, tz }: Omit<Props, 'open' | 'onToggle'>) {
  const days = useMemo(() => buildTimeline(entry.sessions, entry.online, nowMs, tz), [entry.sessions, entry.online, nowMs, tz]);
  const recent = useMemo(() => recentSessions(entry.sessions, entry.online, nowMs, tz), [entry.sessions, entry.online, nowMs, tz]);
  const state = headState(entry);
  return (
    <div className="pl-detail">
      <div className="pl-who-wrap">
        <div className="pl-who">
          <PlayerHead name={entry.name} uuid={entry.uuid} gate={gate} size="lg" />
          <div className="pl-who-text">
            <p className="pl-who-name">{entry.name}</p>
            <p className="pl-who-status">
              <span aria-hidden="true" className={`pl-dot pl-dot-${state} pl-dot-inline`} />
              <span className={`pl-status-${state}`}>{entry.status}</span>
            </p>
            <p className="pl-uuid">{entry.uuid}</p>
          </div>
        </div>
        <div className="pl-tiles">
          {entry.tiles.map((t) => (
            <Vital key={t.k} label={t.k} value={t.v} note={t.note} />
          ))}
        </div>
      </div>

      {entry.cantView ? <CantJoin view={entry.cantView} name={entry.name} /> : null}

      <WeekTimeline name={entry.name} days={days} />

      <Disclosure summary={<>Recent sessions <span className="pl-mute">{recent.length} {recent.length === 1 ? 'session' : 'sessions'}, newest first</span></>}>
        {recent.length > 0 ? (
          <ul className="pl-list pl-sess">
            {recent.map((x) => (
              <li key={x.id} className="pl-sess-row">
                <span className="pl-mute">{x.day}</span>
                <span className="pl-mono">{x.range}</span>
                <Meter bare thin value={x.pct} max={100} label={`${x.dur} session`} tone={x.end.tone === 'ink' ? 'good' : 'neutral'} />
                <span className="pl-mono pl-r">{x.dur}</span>
                <span><Tag tone={x.end.tone}>{x.end.label}</Tag></span>
              </li>
            ))}
          </ul>
        ) : (
          <p className="pl-quiet">No sessions in the last 7 days.</p>
        )}
      </Disclosure>
    </div>
  );
}

export function PlayerRow({ entry, open, onToggle, gate, nowMs, tz }: Props) {
  const detailId = `pl-detail-${entry.key}`;
  const state = headState(entry);
  return (
    <li className="pl-li" id={`pl-row-${entry.key}`}>
      <button type="button" className={`pl-row${open ? ' pl-row-open' : ''}`} aria-expanded={open} aria-controls={open ? detailId : undefined} onClick={onToggle}>
        <span className="pl-row-who">
          <PlayerHead name={entry.name} uuid={entry.uuid} gate={gate} size="sm" state={state} />
          <span className="pl-name">{entry.name}</span>
          {entry.cant ? <span className="pl-flag">Can't join</span> : null}
          <span className="sr-only">{entry.online ? ', on now' : ', not on now'}</span>
        </span>
        <span className="pl-where">{entry.where}</span>
        <span className="pl-ping">
          {entry.ping !== undefined ? (
            <>
              <span className="pl-ping-meter"><Meter bare thin value={entry.pingPct} max={100} label={`Ping ${entry.pingText}`} tone={entry.pingTone === 'high' ? 'needs' : 'neutral'} /></span>
              <span className={entry.pingTone === 'high' ? 'pl-ping-text pl-ping-text-high' : 'pl-ping-text'}>{entry.pingText}</span>
            </>
          ) : null}
        </span>
        <span className="pl-play">{entry.playtimeText}</span>
        <span className="pl-seen">{entry.seenText}</span>
        <Chev />
      </button>
      {open ? (
        <div id={detailId}>
          <Detail entry={entry} gate={gate} nowMs={nowMs} tz={tz} />
        </div>
      ) : null}
    </li>
  );
}
