import { useState } from 'react';
import type { ReactNode } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Link } from 'wouter';
import { getJson } from '../api/client';
import { KEYS } from '../api/keys';
import type { WireConfig } from '../api/wire.gen';
import { hrefFor } from '../app/pages';
import { Button } from './Button';
import { Disclosure } from './Disclosure';
import { detailsLine } from './errorDetails';
import { ERROR_COPY, failedLine, modNotFoundText, triedAgainLine, type StatePage } from './pageState';
import { Tag } from './Tag';

type Props = {
  /** A page that has its own words in ERROR_COPY. Otherwise give what and asked. */
  page?: StatePage;
  /** The page or thing that failed, as the heading names it: "Backups". */
  what?: string;
  /** What the page asked for, as the sentence ends: "the backup list". */
  asked?: string;
  error: unknown;
  /** Defaults to refetching every query that is in error. */
  onRetry?: () => void;
};

/** DeskErrors "Couldn't load" panel. Used when a whole page fails. */
export function ErrorPanel({ page, what, asked, error, onRetry }: Props) {
  const qc = useQueryClient();
  const [failed] = useState(() => new Date());
  const [tried, setTried] = useState<Date | null>(null);
  const config = useQuery({
    queryKey: KEYS.config,
    queryFn: () => getJson<WireConfig>('/api/config'),
    staleTime: Infinity,
    retry: false,
  });
  const version = config.data?.mod_version;
  const copy = page ? ERROR_COPY[page] : { what: what ?? 'This page', asked: asked ?? 'its data' };

  function retry() {
    setTried(new Date());
    if (onRetry) onRetry();
    else void qc.refetchQueries({ predicate: (q) => q.state.status === 'error' });
  }

  const stamp = (tried ?? failed).toLocaleString([], { dateStyle: 'medium', timeStyle: 'medium' });
  return (
    <section className="k-panel k-errpanel" role="alert" aria-labelledby="k-errpanel-title">
      <div className="k-panel-head">
        <h3 id="k-errpanel-title" className="k-errpanel-title">
          <Tag tone="serious">Couldn’t load</Tag>
        </h3>
        <span className="k-panel-note">Error</span>
      </div>
      <div className="k-errpanel-body">
        <p className="t-answer">{copy.what} didn’t load.</p>
        <p className="t-sub">
          WatchTower answered with an error when this page asked for {copy.asked}. The rest of the dashboard works, and the server is still being watched.
        </p>
        <p className="k-errpanel-status" role="status">
          {tried ? triedAgainLine(tried) : failedLine(failed)}
        </p>
        <div className="k-errpanel-actions">
          <Button onClick={retry}>Try again</Button>
          <Link href={hrefFor('support')} className="k-btn k-btn-ghost">
            Make a support pack
          </Link>
        </div>
        <div className="k-errpanel-fold">
          <Disclosure summary="Details for a bug report">
            <pre className="k-errpanel-pre">
              {detailsLine(error)}
              {'\n'}
              {stamp}
              {version ? `\nWatchTower ${version}` : ''}
            </pre>
          </Disclosure>
        </div>
      </div>
    </section>
  );
}

/** DeskErrors "Mod not found": the link names a jar that is not in mods/. Same panel, no retry. */
export function ModNotFoundPanel({ id, installed, onBack }: { id: string; installed: readonly string[]; onBack: () => void }): ReactNode {
  const { headline, sub } = modNotFoundText(id, installed);
  return (
    <section className="k-panel k-errpanel" aria-labelledby="k-notfound-title">
      <div className="k-panel-head">
        <h3 id="k-notfound-title" className="k-errpanel-title">
          <Tag tone="neutral">Not found</Tag>
        </h3>
        <span className="k-panel-note">Not installed</span>
      </div>
      <div className="k-errpanel-body">
        <p className="t-answer">{headline}</p>
        <p className="t-sub">{sub}</p>
        <div className="k-errpanel-actions">
          <Button onClick={onBack}>Back to all mods</Button>
          <Link href={hrefFor('activity')} className="k-btn k-btn-ghost">
            See mod changes in Activity
          </Link>
        </div>
      </div>
    </section>
  );
}
