import { useState } from 'react';
import { cleanChangelog } from '../changelog';
import { checkMark, notesPreview, openRowView, safeExternalUrl, type FactRow, type UpdateCallout } from '../updatesView';
import type { ModUpdateCard } from '../view';

/** Where to get a missing mod: its Modrinth page when the server named the project, otherwise a Modrinth search. */
function modrinthHref(m: { name: string; projectId?: string }): string {
  return m.projectId ? `https://modrinth.com/mod/${encodeURIComponent(m.projectId)}` : `https://modrinth.com/mods?q=${encodeURIComponent(m.name)}`;
}

function Callout({ c }: { c: UpdateCallout }) {
  return (
    <div className={`uo-callout uo-callout-${c.tone}`}>
      <span className="uo-callout-mark" aria-hidden="true">
        {c.mark}
      </span>
      <div className="uo-callout-body">
        <p className="uo-callout-title">{c.title}</p>
        <p className="uo-callout-text">{c.text}</p>
        {c.install && c.install.length > 0 ? (
          <p className="uo-callout-actions">
            {c.install.map((m) => (
              <a key={m.modId} href={modrinthHref(m)} target="_blank" rel="noopener noreferrer" className="uo-link">
                Install {m.name}
              </a>
            ))}
          </p>
        ) : null}
      </div>
    </div>
  );
}

function FactValue({ f }: { f: FactRow }) {
  return (
    <>
      <span className={f.tone ? `uo-val uo-val-${f.tone}` : 'uo-val'}>{f.value}</span>
      {f.extra ? (
        <>
          <span className="uo-val-dot" aria-hidden="true">
            {' · '}
          </span>
          <span className={`uo-val uo-val-${f.extra.tone}`}>
            <span className="sr-only">, </span>
            {f.extra.text}
          </span>
        </>
      ) : null}
    </>
  );
}

/**
 * An opened row in the grouped list. Left: what needs a look (or the plain verdict), what changed, the links. Right: a
 * small facts panel of key/value rows. Each thing is said once; lists the panel opens show in the left column.
 */
export function UpdateOpenRow({ u, onSelectMod }: { u: ModUpdateCard; onSelectMod: (modId: string) => void }) {
  const [allNotes, setAllNotes] = useState(false);
  const [openList, setOpenList] = useState<'checks' | 'relied' | null>(null);
  const v = openRowView(u);
  const notes = cleanChangelog(u.changelog ?? '');
  const preview = notesPreview(notes);
  const changelogUrl = safeExternalUrl(u.modrinthUrl);
  const toggle = (key: 'checks' | 'relied') => setOpenList((cur) => (cur === key ? null : key));
  const listId = `uo-list-${u.modId}`;

  return (
    <div className="uo">
      <div className="uo-main">
        {v.lead ? <p className={v.lead.tone === 'serious' ? 'uo-lead uo-lead-serious' : 'uo-lead'}>{v.lead.text}</p> : null}
        {v.bundledNote ? (
          <div className="uo-callout uo-callout-good">
            <span className="uo-callout-mark" aria-hidden="true">
              +
            </span>
            <div className="uo-callout-body">
              <p className="uo-callout-title">Included in this update jar</p>
              <p className="uo-callout-text">{v.bundledNote}</p>
            </div>
          </div>
        ) : null}
        {v.callouts.length > 0 ? (
          <div className="uo-callouts">
            {v.callouts.map((c) => (
              <Callout key={c.id} c={c} />
            ))}
          </div>
        ) : null}

        {openList === 'checks' ? (
          <section id={listId} className="uo-list" aria-label="Checks">
            <ul>
              {v.passed.map((c) => {
                const m = checkMark(c.state);
                return (
                  <li key={c.id}>
                    <span aria-hidden="true" className={`md-check-mark md-check-${c.state}`}>
                      {m.glyph}
                    </span>
                    <span className="sr-only">{m.word}: </span>
                    <span>{c.text}</span>
                  </li>
                );
              })}
            </ul>
            {v.flagged > 0 ? <p className="uo-list-note">{v.flagged === 1 ? '1 more is shown above.' : `${v.flagged} more are shown above.`}</p> : null}
          </section>
        ) : null}
        {openList === 'relied' ? (
          <section id={listId} className="uo-list" aria-label="Relied on by">
            <ul>
              {v.reliedBy.map((r) => (
                <li key={r.modId}>
                  <span className="uo-list-name">{r.name}</span>
                  <span className={r.fit === "doesn't fit" ? 'uo-val uo-val-serious' : 'uo-val uo-val-mute'}>{r.fit}</span>
                </li>
              ))}
            </ul>
          </section>
        ) : null}

        {notes.length > 0 ? (
          <section className="uo-notes" aria-label="What changed">
            <h4 className="uo-label">What changed</h4>
            <ul className={!allNotes && preview.more > 0 ? 'uo-notes-list uo-notes-cut' : 'uo-notes-list'}>
              {(allNotes ? notes : preview.shown).map((line, i) => (
                <li key={i}>{line}</li>
              ))}
            </ul>
            {preview.more > 0 ? (
              <button type="button" className="uo-link uo-link-btn" aria-expanded={allNotes} onClick={() => setAllNotes((x) => !x)}>
                {allNotes ? 'Show less' : 'Show all'}
              </button>
            ) : null}
          </section>
        ) : null}

        <p className="uo-links">
          {changelogUrl ? (
            <a href={changelogUrl} target="_blank" rel="noopener noreferrer" className="uo-link">
              Changelog on Modrinth
            </a>
          ) : null}
          <button type="button" className="uo-link uo-link-btn uo-link-muted" onClick={() => onSelectMod(u.modId)}>
            Mod page
          </button>
        </p>
      </div>

      <dl className="uo-facts">
        {v.facts.map((f) => {
          const opens = (f.key === 'checks' && v.passed.length > 0) || (f.key === 'relied' && v.reliedBy.length > 2);
          const listKey = f.key === 'checks' ? 'checks' : 'relied';
          return (
            <div key={f.key} className="uo-fact">
              <dt>{f.label}</dt>
              <dd>
                {opens ? (
                  <button
                    type="button"
                    className="uo-fact-btn"
                    aria-expanded={openList === listKey}
                    aria-controls={openList === listKey ? listId : undefined}
                    onClick={() => toggle(listKey)}
                  >
                    <FactValue f={f} />
                    <span className="uo-fact-caret" aria-hidden="true" />
                  </button>
                ) : (
                  <FactValue f={f} />
                )}
              </dd>
            </div>
          );
        })}
      </dl>
    </div>
  );
}
