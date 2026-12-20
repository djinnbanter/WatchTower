import { Mark, Wordmark } from '../../app/Wordmark';
import { RAIL_NOTE } from './setupCopy';
import { STEPS } from './setupView';
import { canJump, railProgress, railStates, railSubs, type RailFacts } from './wizardState';

/** One tick and one warning icon for the whole wizard. */
export const Tick = ({ size = 14, sw = 2.4 }: { size?: number; sw?: number }) => (
  <svg aria-hidden="true" width={size} height={size} viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth={sw} strokeLinecap="square">
    <path d="M4 10.5l4 4 8-9" />
  </svg>
);
export const Warn = () => (
  <svg aria-hidden="true" width="18" height="18" viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="square">
    <path d="M10 3l8 14H2z M10 8v4 M10 14.5v0.5" />
  </svg>
);

/** The step rail from DeskSetup: brand, server name, progress, the steps (finished ones can be clicked) and the saved note. */
export function SetupRail({ current, server, deferred, facts, finished = false, onJump }: { current: number; server: string; deferred: { backups?: boolean; totp?: boolean }; facts: RailFacts; finished?: boolean; onJump: (i: number) => void }) {
  const prog = railProgress(current, finished);
  const subs = railSubs(current, finished, deferred, facts);
  return (
    <aside className="su-rail" aria-label="Setup progress">
      <div className="su-brand">
        <Mark height={32} />
        <span className="su-brand-text">
          <span className="su-brand-line">
            <Wordmark size={15} />
            <span className="su-brand-setup">Setup</span>
          </span>
          {server ? <span className="su-server">{server}</span> : null}
        </span>
      </div>
      <div className="su-prog">
        <div className="su-prog-row">
          <b>{prog.label}</b>
          <span>{prog.time}</span>
        </div>
        <div className="su-bar" data-finished={prog.finished} aria-hidden="true">
          <span style={{ width: `${prog.percent}%` }} />
        </div>
      </div>
      <nav aria-label="Setup steps">
        <ol className="su-steps">
          {railStates(finished ? STEPS.length : current, deferred).map((s, i) => {
            const inner = (
              <>
                <span className="su-box" aria-hidden="true">
                  {s.state === 'done' && !s.skipped ? (
                    <Tick />
                  ) : (
                    i + 1
                  )}
                </span>
                <span className="su-step-text">
                  <span className="su-step-label">{s.title}</span>
                  {subs[i]!.text ? <span className="su-step-sub" data-warn={subs[i]!.warn}>{subs[i]!.text}</span> : null}
                </span>
                <span className="sr-only">{s.state === 'current' ? ', this step' : s.skipped ? ', skipped' : s.state === 'done' ? ', done' : ''}</span>
              </>
            );
            return (
              <li key={s.id} aria-current={s.state === 'current' ? 'step' : undefined}>
                {!finished && canJump(i, current) ? (
                  <button type="button" className="su-step" data-state={s.state} data-skipped={s.skipped} onClick={() => onJump(i)}>
                    {inner}
                  </button>
                ) : (
                  <div className="su-step" data-state={s.state}>
                    {inner}
                  </div>
                )}
              </li>
            );
          })}
        </ol>
      </nav>
      <p className="su-saved">
        <svg aria-hidden="true" width="16" height="16" viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.75" strokeLinecap="square">
          <path d="M4 3h10l3 3v11H4z M7 3v5h6V3 M7 17v-5h7v5" />
        </svg>
        {RAIL_NOTE}
      </p>
    </aside>
  );
}
