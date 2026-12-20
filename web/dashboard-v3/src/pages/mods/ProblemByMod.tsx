import { useState, type ReactNode } from 'react';
import {
  byModLead,
  cleanSteps,
  leadSentence,
  moreLine,
  pointRows,
  pointStatus,
  splitStepIds,
  stepsAfterLead,
  type PointRow,
} from './problemDetail';
import { ProblemLinesDialog } from './ProblemLinesDialog';
import { canOpenPointRow } from './problemLines';
import type { ProblemCard } from './problemsView';
import './mods-problems.css';

/**
 * The open Problems row: is this my problem, which mods the recipes point at (each row opens a popup of those
 * recipes), then the steps and Technical details.
 */

type ProblemByModProps = {
  card: ProblemCard;
  /** Technical details fold, drawn last. */
  tech: ReactNode;
  /** Owner or admin. The lines route is admin only, so viewers see the rows as plain text. */
  canReadLines: boolean;
};

function Steps({ card, all = false }: { card: ProblemCard; all?: boolean }) {
  const steps = all ? cleanSteps(card.fixSteps).steps : stepsAfterLead(card);
  if (steps.length === 0) return null;
  return (
    <ol className="md-prob-steps mp-steps">
      {steps.map((s, i) => (
        <li key={`${card.modId}-step-${i}`}>{s}</li>
      ))}
    </ol>
  );
}

function Notes({ card }: { card: ProblemCard }) {
  if (card.notes.length === 0) return null;
  return (
    <ul className="mp-notes">
      {card.notes.map((n) => (
        <li key={n.id}>
          <span className="mp-note-label">{n.label}</span>
          <span className="mp-note-title">{n.title}</span>
          {n.detail && n.detail !== n.title ? <span className="mp-note-detail">{n.detail}</span> : null}
          {n.fixSteps.length > 0 ? (
            <ol className="md-prob-steps">
              {n.fixSteps.map((s, i) => (
                <li key={`${n.id}-${i}`}>{splitStepIds(s).text}</li>
              ))}
            </ol>
          ) : null}
          {n.hints.length > 0 ? <span className="md-muted-note">{n.hints.join(' ')}</span> : null}
        </li>
      ))}
    </ul>
  );
}

function Lead({ card }: { card: ProblemCard }) {
  return (
    <>
      <p className="mp-lead">{leadSentence(card)}</p>
      {card.reason ? <p className="mp-why">{card.reason}</p> : null}
      {card.reasons.length > 1 ? (
        <ul className="mp-also">
          {card.reasons.slice(1).map((r) => (
            <li key={r.kind || r.sentence}>{r.sentence}</li>
          ))}
        </ul>
      ) : null}
    </>
  );
}

/** A path or id with a break point after each slash, so long ones wrap at a sensible place. */
function StatusCell({ text, tone }: { text: string; tone: 'safe' | 'author' | 'unknown' }) {
  return <span className={`mp-pt-status mp-pt-status-${tone}`}>{text}</span>;
}

/** Long lists scroll inside the table, under a header that stays put. */
const SCROLL_AFTER = 12;

export function ProblemByMod({ card, tech, canReadLines }: ProblemByModProps) {
  const [openRow, setOpenRow] = useState<PointRow | null>(null);
  const rows = pointRows(card);
  const more = moreLine(card);
  if (rows.length === 0) {
    return (
      <>
        <Lead card={card} />
        <Steps card={card} />
        <Notes card={card} />
        {tech}
      </>
    );
  }
  return (
    <>
      <p className="mp-lead">{byModLead(card)}</p>
      <div
        className="mp-pt"
        data-scroll={rows.length > SCROLL_AFTER || undefined}
        role="region"
        aria-label="Mods these recipes point at"
        tabIndex={rows.length > SCROLL_AFTER ? 0 : undefined}
      >
        <table className="mp-pt-table">
          <thead>
            <tr>
              <th scope="col">Recipes point at</th>
              <th scope="col" className="mp-pt-num">
                Lines
              </th>
              <th scope="col">Status</th>
              <th scope="col">
                <span className="sr-only">Open</span>
              </th>
            </tr>
          </thead>
          <tbody>
            {rows.map((r) => {
              const status = pointStatus(r.installed);
              if (!canOpenPointRow(card, r, canReadLines)) {
                return (
                  <tr key={r.key} className="mp-pt-row-plain">
                    <td>{r.name}</td>
                    <td className="mp-pt-num">{r.lines > 0 ? r.lines.toLocaleString('en-US') : ''}</td>
                    <td>
                      <StatusCell {...status} />
                    </td>
                    <td />
                  </tr>
                );
              }
              return (
                <tr key={r.key} className="mp-pt-row" onClick={() => setOpenRow(r)}>
                  <td>
                    <button
                      type="button"
                      className="mp-pt-btn"
                      aria-label={`See every recipe that points at ${r.self ? card.displayName : r.name}`}
                      onClick={(e) => {
                        e.stopPropagation();
                        setOpenRow(r);
                      }}
                    >
                      {r.name}
                    </button>
                  </td>
                  <td className="mp-pt-num">{r.lines > 0 ? r.lines.toLocaleString('en-US') : ''}</td>
                  <td>
                    <StatusCell {...status} />
                  </td>
                  <td className="mp-pt-go" aria-hidden="true">
                    View →
                  </td>
                </tr>
              );
            })}
            {more ? (
              <tr className="mp-pt-row-plain">
                <td>{more.label}</td>
                <td className="mp-pt-num">{more.lines.toLocaleString('en-US')}</td>
                <td>
                  <StatusCell text="Not known" tone="unknown" />
                </td>
                <td />
              </tr>
            ) : null}
          </tbody>
        </table>
      </div>
      <Steps card={card} all />
      <Notes card={card} />
      {tech}
      <ProblemLinesDialog card={card} row={openRow} onClose={() => setOpenRow(null)} />
    </>
  );
}
