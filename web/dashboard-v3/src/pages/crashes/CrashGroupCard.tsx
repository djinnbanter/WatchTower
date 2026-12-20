import { useEffect, useId, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Link } from 'wouter';
import { getBlob, getJson, postJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import type { WireCrashesContext, WireCrashesReport } from '../../api/wire.gen';
import { Button } from '../../kit/Button';
import { Disclosure } from '../../kit/Disclosure';
import { cubeVars, formatAgo } from '../../kit/format';
import { Tag, type Tone } from '../../kit/Tag';
import { copyText } from '../../lib/copyText';
import { CrashVisual } from './CrashVisuals';
import { cameBackNote, dayLong, type ActivityEventLite } from './board';
import { crashContextErrorText, crashPageErrorText, crashReportErrorText } from './submit';
import {
  crashReportRows,
  culpritClassFromStackText,
  findClassErrorText,
  formatFindClassResult,
  preCrashMetrics,
  type CrashCardTag,
  type CrashGroupCard as CrashGroupCardData,
} from './view';

type Props = {
  card: CrashGroupCardData;
  open: boolean;
  pending: boolean;
  ackError?: string;
  canReviewAndWrite: boolean;
  canWrite: boolean;
  isAdmin: boolean;
  manyOpen: boolean;
  /** Current time in ms. The preview pins it to the board's clock. */
  nowMs: number;
  tz: string;
  events: ReadonlyArray<ActivityEventLite>;
  domId: string;
  onOpen: () => void;
  onReview: () => void;
};

type FindClassReply = {
  state?: string;
  query?: string;
  matches?: unknown[];
  message?: string;
  error?: string;
  refreshing?: boolean;
};

const CUBE_TONES: Record<Tone, { t: string; l: string; r: string }> = {
  serious: cubeVars('serious'),
  needs: cubeVars('needs'),
  neutral: cubeVars('neutral'),
  good: cubeVars('good'),
  alpha: cubeVars('neutral'),
  ink: cubeVars('neutral'),
};

/** The board paints an open crash serious and a reviewed one neutral, whatever its type. */
export function crashTagTone(_tag: CrashCardTag, reviewed = false): Tone {
  return reviewed ? 'neutral' : 'serious';
}

/** Absolute time as the board writes it, for example Fri 30 Oct 07:44. */
export function crashWhenLong(when: string | undefined, tz: string): string {
  if (!when) return 'Not reported';
  const ms = Date.parse(when);
  return Number.isNaN(ms) ? when : dayLong(ms, tz);
}

export function formatCrashWhen(when: string | undefined, now: Date): string {
  if (!when) return 'Not reported';
  const parsed = Date.parse(when);
  if (Number.isNaN(parsed)) return when;
  return formatAgo(when, now);
}

export function CrashReportFold({
  file,
  stackText,
  isAdmin,
}: {
  file: string;
  stackText: string;
  isAdmin: boolean;
}) {
  const [expanded, setExpanded] = useState(false);
  const [copied, setCopied] = useState(false);

  useEffect(() => {
    setExpanded(false);
    setCopied(false);
  }, [file]);

  const reportQ = useQuery({
    queryKey: KEYS.crashReport(file),
    queryFn: () => getJson<WireCrashesReport>('/api/crashes/report', { file }),
    enabled: expanded && isAdmin && Boolean(file),
    retry: false,
  });

  const textToShow = isAdmin
    ? (reportQ.data?.content ?? (reportQ.isError ? stackText : ''))
    : stackText;

  async function copyReport() {
    if (!textToShow) return;
    const outcome = await copyText(textToShow);
    if (outcome === 'copied') {
      setCopied(true);
      window.setTimeout(() => setCopied(false), 2000);
    }
  }

  return (
    <div className="cr-fold-panel">
      <Disclosure
        open={expanded}
        onToggle={setExpanded}
        summary={
          <>
            The crash report{file ? ', from ' : ''}
            {file ? <span className="cr-mono-file">{file}</span> : null}
          </>
        }
      >
        {!isAdmin ? (
          <>
            <p className="cr-hint">Raw crash reports are only shown to owners and admins.</p>
            {stackText ? (
              <>
                <div className="cr-report-actions">
                  <Button kind="ghost" small onClick={copyReport}>
                    {copied ? 'Copied' : 'Copy stack frames'}
                  </Button>
                </div>
                <pre className="cr-pre">{stackText}</pre>
              </>
            ) : null}
          </>
        ) : reportQ.isPending ? (
          <p className="cr-hint">Loading crash report...</p>
        ) : reportQ.isError ? (
          <>
            <p className="cr-inline-error" role="alert">{crashReportErrorText(reportQ.error)}</p>
            {stackText ? <pre className="cr-pre">{stackText}</pre> : null}
          </>
        ) : textToShow ? (
          <>
            <div className="cr-report-actions">
              <Button kind="ghost" small onClick={copyReport}>
                {copied ? 'Copied' : 'Copy report'}
              </Button>
              {reportQ.data?.truncated ? (
                <span className="cr-hint">Showing the first part of this large crash report.</span>
              ) : null}
            </div>
            <pre className="cr-pre">{textToShow}</pre>
          </>
        ) : (
          <p className="cr-hint">No crash report text available.</p>
        )}
      </Disclosure>
    </div>
  );
}

/** Download the HTML report file beside a crash text. Admins and the owner only, like the server route. */
export function CrashPageDownload({ file, pageFile }: { file: string; pageFile?: string }) {
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    setPending(false);
    setError(null);
  }, [file]);

  async function download() {
    if (!pageFile || pending) return;
    setPending(true);
    setError(null);
    try {
      const blob = await getBlob('/api/crashes/page', { file });
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = pageFile;
      a.click();
      window.setTimeout(() => URL.revokeObjectURL(url), 0);
    } catch (err) {
      setError(crashPageErrorText(err));
    } finally {
      setPending(false);
    }
  }

  if (!pageFile) {
    return (
      <div className="cr-page-row">
        <span className="cr-hint">This crash has no report file yet.</span>
      </div>
    );
  }

  return (
    <div className="cr-page-row">
      <Button kind="ghost" small disabled={pending} aria-busy={pending || undefined} onClick={() => void download()}>
        {pending ? 'Downloading report file' : 'Download report file'}
      </Button>
      {error ? (
        <span className="cr-inline-error" role="alert">{error}</span>
      ) : (
        <span className="cr-hint">
          Opens in any browser. It holds the same names and paths as the crash text.
        </span>
      )}
    </div>
  );
}

export function CrashReportsList({
  card,
  events,
  tz,
  isAdmin,
}: {
  card: CrashGroupCardData;
  events: ReadonlyArray<ActivityEventLite>;
  tz: string;
  isAdmin: boolean;
}) {
  const rows = crashReportRows(card, events, tz);
  if (rows.length === 0) return null;
  if (rows.length === 1) {
    const only = rows[0]!;
    return (
      <div className="cr-reports-block">
        {isAdmin && only.file ? <CrashPageDownload file={only.file} pageFile={only.pageFile ?? card.leadPageFile} /> : null}
        <CrashReportFold file={only.file} stackText={card.stackText} isAdmin={isAdmin} />
      </div>
    );
  }
  return (
    <section className="cr-reports-block" aria-label={`Report files (${rows.length})`}>
      <p className="cr-subhead">{`Report files (${rows.length})`}</p>
      <ul className="cr-report-rows">
        {rows.map((r) => (
          <li key={r.file} className="cr-report-row">
            <div className="cr-report-row-meta">
              <span className="cr-report-file">{r.file}</span>
              <span className="cr-report-time">{crashWhenLong(r.time, tz)}</span>
              <span className="cr-report-boot">{r.bootLabel}</span>
              {r.acknowledged ? <Tag tone="neutral">Reviewed</Tag> : null}
            </div>
            <div className="cr-report-row-actions">
              {isAdmin && r.pageFile ? <CrashPageDownload file={r.file} pageFile={r.pageFile} /> : null}
              <CrashReportFold
                file={r.file}
                stackText={r.file === card.leadFile ? card.stackText : ''}
                isAdmin={isAdmin}
              />
            </div>
          </li>
        ))}
      </ul>
    </section>
  );
}

export function CrashGroupCard({
  card,
  open,
  pending,
  ackError,
  canReviewAndWrite,
  canWrite,
  isAdmin,
  manyOpen,
  nowMs,
  tz,
  events,
  domId,
  onOpen,
  onReview,
}: Props) {
  const headId = useId();
  const [jarPending, setJarPending] = useState(false);
  const [jarResult, setJarResult] = useState<{ text: string; waiting: boolean } | null>(null);
  const [jarError, setJarError] = useState<string | null>(null);

  useEffect(() => {
    setJarPending(false);
    setJarResult(null);
    setJarError(null);
  }, [card.fingerprint]);

  const contextQ = useQuery({
    queryKey: KEYS.crashContext(card.leadFile),
    queryFn: () => getJson<WireCrashesContext>('/api/crashes/context', { file: card.leadFile, minutes: '10' }),
    enabled: open && isAdmin && Boolean(card.leadFile),
    retry: false,
  });

  const whenText = crashWhenLong(card.lastAt, tz);
  const cameBack = cameBackNote(card, nowMs, tz);
  const tone = crashTagTone(card.tag);
  const cube = CUBE_TONES[tone];

  if (!open) {
    return (
      <article id={domId} className="cr-row" aria-labelledby={headId}>
        <button type="button" className="cr-fold-btn" aria-expanded="false" onClick={onOpen}>
          <Tag tone={tone}>{card.tag}</Tag>
          <span id={headId} className="cr-fold-title">{card.title}</span>
          {card.cameBack ? <span className="cr-fold-back">{'· came back'}</span> : null}
          <span className="cr-fold-when">{whenText}</span>
          <span className="cr-fold-chev" aria-hidden="true" />
        </button>
      </article>
    );
  }

  const metaParts = [
    card.modLabel !== 'Not reported' ? card.modLabel : undefined,
    card.confidenceLabel !== 'Not reported' ? card.confidenceLabel : undefined,
    whenText,
    card.count > 1 ? `${card.count} reports` : '1 report',
    card.ruleLine,
  ]
    .filter(Boolean)
    .join(', ');

  const culprit = card.culpritClass ?? culpritClassFromStackText(card.stackText);
  const vitals = isAdmin
    ? preCrashMetrics(contextQ.data, card.preCrashVitals)
    : card.preCrashVitals;

  async function checkInstalledJars() {
    if (!canWrite || !culprit || jarPending) return;
    setJarPending(true);
    setJarError(null);
    setJarResult(null);
    try {
      const res = await postJson<FindClassReply>('/api/mods/forensics/find-class', {
        class: culprit,
        include_nested: true,
      });
      setJarResult(formatFindClassResult(res, card.installedJar));
    } catch (err) {
      setJarError(findClassErrorText(err));
    } finally {
      setJarPending(false);
    }
  }

  return (
    <article id={domId} className="cr-row" aria-labelledby={headId}>
      <div className="cr-card-plate">
        <svg aria-hidden="true" width="13" height="13" viewBox="10 2.2 12 12" className="cr-cube">
          <polygon points="16,2.2 22,5.2 16,8.2 10,5.2" fill={cube.t} />
          <polygon points="10,5.2 16,8.2 16,14.2 10,11.2" fill={cube.l} />
          <polygon points="16,8.2 22,5.2 22,11.2 16,14.2" fill={cube.r} />
        </svg>
        <Tag tone={tone}>{card.tag}</Tag>
        <span className="cr-card-meta">{metaParts}</span>
      </div>

      <div className="cr-card-body">
        <h3 id={headId} className="t-card">{card.title}</h3>
        <p className="cr-card-cause">{card.cause}</p>
        {cameBack ? <p className="cr-came-back">{cameBack}</p> : null}
        {card.ruleSummary ? <p className="cr-card-detail">{card.ruleSummary}</p> : null}

        <dl className="cr-facts">
          {card.facts.map((f) => (
            <div key={f.label} className="cr-fact">
              <dt>{f.label}</dt>
              <dd>{f.value}</dd>
            </div>
          ))}
        </dl>

        <CrashVisual card={card} events={events} now={nowMs} tz={tz} />

        {(card.doThis || card.then.length > 0 || culprit) ? (
          <div className="cr-fix-box">
            <p className="cr-fix-label">Do this</p>
            {card.doThis ? <p className="cr-fix-text">{card.doThis}</p> : null}
            {card.then.length > 0 ? (
              <>
                <p className="cr-then-label">Then</p>
                <ol className="cr-then-list">
                  {card.then.map((step, i) => (
                    <li key={`${i}-${step.text}`}>
                      {step.href ? <Link href={step.href} className="cr-inline-link">{step.text}</Link> : step.text}
                    </li>
                  ))}
                </ol>
              </>
            ) : null}

            {culprit ? (
              <div className="cr-jar-row">
                <Button
                  kind="ghost"
                  small
                  disabled={!canWrite || jarPending}
                  aria-busy={jarPending || undefined}
                  title={!canWrite ? "Your role can't check mod jars." : undefined}
                  onClick={() => void checkInstalledJars()}
                >
                  {jarPending ? 'Checking mod jars' : 'Check installed mod jars'}
                </Button>
                {!canWrite ? (
                  <span className="cr-hint">Your role can't check mod jars.</span>
                ) : jarResult ? (
                  <span className={jarResult.waiting ? 'cr-jar-answer cr-jar-waiting' : 'cr-jar-answer'}>
                    {jarResult.text}
                  </span>
                ) : jarError ? (
                  <span className="cr-inline-error" role="alert">{jarError}</span>
                ) : (
                  <span className="cr-hint">Looks up <span className="cr-mono-file">{culprit}</span> in installed jars.</span>
                )}
              </div>
            ) : null}
          </div>
        ) : null}

        <div className="cr-context-box">
          <p className="cr-subhead">Pre-crash metrics</p>
          {!isAdmin ? (
            <p className="cr-hint">Pre-crash server metrics are only shown to owners and admins.</p>
          ) : contextQ.isPending ? (
            <p className="cr-hint">Loading pre-crash metrics...</p>
          ) : contextQ.isError ? (
            <p className="cr-hint">{crashContextErrorText(contextQ.error)}</p>
          ) : null}

          {vitals.length > 0 ? (
            <dl className="cr-facts">
              {vitals.map((v) => (
                <div key={v.label} className="cr-fact">
                  <dt>{v.label}</dt>
                  <dd>{v.value}</dd>
                </div>
              ))}
            </dl>
          ) : isAdmin && !contextQ.isPending && !contextQ.isError ? (
            <p className="cr-hint">
              {contextQ.data?.pre_crash?.unavailable_reason || 'No pre-crash metrics recorded for this report.'}
            </p>
          ) : null}
        </div>

        <div className="cr-actions">
          <Button
            kind="primary"
            small
            disabled={!canReviewAndWrite || pending}
            aria-busy={pending || undefined}
            title={!canReviewAndWrite ? "Your role can't mark crashes reviewed." : undefined}
            onClick={onReview}
          >
            {pending ? 'Marking reviewed' : 'Mark reviewed'}
          </Button>
          <span className="cr-hint">
            {!canReviewAndWrite
              ? "Your role can't mark crashes reviewed."
              : manyOpen
                ? 'The next one opens after this. It comes back here if the same crash happens again.'
                : 'It comes back here if the same crash happens again.'}
          </span>
        </div>

        {ackError ? <p className="cr-inline-error" role="alert">{ackError}</p> : null}

        <CrashReportsList card={card} events={events} tz={tz} isAdmin={isAdmin} />
      </div>
    </article>
  );
}
