import { useEffect, useRef } from 'react';
import { Mark } from '../../app/Wordmark';
import { Button } from '../../kit/Button';
import { BUTTONS, DONE } from './setupCopy';
import { doneBadge } from './wizardState';

type Props = { server: string; issues: number | null; note: string; onOpen: () => void };

/** The finish screen: three places to look, the way to run setup again, and "Open the desk". */
export default function StepDone({ server, issues, note, onOpen }: Props) {
  const h1 = useRef<HTMLHeadingElement>(null);
  useEffect(() => h1.current?.focus(), []);
  const badge = doneBadge(issues);
  return (
    <main className="su-main su-done" id="main">
      <div className="su-inner su-enter">
        <div className="su-done-head">
          <span className="su-done-mark" aria-hidden="true">
            <Mark height={56} />
          </span>
          <div>
            <h1 className="t-title su-title" tabIndex={-1} ref={h1}>
              {DONE.title}
            </h1>
            <p className="su-lead">{DONE.lead(server || 'this server')}</p>
          </div>
        </div>
        <ol className="su-tour">
          {DONE.cards.map((c, i) => (
            <li key={c.n} className="su-box-panel">
              <span className="su-box-k su-mono">{c.n}</span>
              <p className="su-tour-t">{c.t}</p>
              <p className="su-box-p">{c.d}</p>
              {i === 1 && badge ? <p className="su-badge">{badge}</p> : null}
            </li>
          ))}
        </ol>
        {note ? (
          <p className="su-later">
            <svg aria-hidden="true" width="18" height="18" viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.75" strokeLinecap="square">
              <path d="M10 2.5a7.5 7.5 0 1 1 0 15a7.5 7.5 0 1 1 0-15z M10 6v4.5l3 2" />
            </svg>
            <span>{note}</span>
          </p>
        ) : null}
        <div className="su-done-act">
          <Button onClick={onOpen}>{BUTTONS.open}</Button>
          <span className="su-foot-note">{DONE.again}</span>
        </div>
      </div>
    </main>
  );
}
