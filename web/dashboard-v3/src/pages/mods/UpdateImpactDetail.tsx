import { Disclosure } from '../../kit/Disclosure';
import { Tag } from '../../kit/Tag';
import { DependencyColumns } from './DependencyColumns';
import { checkMark, riskChip, updateRowBody } from './updatesView';
import type { ModUpdateCard } from './view';
import './mods-panels.css';
import './mods-updates.css';

/** The mark for one check: ✓ ! ✕ ?, with the spoken word for screen readers. */
function CheckMark({ state }: { state: 'ok' | 'warn' | 'fail' | 'unknown' }) {
  const m = checkMark(state);
  return (
    <>
      <span aria-hidden="true" className={`md-check-mark md-check-${state}`}>
        {m.glyph}
      </span>
      <span className="sr-only">{m.word}: </span>
    </>
  );
}

/** How sure the server is, on one line: the word, three bars and the reason. */
export function ConfidenceMeter({ word, bars, why }: { word: string; bars: 1 | 2 | 3; why?: string }) {
  return (
    <p className="md-sure">
      <span className="md-sure-label">How sure:</span>
      <span className="md-sure-bars" role="img" aria-label={`${word} confidence`}>
        {[1, 2, 3].map((n) => (
          <span key={n} className={n <= bars ? 'md-sure-bar md-sure-bar-on' : 'md-sure-bar'} />
        ))}
      </span>
      <span className="md-sure-word">{word}.</span>
      {why ? <span className="md-sure-why">{why}</span> : null}
    </p>
  );
}

/**
 * The detail of one update row, in order: the dependency lists, how sure WatchTower is, the checks folded away.
 * `showWhy` adds the chip and sentence on top. Update rows pass false because their header already says it.
 * A row saved by an older version has no checks, so it falls back to the blocker and co-update lines it always had.
 */
export function UpdateImpactDetail({ u, showWhy = true }: { u: ModUpdateCard; showWhy?: boolean }) {
  const chip = riskChip(u.band, u.reasonLabel);
  const body = updateRowBody(u);
  const hasLists = body.needs.length > 0 || body.neededBy.length > 0;
  return (
    <div className="md-impact">
      {showWhy ? (
        <p className="md-impact-why">
          {u.reasonLabel && u.band !== 'safe' ? (
            <>
              <Tag tone={chip.tone}>{chip.label}</Tag>{' '}
            </>
          ) : null}
          {body.verdict}
        </p>
      ) : null}

      {hasLists ? (
        <DependencyColumns
          modName={u.displayName}
          needs={body.needs}
          neededBy={body.neededBy}
          needsTitle="Install or update first"
          neededByTitle="Rely on it"
          hideHeadline
          emptyNeeds="Nothing."
          emptyNeededBy="No other mod."
        />
      ) : null}

      <ConfidenceMeter word={body.sure.word} bars={body.sure.bars} why={body.sure.why} />

      {body.checksFolded ? (
        <Disclosure summary={body.checksLabel}>
          <ul className="md-checks" aria-label="Checks">
            {body.checks.map((c) => (
              <li key={c.id}>
                <CheckMark state={c.state} />
                <span>
                  <span className="md-check-label">{c.label}</span>
                  {c.detail ? <span className="md-check-detail"> {c.detail}</span> : null}
                </span>
              </li>
            ))}
            {u.inconclusive.map((i) => (
              <li key={`inc-${i.modId}`}>
                <CheckMark state="unknown" />
                <span>
                  {i.displayName}: {i.why}.
                </span>
              </li>
            ))}
          </ul>
        </Disclosure>
      ) : u.blockers.length > 0 || u.coUpdates.length > 0 ? (
        <ul className="md-checks">
          {u.blockers.map((b, idx) => (
            <li key={`blk-${b.modId}-${idx}`}>
              <CheckMark state="fail" />
              <span>
                {b.displayName}
                {b.detail ? `: ${b.detail}` : ''}
              </span>
            </li>
          ))}
          {u.coUpdates.map((c, idx) => (
            <li key={`co-${c.modId}-${idx}`}>
              <CheckMark state="warn" />
              <span>
                {c.displayName}
                {c.detail ? `: ${c.detail}` : ''}
              </span>
            </li>
          ))}
        </ul>
      ) : null}
    </div>
  );
}
