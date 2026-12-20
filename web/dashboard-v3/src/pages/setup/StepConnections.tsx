import { Button } from '../../kit/Button';
import { BUTTONS, CONNECT } from './setupCopy';
import type { ConnectionRow } from './setupView';
import { rowDisabled, rowOn } from './wizardState';

type Props = {
  rows: ConnectionRow[];
  picked: Record<string, boolean>;
  onToggle: (row: ConnectionRow) => void;
  /** /api/outbound or /api/settings failed: say so and offer a retry. */
  failed: boolean;
  onRetry: () => void;
  owner: boolean;
};

function Group({ id, title, note, rows, picked, onToggle }: { id: string; title: string; note: string; rows: ConnectionRow[]; picked: Props['picked']; onToggle: Props['onToggle'] }) {
  if (!rows.length) return null;
  return (
    <section className="su-group" aria-labelledby={id}>
      <h2 id={id}>{title}</h2>
      <p>{note}</p>
      <ul className="su-rows">
        {rows.map((r) => {
          const on = rowOn(rows, picked, r);
          const nameId = `su-c-${r.key}`;
          const descId = `${nameId}-d`;
          return (
            <li key={r.key} className={`su-row${r.parent ? ' su-row-child' : ''}`}>
              <div className="su-row-main">
                <p id={nameId} className="su-row-name">
                  {r.name}
                </p>
                <div id={descId}>
                  <p className="su-row-hint">{r.hint}</p>
                  {r.sends ? <p className="su-row-sends">{r.sends}</p> : null}
                  {[...r.notes, ...(r.locked ? [r.lockedLine] : [])].map((n) => (
                    <p key={n} className="su-row-note">
                      {n}
                    </p>
                  ))}
                </div>
              </div>
              <button type="button" role="switch" className="en-sw" aria-checked={on} aria-labelledby={nameId} aria-describedby={descId} disabled={rowDisabled(rows, picked, r)} onClick={() => onToggle(r)}>
                <span className="en-track" aria-hidden="true">
                  <span className="en-dot" />
                </span>
                {on ? 'On' : 'Off'}
              </button>
            </li>
          );
        })}
      </ul>
    </section>
  );
}

/** Step 4: one On or Off switch per thing WatchTower may use. Nothing is written until Continue. */
export default function StepConnections({ rows, picked, onToggle, failed, onRetry, owner }: Props) {
  if (!owner) return <p className="st-note su-enter">{CONNECT.ownerSets}</p>;
  return (
    <div className="su-stack su-enter">
      {failed ? (
        <p className="st-err" role="alert">
          {CONNECT.readFailed}{' '}
          <Button kind="ghost" small onClick={onRetry}>
            {BUTTONS.retry}
          </Button>
        </p>
      ) : null}
      <Group id="su-g-server" title={CONNECT.server.title} note={CONNECT.server.note} rows={rows.filter((r) => r.group === 'server')} picked={picked} onToggle={onToggle} />
      <Group id="su-g-net" title={CONNECT.internet.title} note={CONNECT.internet.note} rows={rows.filter((r) => r.group === 'internet')} picked={picked} onToggle={onToggle} />
    </div>
  );
}
