import { useState } from 'react';
import { Link } from 'wouter';
import { Button } from '../../kit/Button';
import { EmptyState } from '../../kit/States';
import { useToast } from '../../kit/Toast';
import { copyText } from '../../lib/copyText';
import { Card, WordTag } from './Card';
import { digestMade, digestNums } from './boardTabs';
import { buildDigestMarkdown, digestLayout, type DigestCardView, type InsightsViewModel } from './view';

async function copyConfigText(text: string): Promise<'copied' | 'fallback' | 'empty'> {
  if (!text) return 'empty';
  return copyText(text);
}

type ConfigsProps = {
  model: InsightsViewModel['configs'];
  omitHeapFlags: boolean;
  onToggleOmitHeap: (omit: boolean) => void;
  configFilter: 'all' | 'consider' | 'fine';
  onConfigFilterChange: (filter: 'all' | 'consider' | 'fine') => void;
  configQuery: string;
  onConfigQueryChange: (q: string) => void;
};

export function InsightsConfigsPanel({
  model,
  omitHeapFlags,
  onToggleOmitHeap,
  configFilter,
  onConfigFilterChange,
  configQuery,
  onConfigQueryChange,
}: ConfigsProps) {
  const toast = useToast();
  const [openKey, setOpenKey] = useState<string | null>(null);
  const [openBlocks, setOpenBlocks] = useState<Record<string, boolean>>({ missing: true });
  const { javaFlags, modIssues } = model;

  const copyWithToast = async (label: string, text: string) => {
    const outcome = await copyConfigText(text);
    if (outcome === 'copied') {
      toast.show({ id: `insights-copy-${label}`, text: `Copied ${label}.` });
    } else if (outcome === 'empty') {
      toast.show({ id: `insights-copy-${label}`, text: `Nothing to copy for ${label}.` });
    }
  };

  return (
    <div className="in-stack">
      <section className="in-card in-card-pad" aria-label="Settings and Java summary">
        <div className="in-sum-grid">
          {model.summaryCards.map((c) => (
            <section key={c.label} aria-label={c.label} className="in-sum">
              <p className="in-sum-top">
                <span className="in-mute">{c.label}</span>
                {c.tagWord ? <WordTag tone={c.tagTone ?? 'neutral'}>{c.tagWord}</WordTag> : null}
              </p>
              <p className="in-sum-val">{c.value}</p>
              {c.pct !== undefined ? (
                <span aria-hidden="true" className="in-share-track in-sum-bar">
                  <span style={{ width: `${Math.min(100, Math.max(0, c.pct))}%`, background: c.tagTone === 'needs' ? 'var(--needs-fill)' : undefined }} />
                </span>
              ) : null}
              <p className="in-note-line">{c.note}</p>
            </section>
          ))}
        </div>
      </section>

      <Card
        title={model.source || 'server.properties'}
        note={`${model.counts.all} checked, ${model.counts.consider} worth a look`}
      >
        {model.status === 'disabled' ? (
          <EmptyState title="server.properties audit is turned off" />
        ) : (
          <>
            <div className="in-cfg-top">
              <div className="in-chips" role="group" aria-label="Show">
                {(
                  [
                    ['all', 'All', model.counts.all],
                    ['consider', 'Worth a look', model.counts.consider],
                    ['fine', 'Fine', model.counts.fine],
                  ] as const
                ).map(([id, label, n]) => (
                  <button key={id} type="button" className="in-chip in-chip-row" aria-pressed={configFilter === id} onClick={() => onConfigFilterChange(id)}>
                    {label} <span className="in-chip-n">{n}</span>
                  </button>
                ))}
              </div>
              <label htmlFor="in-cfg-search" className="sr-only">Find a setting</label>
              <input id="in-cfg-search" type="search" className="in-input" value={configQuery} onChange={(e) => onConfigQueryChange(e.target.value)} placeholder="Find a setting" />
            </div>

            {model.properties.length === 0 ? (
              <EmptyState title="No setting matches that" />
            ) : (
              <ul className="in-props">
                {model.properties.map((p) => {
                  const isOpen = openKey === p.key;
                  const tone = p.bucket === 'consider' ? 'needs' : p.bucket === 'fine' ? 'good' : 'neutral';
                  return (
                    <li key={p.key}>
                      <button type="button" className="in-prop-btn" aria-expanded={isOpen} onClick={() => setOpenKey(isOpen ? null : p.key)}>
                        <span>
                          <strong className="in-block">{p.title}</strong>
                          <span className="in-facts">{p.key}</span>
                        </span>
                        <span className="in-mono">{p.valueText}</span>
                        <span className="in-mono in-mute">{`Suggested: ${p.recommended}`}</span>
                        <span>
                          <WordTag tone={tone}>{p.bucket === 'consider' ? 'Worth a look' : p.bucket === 'fine' ? 'Fine' : p.verdict || 'Checked'}</WordTag>
                        </span>
                      </button>
                      {isOpen ? <p className="in-prop-detail">{p.detail}</p> : null}
                    </li>
                  );
                })}
              </ul>
            )}
            <p className="in-note-line">WatchTower only suggests; change the file yourself and restart.</p>
          </>
        )}
      </Card>

      <Card
        title="Java launch flags"
        note={
          javaFlags.expected > 0
            ? `${javaFlags.matched} of ${javaFlags.expected} recommended flags, ${Math.max(0, javaFlags.expected - javaFlags.matched)} missing`
            : javaFlags.baselineName
        }
      >
        {!javaFlags.hasData ? (
          <EmptyState title="No Java launch flags reported yet" />
        ) : (
          <>
            {javaFlags.recommendAction ? <p className="in-head-line">{javaFlags.recommendAction}</p> : null}
            <label className="in-check">
              <input type="checkbox" checked={omitHeapFlags} onChange={(e) => onToggleOmitHeap(e.target.checked)} />
              <span>Leave out -Xms and -Xmx (my host panel sets memory)</span>
            </label>
            <ul className="in-flags">
              {[
                { id: 'current', title: 'Current flags', text: javaFlags.current },
                { id: 'missing', title: 'Missing flags', text: javaFlags.missing },
                { id: 'recommended', title: 'Recommended flags', text: javaFlags.recommended },
              ]
                .filter((b) => Boolean(b.text))
                .map((block) => (
                  <li key={block.id}>
                    <details
                      className="in-det"
                      open={Boolean(openBlocks[block.id])}
                      onToggle={(e) => {
                        const now = (e.currentTarget as HTMLDetailsElement).open;
                        setOpenBlocks((prev) => (Boolean(prev[block.id]) === now ? prev : { ...prev, [block.id]: now }));
                      }}
                    >
                      <summary>
                        <svg aria-hidden="true" className="in-chev" width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="square">
                          <path d="M6 3l5 5-5 5" />
                        </svg>
                        <span>{block.title}</span>
                        <span className="in-mono in-mute in-det-n">{`${block.text.split(/\s+/).filter(Boolean).length} flags`}</span>
                      </summary>
                      <div className="in-det-body">
                        <pre className="in-pre">{block.text}</pre>
                        <Button kind="ghost" small onClick={() => void copyWithToast(block.title.toLowerCase(), block.text)}>
                          {`Copy ${block.title.toLowerCase()}`}
                        </Button>
                      </div>
                    </details>
                  </li>
                ))}
            </ul>
            {javaFlags.zgc ? (
              <p className="in-zgc">
                <span>On Java 21 you can also try generational ZGC instead of G1.</span>
                <Button kind="ghost" small onClick={() => void copyWithToast('ZGC flags', javaFlags.zgc)}>
                  Copy ZGC flags
                </Button>
              </p>
            ) : null}
          </>
        )}
      </Card>

      <div className="in-grid-2">
        <Card
          title="Mods with log errors"
          note={`Last scan at ${modIssues.updatedAtLabel}`}
          aside={<WordTag tone={modIssues.entries.length === 0 ? 'good' : 'needs'}>{modIssues.entries.length === 0 ? 'None' : `${modIssues.entries.length} found`}</WordTag>}
        >
          {modIssues.entries.length === 0 ? (
            <p className="in-head-line">None in the last check. Mod problems show up on the Mods page.</p>
          ) : (
            <ul className="in-modlog">
              {modIssues.entries.map((m) => (
                <li key={m.id}>
                  <Link href={m.href} className="in-link">{m.line}</Link>
                </li>
              ))}
            </ul>
          )}
          <Link href={modIssues.modsHref} className="in-link">Open Mods</Link>
        </Card>

        <Card title="Want advice for this exact server?" note="A Spark profile taken during lag">
          <p className="in-head-line">
            These checks use fixed baselines. A Spark profile taken during lag shows what is really costing tick time.
          </p>
          <Link href={model.sparkHref} className="in-link">Open Spark</Link>
        </Card>
      </div>
    </div>
  );
}

const TAG_TONES = ['good', 'needs', 'serious', 'neutral'] as const;
const tagTone = (t: string): (typeof TAG_TONES)[number] => (TAG_TONES as readonly string[]).includes(t) ? (t as (typeof TAG_TONES)[number]) : 'neutral';

function DigestTiles({ tiles }: { tiles: DigestCardView['kpis'] }) {
  if (tiles.length === 0) return null;
  return (
    <dl className="in-digest-nums">
      {tiles.map((k) => (
        <div key={k.label}>
          <dt>{k.label}</dt>
          <dd className="in-band-val">{k.value}</dd>
          <dd className="in-band-note">{k.note}</dd>
        </div>
      ))}
    </dl>
  );
}

/** One short line per area, as a small table. A digest from an older build has none. */
function DigestLines({ lines }: { lines: DigestCardView['lines'] }) {
  if (lines.length === 0) return null;
  return (
    <table className="in-digest-lines">
      <caption className="sr-only">This week by area</caption>
      <tbody>
        {lines.map((l) => (
          <tr key={l.area}>
            <th scope="row">{l.label}</th>
            <td>{l.text}</td>
          </tr>
        ))}
      </tbody>
    </table>
  );
}

/** Headline, tiles, one line per area, then one "Do this". Each thing is said once. */
function DigestBody({ card, doLabel, quiet }: { card: DigestCardView; doLabel: string; quiet?: boolean }) {
  const layout = digestLayout(card);
  return (
    <>
      <p className="in-head-line">
        <WordTag tone={tagTone(card.gradeTone)}>{card.gradeWord}</WordTag> {layout.headline}
      </p>
      <DigestTiles tiles={layout.tiles} />
      <DigestLines lines={layout.lines} />
      {layout.action ? (
        <div className={`in-do${quiet ? ' in-do-quiet' : ''}`}>
          <p className="in-do-k">{doLabel}</p>
          <p className="in-do-t">{layout.action.message}</p>
          {layout.action.href && layout.action.linkLabel ? (
            <Link href={layout.action.href} className="in-link">{layout.action.linkLabel}</Link>
          ) : null}
        </div>
      ) : null}
      {layout.notes.map((n) => (
        <p key={n} className="in-note-line">{n}</p>
      ))}
    </>
  );
}

type DigestProps = {
  model: InsightsViewModel['digest'];
  canWrite: boolean;
  generating: boolean;
  generateError: string | null;
  onGenerateNow: () => void;
};

export function InsightsDigestPanel({ model, canWrite, generating, generateError, onGenerateNow }: DigestProps) {
  const toast = useToast();
  const latest = model.latest;
  const [openId, setOpenId] = useState<string | null>(null);

  const copyLatest = async () => {
    if (!latest) return;
    const outcome = await copyConfigText(buildDigestMarkdown(latest));
    if (outcome === 'copied') {
      toast.show({ id: 'insights-copy-digest', text: 'Copied the digest.' });
    }
  };

  const makeButton = (
    <Button
      kind="ghost"
      disabled={!canWrite || generating}
      title={canWrite ? undefined : 'Viewer accounts cannot make a digest'}
      onClick={onGenerateNow}
    >
      {generating ? 'Making the digest...' : latest ? 'Make it again' : 'Make this week\u2019s digest now'}
    </Button>
  );

  return (
    <div className="in-stack">
      {!latest ? (
        <Card title="The digest" note="A weekly look back at the server">
          <EmptyState title="No weekly digest recorded yet" />
          <div className="in-actions">
            {makeButton}
            {!canWrite ? <span className="in-note-line">Viewer accounts cannot make a digest.</span> : null}
          </div>
        </Card>
      ) : (
        <article aria-labelledby="in-digest-title" className="in-card in-digest">
          <div className="in-digest-head">
            <h3>The digest</h3>
            <span className="in-facts in-inline">weekly</span>
          </div>
          <div className="in-digest-body">
            <p className="in-note-line">{digestMade(latest.generatedAt, latest.trigger)}</p>
            <h2 id="in-digest-title" className="in-digest-title">{latest.periodLabel}</h2>
            <DigestBody card={latest} doLabel="Do this" />
            <div className="in-actions">
              <Button kind="primary" onClick={() => void copyLatest()}>Copy for Discord</Button>
              {makeButton}
              {!canWrite ? <span className="in-note-line">Viewer accounts cannot make a digest.</span> : null}
            </div>
            {generateError ? <p role="alert" className="in-error">{generateError}</p> : null}
          </div>
        </article>
      )}

      <h2 id="in-earlier-h" className="in-digest-h2">Earlier weeks</h2>
      <section aria-labelledby="in-earlier-h" className="in-card in-earlier">
        {model.earlier.length === 0 ? (
          <div className="in-card-body"><EmptyState title="No earlier weekly digests yet" /></div>
        ) : (
          <ul>
            {model.earlier.map((item) => {
              const open = openId === item.id;
              return (
                <li key={item.id}>
                  <button type="button" className="in-earlier-row" aria-expanded={open} onClick={() => setOpenId(open ? null : item.id)}>
                    <svg aria-hidden="true" className={`in-chev${open ? ' in-chev-open' : ''}`} width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="square">
                      <path d="M6 3l5 5-5 5" />
                    </svg>
                    <strong>{item.periodLabel}</strong>
                    <span className="in-earlier-line">{item.summary}</span>
                    <span className="in-mono in-mute in-right">{digestNums(item.kpis)}</span>
                  </button>
                  {open ? (
                    <div className="in-digest-body in-earlier-open">
                      <DigestBody card={item} doLabel="What to do" quiet />
                    </div>
                  ) : null}
                </li>
              );
            })}
          </ul>
        )}
      </section>

      <p className="in-note-line">Insights look back over what WatchTower already recorded. Nothing here changes the server.</p>
    </div>
  );
}
