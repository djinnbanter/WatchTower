import { useEffect, useId, useState, type ReactNode } from 'react';
import { Link } from 'wouter';
import { getJson } from '../../api/client';
import { Button } from '../../kit/Button';
import { Disclosure } from '../../kit/Disclosure';
import { cubeVars, formatAgo } from '../../kit/format';
import { Tag, type Tone } from '../../kit/Tag';
import { useToast } from '../../kit/Toast';
import { copyText } from '../../lib/copyText';
import { splitStep } from './board';
import type { IssueCard as IssueCardData, Severity } from './view';

type Props = {
  card: IssueCardData;
  open: boolean;
  quiet: boolean;
  pending: boolean;
  ackError?: string;
  canReview: boolean;
  canWrite: boolean;
  suppressPending: boolean;
  suppressError?: string;
  now: Date;
  domId: string;
  /** Board words and visual for this card, built by the page from data the server sends. */
  board?: { tag: string; tone: Tone; meta: string; last: string; viz?: ReactNode };
  /** More than one card is open on the page, so the hint says the next one opens. */
  many?: boolean;
  onOpen: () => void;
  onReview: () => void;
  onSuppress: () => void;
};

const CUBE_TONES: Record<Severity, { t: string; l: string; r: string }> = {
  critical: cubeVars('serious'),
  warning: cubeVars('needs'),
  info: cubeVars('neutral'),
};

export function severityTagTone(sev: Severity): Tone {
  if (sev === 'critical') return 'serious';
  if (sev === 'warning') return 'needs';
  return 'neutral';
}

export function formatWhen(when: string | undefined, now: Date): string {
  if (!when) return 'Recently';
  const parsed = Date.parse(when);
  if (Number.isNaN(parsed)) return when;
  return formatAgo(when, now);
}

export function IssueCard({
  card,
  open,
  quiet,
  pending,
  ackError,
  canReview,
  canWrite,
  suppressPending,
  suppressError,
  now,
  domId,
  board,
  many = true,
  onOpen,
  onReview,
  onSuppress,
}: Props) {
  const headId = useId();
  const [dumpLoading, setDumpLoading] = useState(false);
  const [dumpContent, setDumpContent] = useState<string | null>(null);
  const [dumpMissing, setDumpMissing] = useState(false);

  useEffect(() => {
    setDumpLoading(false);
    setDumpContent(null);
    setDumpMissing(false);
  }, [card.key]);

  async function openHangDump() {
    if (!card.hangDumpFile) return;
    setDumpLoading(true);
    setDumpMissing(false);
    setDumpContent(null);
    try {
      const res = await getJson<{ content?: unknown }>('/api/soft-hang/dump', { file: card.hangDumpFile });
      if (typeof res.content === 'string') setDumpContent(res.content);
      else setDumpMissing(true);
    } catch {
      setDumpMissing(true);
    } finally {
      setDumpLoading(false);
    }
  }

  const toast = useToast();
  const whenText = board?.last ?? formatWhen(card.when, now);
  const tone = board?.tone ?? severityTagTone(card.severity);
  const tagText = board?.tag ?? card.tag;
  const step = card.doThis ? splitStep(card.doThis) : undefined;

  async function copyCode(code: string) {
    const outcome = await copyText(code);
    if (outcome === 'copied') {
      toast.show({ id: `copy:${card.key}`, text: 'Copied.' });
    }
  }
  const cube = CUBE_TONES[card.severity];

  if (!open) {
    return (
      <article id={domId} className="is-row" aria-labelledby={headId}>
        <button type="button" className="is-fold-btn" aria-expanded="false" onClick={onOpen}>
          <Tag tone={tone}>{tagText}</Tag>
          <span id={headId} className="is-fold-title">{card.title}</span>
          <span className="is-fold-when">{whenText}</span>
          <span className="is-fold-chev" aria-hidden="true" />
        </button>
      </article>
    );
  }

  const metaParts = board?.meta ?? [card.source, whenText, card.ruleLine].filter(Boolean).join(', ');
  const showDetail = card.detail && card.detail !== card.cause;

  return (
    <article id={domId} className="is-row is-row-open" aria-labelledby={headId}>
      <div className="is-card-plate">
        <svg aria-hidden="true" width="13" height="13" viewBox="10 2.2 12 12" className="is-cube">
          <polygon points="16,2.2 22,5.2 16,8.2 10,5.2" fill={cube.t} />
          <polygon points="10,5.2 16,8.2 16,14.2 10,11.2" fill={cube.l} />
          <polygon points="16,8.2 22,5.2 22,11.2 16,14.2" fill={cube.r} />
        </svg>
        <Tag tone={tone}>{tagText}</Tag>
        <span className="is-card-meta">{metaParts}</span>
      </div>

      <div className="is-card-body">
        <h3 id={headId} className="t-card">{card.title}</h3>
        {card.cause ? <p className="is-card-cause">{card.cause}</p> : null}
        {showDetail ? <p className="is-card-detail">{card.detail}</p> : null}

        {card.metrics.length > 0 ? (
          <dl className="is-facts">
            {card.metrics.map((m) => (
              <div key={m.label} className="is-fact">
                <dt>{m.label}</dt>
                <dd>{m.value}</dd>
              </div>
            ))}
          </dl>
        ) : null}

        {board?.viz}

        {(card.doThis || card.then.length > 0) ? (
          <div className={quiet ? 'is-fix-box is-fix-box-quiet' : 'is-fix-box'}>
            <p className="is-fix-label">{quiet ? 'When you have time' : 'Do this'}</p>
            {step ? <p className="is-fix-text">{step.text}</p> : null}
            {step?.code ? (
              <div className="is-code-row">
                <code className="is-code">{step.code}</code>
                <Button kind="ghost" small onClick={() => void copyCode(step.code!)}>{step.copyLabel ?? 'Copy'}</Button>
              </div>
            ) : null}
            {card.then.length > 0 ? (
              <>
                <p className="is-then-label">Then</p>
                <ol className="is-then-list">
                  {card.then.map((step, i) => (
                    <li key={`${i}-${step.text}`}>
                      {step.href ? <Link href={step.href} className="is-inline-link">{step.text}</Link> : step.text}
                    </li>
                  ))}
                </ol>
              </>
            ) : null}
          </div>
        ) : null}

        {card.hangDump && card.hangDumpFile ? (
          <div className="is-dump">
            <Button kind="ghost" small onClick={() => void openHangDump()} disabled={dumpLoading}>
              {dumpLoading ? 'Opening hang dump' : 'Open hang dump'}
            </Button>
            {dumpMissing ? <p className="is-muted-note">Hang dump not available.</p> : null}
            {dumpContent !== null ? <pre className="is-pre">{dumpContent}</pre> : null}
          </div>
        ) : null}

        <div className="is-actions">
          <Button
            kind={quiet ? 'ghost' : 'primary'}
            small
            disabled={!canReview || pending}
            aria-busy={pending || undefined}
            title={!canReview ? "Your role can't mark issues reviewed." : undefined}
            onClick={onReview}
          >
            {pending ? 'Marking reviewed' : 'Mark reviewed'}
          </Button>
          <span className="is-hint">
            {!canReview
              ? "Your role can't mark issues reviewed."
              : many
                ? 'The next one opens after this. It comes back if it happens again.'
                : 'It comes back on its own if it happens again.'}
          </span>
        </div>

        {ackError ? (
          <p className="is-inline-error" role="alert">{ackError}</p>
        ) : null}

        <div className="is-folds">
          {card.evidence.length > 0 ? (
            <Disclosure summary={`How WatchTower knows this, from ${card.source}`}>
              {card.ruleLine ? <p className="is-seen-line">{card.ruleLine}</p> : null}
              {(card.firstSeen || card.lastSeen) ? (
                <p className="is-seen-line">
                  {card.firstSeen ? `First seen ${formatWhen(card.firstSeen, now)}. ` : ''}
                  {card.lastSeen ? `Last seen ${formatWhen(card.lastSeen, now)}.` : ''}
                </p>
              ) : null}
              <pre className="is-pre">{card.evidence.join('\n')}</pre>
            </Disclosure>
          ) : null}

          {card.issueId ? (
            <Disclosure summary="More actions">
              <div className="is-more-actions">
                <Button
                  kind="ghost"
                  small
                  disabled={!canWrite || suppressPending}
                  aria-busy={suppressPending || undefined}
                  onClick={onSuppress}
                >
                  {suppressPending ? 'Suppressing rule' : 'Suppress rule'}
                </Button>
                {!canWrite ? (
                  <span className="is-hint">Your role can't suppress rules.</span>
                ) : (
                  <span className="is-hint">Hide future alerts for this rule on this server.</span>
                )}
              </div>
              {suppressError ? (
                <p className="is-inline-error" role="alert">{suppressError}</p>
              ) : null}
            </Disclosure>
          ) : null}
        </div>
      </div>
    </article>
  );
}
