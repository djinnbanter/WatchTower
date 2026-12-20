import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { getJson, postJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import { POLL } from '../../api/query';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { Chip } from '../../kit/Chip';
import { ErrorState, LoadingState } from '../../kit/States';
import { Tag } from '../../kit/Tag';
import { useToast } from '../../kit/Toast';
import StorageProblem from '../../storage/StorageProblem';
import { recoveryErrorText, type StorageDoc } from '../../storage/storage-view';
import { VIEW_ONLY_TITLE } from '../mods/view';
import { PanelHead } from './EngineParts';
import { OLD_FILES_NOTE, STORAGE_FOOT, engineBody, engineModel, fullDetailBody, storageToasts } from './engineView';
import './engine.css';

/** Settings, Storage (board DeskSettings Storage). A database with a problem shows the recovery page instead (DeskStorageProblem). */
export default function StoragePanel() {
  const { session } = useSession();
  const qc = useQueryClient();
  const toast = useToast();
  const [confirming, setConfirming] = useState(false);
  const [error, setError] = useState('');
  const q = useQuery({ queryKey: KEYS.storage, queryFn: () => getJson<StorageDoc>('/api/storage'), refetchInterval: POLL.page });

  const done = (doc: unknown) => {
    if (doc && typeof doc === 'object' && 'engine' in doc) qc.setQueryData(KEYS.storage, doc);
    void qc.invalidateQueries({ queryKey: KEYS.storage });
  };
  const sw = useMutation({
    mutationFn: (to: 'sqlite' | 'json') => postJson('/api/storage/engine', engineBody(to)),
    onSuccess: (doc) => {
      setConfirming(false);
      setError('');
      toast.show({ id: 'storage-engine', text: storageToasts.switched });
      done(doc);
    },
    onError: (e) => setError(recoveryErrorText(e)),
  });
  const cancel = useMutation({
    mutationFn: () => postJson('/api/storage/cancel'),
    onSuccess: (doc) => {
      toast.show({ id: 'storage-engine', text: q.data?.engine === 'json' ? storageToasts.cancelledJson : storageToasts.cancelled });
      done(doc);
    },
    onError: (e) => setError(recoveryErrorText(e)),
  });
  const detail = useMutation({
    mutationFn: (hours: number) => postJson('/api/storage/full-detail', fullDetailBody(hours)),
    onSuccess: done,
    onError: (e) => setError(recoveryErrorText(e)),
  });

  if (q.isPending) return <LoadingState what="storage" />;
  if (!q.data) return <ErrorState error={q.error} action={<Button kind="ghost" small onClick={() => void q.refetch()}>Try again</Button>} />;
  const zone = session?.ui_timezone || Intl.DateTimeFormat().resolvedOptions().timeZone;
  const m = engineModel(q.data, session?.role, zone);
  if (m.problem) return <StorageProblem />;
  const busy = sw.isPending || cancel.isPending;
  const ownerTitle = m.owner ? undefined : 'Only the owner can change where records are kept.';

  return (
    <div className="en-stack">
      <section className="en-panel" aria-labelledby="eng-h">
        <PanelHead id="eng-h" title={m.engineLabel}>
          <Tag tone={m.health === 'Working' ? 'good' : 'ink'}>{m.health}</Tag>
        </PanelHead>
        <div className="en-body">
          {m.lastMove ? <p className="en-p en-p-big">{m.lastMove}</p> : null}
          {m.pending ? (
            <p className="en-box en-box-row">
              <span>{m.pending}</span>
              {m.canCancel ? (
                <Button kind="ghost" small disabled={busy} onClick={() => cancel.mutate()}>
                  Cancel the switch
                </Button>
              ) : null}
            </p>
          ) : null}
          {!m.pending && !confirming ? (
            <p className="en-actions">
              <Button kind="ghost" small disabled={!m.canSwitch} title={ownerTitle} onClick={() => setConfirming(true)}>
                {m.switchLabel}
              </Button>
            </p>
          ) : null}
          {!m.pending && m.owner && m.blocked ? <p className="en-why">{m.blocked}</p> : null}
          {confirming ? (
            <div role="group" aria-label="Confirm the switch" className="en-box en-confirm">
              <p>{m.confirm.text}</p>
              <div className="en-confirm-actions">
                <Button small disabled={busy} onClick={() => sw.mutate(m.switchTo)}>
                  {m.confirm.yes}
                </Button>
                <Button
                  kind="ghost"
                  small
                  onClick={() => {
                    setConfirming(false);
                    setError('');
                  }}
                >
                  {m.confirm.no}
                </Button>
              </div>
            </div>
          ) : null}
          {error ? <p className="en-err" role="alert">{error}</p> : null}
        </div>
        {m.facts.length ? (
          <dl className="en-facts">
            {m.facts.map((f) => (
              <div key={f.k}>
                <dt>{f.k}</dt>
                <dd>{f.v}</dd>
              </div>
            ))}
          </dl>
        ) : null}
      </section>

      <section className="en-panel" aria-labelledby="fd-h">
        <div className="en-pad">
          <h3 id="fd-h" className="en-h">
            Full detail window
          </h3>
          <p className="en-p">
            {m.detail.note} {m.detail.locked ? '' : `Running now: ${m.detail.running}.`}
          </p>
          <div role="group" aria-labelledby="fd-h" className="en-chips">
            {m.detail.chips.map((c) => (
              <Chip
                key={c.hours}
                variant="choice"
                selected={c.pressed}
                disabled={!m.owner || m.detail.locked || detail.isPending}
                title={m.owner ? undefined : VIEW_ONLY_TITLE}
                onClick={() => detail.mutate(c.hours)}
              >
                {c.label}
              </Chip>
            ))}
          </div>
          {m.detail.pendingLine ? <p className="en-warn-text">{m.detail.pendingLine}</p> : null}
        </div>
      </section>

      {m.oldFiles.length ? (
        <section className="en-panel" aria-labelledby="old-h">
          <div className="en-pad">
            <h3 id="old-h" className="en-h">
              Old files
            </h3>
            <p className="en-p">{OLD_FILES_NOTE}</p>
            {m.oldFiles.map((f) => (
              <p key={f.folder} className="en-old">
                {f.date ? <span className="en-old-date">{f.date}</span> : null}
                <span className="en-old-path">{f.path}</span>
                {f.size ? <span className="en-old-size">{f.size}</span> : null}
              </p>
            ))}
          </div>
        </section>
      ) : null}

      <p className="en-foot">{STORAGE_FOOT}</p>
    </div>
  );
}
