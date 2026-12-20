import { Button } from '../../kit/Button';
import { BUTTONS, FINISH, REVIEW } from './setupCopy';
import type { ReviewRow, StepId, portWarning } from './setupView';
import { PortNote } from './StepWelcome';

type Props = { rows: ReviewRow[]; note: string; port: ReturnType<typeof portWarning>; wikiHref: string; onEdit: (step: StepId) => void; failed: boolean; busy: boolean; onRetry: () => void };

/** Step 8: every choice in one list, an Edit button per row, and the finish error with Try again. */
export default function StepReview({ rows, note, port, wikiHref, onEdit, failed, busy, onRetry }: Props) {
  return (
    <div className="su-stack su-enter">
      <PortNote port={port} wikiHref={wikiHref} />
      <dl className="su-review">
        {rows.map((r) => (
          <div key={r.k} className="su-review-row">
            <dt>{r.k}</dt>
            <dd>
              {r.v}
              {r.later ? <span className="su-tag su-tag-later">{REVIEW.later}</span> : null}
            </dd>
            <Button kind="ghost" small aria-label={`${REVIEW.edit} ${r.k.toLowerCase()}`} disabled={busy} onClick={() => onEdit(r.step)}>
              {REVIEW.edit}
            </Button>
          </div>
        ))}
      </dl>
      {note ? <p className="su-box-p">{note}</p> : null}
      {failed ? (
        <p className="st-err" role="alert">
          {FINISH.failed}{' '}
          <Button kind="ghost" small aria-disabled={busy} onClick={onRetry}>
            {BUTTONS.retry}
          </Button>
        </p>
      ) : null}
    </div>
  );
}
