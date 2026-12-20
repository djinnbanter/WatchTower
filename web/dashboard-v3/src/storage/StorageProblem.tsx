import { useEffect, useRef, useState, type RefObject } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Link } from 'wouter';
import { getJson } from '../api/client';
import { KEYS } from '../api/keys';
import type { WireConfig } from '../api/wire.gen';
import { POLL } from '../api/query';
import { requestRecovery } from '../auth/api';
import { useSession } from '../auth/useSession';
import { Button } from '../kit/Button';
import { ConfirmDialog } from '../kit/ConfirmDialog';
import { ErrorState, LoadingState } from '../kit/States';
import { Tag } from '../kit/Tag';
import { useScreenTitle } from '../screens/Frame';
import {
  OWNER_ONLY,
  PENDING_NOTE,
  RESTART_SUFFIX,
  SAVED,
  choicesFor,
  pendingLine,
  recoveryErrorText,
  statusFor,
  type Choice,
  type RecoveryAction,
  type StorageDoc,
} from './storage-view';
import './storage.css';

const MEANTIME = 'No JSON files are written in the meantime. WatchTower uses one way of storing records at a time.';

/** Fold chevron (DeskStorageProblem .d-chev): 14 px, turns when the fold opens. */
function Chev() {
  return (
    <svg className="sp-chev" aria-hidden="true" width="14" height="14" viewBox="0 0 16 16" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="square">
      <path d="M6 3l5 5-5 5" />
    </svg>
  );
}

export default function StorageProblem() {
  useScreenTitle('Storage, WatchTower');
  const { session } = useSession();
  const qc = useQueryClient();
  const headRef = useRef<HTMLHeadingElement>(null);
  const [picked, setPicked] = useState<Choice | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [saved, setSaved] = useState(false);
  const savedRef = useRef<HTMLParagraphElement>(null);

  useEffect(() => {
    const h1 = headRef.current;
    if (!h1) return;
    h1.tabIndex = -1;
    h1.focus({ preventScroll: true });
  }, []);

  useEffect(() => {
    if (saved) savedRef.current?.focus();
  }, [saved]);

  const storage = useQuery({
    queryKey: ['storage'],
    queryFn: () => getJson<StorageDoc>('/api/storage'),
    refetchInterval: POLL.page,
  });

  const pick = useMutation({
    mutationFn: (action: RecoveryAction) => requestRecovery(action),
    onSuccess: (doc) => {
      qc.setQueryData(['storage'], doc);
      setPicked(null);
      setError(null);
      setSaved(true);
    },
    onError: (e) => setError(recoveryErrorText(e)),
  });
  const config = useQuery({ queryKey: KEYS.config, queryFn: () => getJson<WireConfig>('/api/config'), retry: false, staleTime: 60_000 });
  const zone = session?.ui_timezone || Intl.DateTimeFormat().resolvedOptions().timeZone;
  const doc = storage.data;

  return (
    <div className="page sp">
      <header className="sp-top">
        <nav aria-label="Breadcrumb" className="sp-crumb">
          <Link href="?tab=settings">Settings</Link>
          <span aria-hidden="true"> / </span>
          <span>Storage</span>
        </nav>
        <h1 ref={headRef} className="t-title sp-title">Storage</h1>
      </header>
      {storage.isPending ? <LoadingState what="storage" /> : null}
      {storage.isError && !doc ? (
        <ErrorState error={storage.error} action={<Button kind="ghost" small onClick={() => void storage.refetch()}>Try again</Button>} />
      ) : null}
      {doc && !session ? <LoadingState what="storage" /> : null}
      {doc && session ? (
        <Body
          doc={doc}
          zone={zone}
          hostname={config.data?.hostname}
          isOwner={session?.role === 'owner'}
          saved={saved}
          savedRef={savedRef}
          error={error}
          picked={picked}
          busy={pick.isPending}
          onPick={(c) => {
            setError(null);
            setPicked(c);
          }}
          onConfirm={() => picked && pick.mutate(picked.action)}
          onDismiss={() => {
            setPicked(null);
            setError(null);
          }}
        />
      ) : null}
    </div>
  );
}

type BodyProps = {
  doc: StorageDoc;
  zone: string;
  hostname?: string;
  isOwner: boolean;
  saved: boolean;
  savedRef: RefObject<HTMLParagraphElement | null>;
  error: string | null;
  picked: Choice | null;
  busy: boolean;
  onPick(c: Choice): void;
  onConfirm(): void;
  onDismiss(): void;
};

function Body({ doc, zone, hostname, isOwner, saved, savedRef, error, picked, busy, onPick, onConfirm, onDismiss }: BodyProps) {
  const status = statusFor(doc, zone);
  const waiting = pendingLine(doc.recoveryPending ?? undefined);
  return (
    <>
      <p ref={savedRef} tabIndex={-1} className="sp-saved">{saved ? SAVED : null}</p>
      <p role="status" className="sr-only">{status.head}</p>
      <section className={`sp-status${status.problem ? ' sp-status-bad' : ''}`} aria-labelledby="sp-head">
        <div className="sp-status-top">
          <h3 className="sp-engine">
            <Tag tone={status.problem ? 'serious' : 'good'}>{status.word}</Tag>
            <span>{doc.engine === 'json' ? 'JSON files' : 'Database (SQLite)'}</span>
          </h3>
          {hostname ? <span className="sp-host">{hostname}</span> : null}
        </div>
        <div className="sp-status-body">
        <h2 id="sp-head" className="sp-head">{status.head}</h2>
        <p className="sp-sub">{status.sub}</p>
        {status.problem ? (
          <dl className="sp-cells">
            <div>
              <dt>Still working</dt>
              <dd>Watching, scans, Issues, Crashes, live charts, sign-in and settings.</dd>
            </div>
            <div>
              <dt>{status.sinceLabel ? `Kept in memory only, since ${status.sinceLabel}` : 'Kept in memory only'}</dt>
              <dd>Chart history, reviews, the audit log, incidents and reports. A restart loses them.</dd>
            </div>
          </dl>
        ) : null}
        </div>
      </section>

      {!status.problem && waiting ? <PendingBlock line={waiting} /> : null}

      {status.problem ? (
        <section className="sp-way" aria-labelledby="sp-way">
          <h2 id="sp-way" className="t-section">Pick a way forward</h2>
          {waiting ? (
            <PendingBlock line={waiting} />
          ) : isOwner ? (
            <>
              <p className="sp-intro">Nothing changes until you confirm, and then only at the next restart. Settings and logins are kept whichever you pick.</p>
              <ul className="sp-choices">
                {choicesFor(doc, zone).map((c) => (
                  <li key={c.action} className="sp-choice">
                    <div>
                      <h3>
                        {c.heading}
                        {picked?.action === c.action ? <Tag tone="ink">Picked</Tag> : null}
                      </h3>
                      <p>{c.lose}</p>
                      {c.disabledReason ? <p className="sp-muted">{c.disabledReason}</p> : null}
                      {c.note ? <p className="sp-muted">{c.note}</p> : null}
                    </div>
                    <Button kind="ghost" small disabled={!!c.disabledReason} onClick={() => onPick(c)}>
                      {c.title}
                    </Button>
                  </li>
                ))}
              </ul>
            </>
          ) : (
            <div className="sp-pending">
              <p>{OWNER_ONLY}</p>
              <p>WatchTower keeps watching until then.</p>
            </div>
          )}
        </section>
      ) : null}

      {status.problem ? (
        <div className="sp-more">
          <h2 id="sp-more" className="t-section">Details</h2>
          <div className="sp-folds" role="group" aria-labelledby="sp-more">
          <details>
            <summary>
              <Chev />
              <span>What happened</span>
            </summary>
            <div className="sp-fold-body">
              <p>{status.what}</p>
              <p>
                {status.logHint} <Link href="?tab=logs">Open Logs</Link>
              </p>
              <p>{MEANTIME}</p>
            </div>
          </details>
          <details>
            <summary>
              <Chev />
              <span>Do it without the dashboard</span>
            </summary>
            <div className="sp-fold-body">
              <p>
                Set one line in <code>watchtower/watchtower.conf</code>, then restart the server. Use <code>restore</code>, <code>new</code> or <code>json</code>:
              </p>
              <code className="sp-block">STORAGE_RECOVERY=restore</code>
              <p>This is the same as picking above. If you ask to restore and there is no backup, WatchTower changes nothing and says so in the server log.</p>
            </div>
          </details>
          </div>
        </div>
      ) : null}

      <ConfirmDialog
        open={!!picked}
        title={picked?.title ?? ''}
        confirmLabel={picked?.title ?? ''}
        destructive
        busy={busy}
        onConfirm={onConfirm}
        onCancel={onDismiss}
      >
        <p>{picked ? picked.lose + RESTART_SUFFIX : ''}</p>
        {error ? <p className="sp-error" role="alert">{error}</p> : null}
      </ConfirmDialog>
    </>
  );
}

function PendingBlock({ line }: { line: string }) {
  return (
    <div className="sp-pending">
      <p>{line}</p>
      <p>Restart the server when you are ready.</p>
      <p>{PENDING_NOTE}</p>
    </div>
  );
}
