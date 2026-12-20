import { Link } from 'wouter';
import { hrefFor, PAGES, type PageId } from '../app/pages';
import { useSession } from '../auth/useSession';
import { Button } from '../kit/Button';
import { Disclosure } from '../kit/Disclosure';
import { FullScreen, PagePanel, StatePanel } from './Frame';
import {
  crashedBody,
  DEFAULT_PORT,
  LOST,
  LOST_CAUSES,
  LOST_PORT_CAUSE,
  NOT_FOUND,
  noAccessBody,
  noAccessTitle,
  PAGE_SUBS,
  ROOT,
  STALE,
  TITLES,
  triedLine,
} from './states-copy';
import { buildVersion } from './version';

const reload = () => window.location.reload();

export function LostConnection({ lastTry }: { lastTry: Date }) {
  const { refresh } = useSession();
  return (
    <FullScreen title={TITLES.lost}>
      <StatePanel tag={LOST.tag} tone="needs" note={LOST.note}>
        <h1 className="t-answer">{LOST.title}</h1>
        <p className="sc-p">{LOST.lead}</p>
        <p className="sc-h2">{LOST.causesTitle}</p>
        <ul className="sc-list">
          {LOST_CAUSES.map((c) => (
            <li key={c}>{c}</li>
          ))}
          <li>
            {LOST_PORT_CAUSE} <span className="sc-mono">{DEFAULT_PORT}</span>.
          </li>
        </ul>
        <p className="k-errpanel-status" role="status">
          {triedLine(lastTry)}
        </p>
        <div className="sc-actions">
          <Button onClick={() => void refresh()}>{LOST.button}</Button>
        </div>
        <p className="sc-recovery">
          {LOST.recoveryLead} <strong>{LOST.recoveryLink}</strong>. {LOST.recoveryTail}
        </p>
      </StatePanel>
    </FullScreen>
  );
}

export function NoAccess({ what, needs }: { what: string; needs?: string }) {
  const { session, signOut } = useSession();
  return (
    <PagePanel title={TITLES.noAccess} pageTitle={what}>
      <StatePanel tag="No access" note={needs}>
        <h1 className="t-answer">{noAccessTitle(what)}</h1>
        <p className="sc-p sc-p-lead">{noAccessBody(session?.username, session?.role)}</p>
        <div className="sc-actions">
          <Link href="/" className="k-btn k-btn-primary">
            Back to Overview
          </Link>
          <Button kind="ghost" onClick={() => void signOut()}>
            Sign in as someone else
          </Button>
        </div>
      </StatePanel>
    </PagePanel>
  );
}

export function PageCrashed({ page, error }: { page: string; error: Error }) {
  const version = buildVersion();
  return (
    <PagePanel title={TITLES.crashed} pageTitle={page}>
      <StatePanel tag="Page broke" tone="serious" note="Bug" alert>
        <h1 className="t-answer">{crashedBody(page)}</h1>
        <p className="sc-p sc-p-lead">This is a bug in the dashboard, not a problem with your server. The server is still being watched, and the other pages still work.</p>
        <div className="sc-actions">
          <Button onClick={reload}>Reload the page</Button>
          <Link href="/" className="k-btn k-btn-ghost">
            Go to Overview
          </Link>
        </div>
        <div className="k-errpanel-fold">
          <Disclosure summary="Error for a bug report">
            <pre className="sc-code">{`${error.name}: ${error.message}${version ? `
WatchTower ${version}` : ""}`}</pre>
          </Disclosure>
        </div>
      </StatePanel>
    </PagePanel>
  );
}

export function StaleChunk() {
  return (
    <PagePanel title={TITLES.stale}>
      <StatePanel tag="Update" tone="needs" alert>
        <h1 className="t-answer">{STALE.title}</h1>
        <p className="sc-p sc-p-lead">{STALE.body}</p>
        <div className="sc-actions">
          <Button onClick={reload}>{STALE.button}</Button>
        </div>
      </StatePanel>
    </PagePanel>
  );
}

export function RootCrashed() {
  return (
    <FullScreen title={TITLES.root}>
      <StatePanel tag="Bug" tone="serious" alert>
        <h1 className="t-answer">{ROOT.title}</h1>
        <p className="sc-p sc-p-lead">{ROOT.body}</p>
        <div className="sc-actions">
          <Button onClick={reload}>{ROOT.button}</Button>
        </div>
      </StatePanel>
    </FullScreen>
  );
}

function Chevron() {
  return (
    <svg aria-hidden="true" width="16" height="16" viewBox="0 0 16 16" fill="none" strokeWidth="2" strokeLinecap="square">
      <path d="M6 3l5 5-5 5" />
    </svg>
  );
}

export function PageNotFound({ suggestions }: { suggestions: PageId[] }) {
  const address = `${window.location.host}${window.location.pathname}${window.location.search}`;
  return (
    <PagePanel title={TITLES.notFound} pageTitle={NOT_FOUND.title}>
      <StatePanel tag="Not found" note="No page">
        <p className="t-answer">{NOT_FOUND.answer}</p>
        <p className="sc-p sc-p-lead">{NOT_FOUND.body}</p>
        <p className="sc-addr">{address}</p>
        {suggestions.length ? (
          <>
            <p className="sc-section-head">Did you mean one of these?</p>
            <ul className="sc-pick" aria-label="Suggested pages">
              {suggestions.map((id) => (
                <li key={id}>
                  <Link href={hrefFor(id)}>
                    <span className="sc-pick-text">
                      <span className="sc-pick-name">{PAGES.find((p) => p.id === id)?.label}</span>
                      {PAGE_SUBS[id] ? <span className="sc-pick-sub">{PAGE_SUBS[id]}</span> : null}
                    </span>
                    <Chevron />
                  </Link>
                </li>
              ))}
            </ul>
          </>
        ) : null}
        <div className="sc-actions">
          <Link href="/" className="k-btn k-btn-primary">
            Go to Overview
          </Link>
          <Button kind="ghost" onClick={() => window.history.back()}>
            Go back
          </Button>
        </div>
      </StatePanel>
    </PagePanel>
  );
}
