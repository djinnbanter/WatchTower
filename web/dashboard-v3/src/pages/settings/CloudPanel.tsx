import { useEffect, useId, useMemo, useRef, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { deleteCloudSource, getJson, postJson, putJson } from '../../api/client';
import { KEYS } from '../../api/keys';
import type { WireBackupsSources } from '../../api/wire.gen';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { ConfirmDialog } from '../../kit/ConfirmDialog';
import { useToast } from '../../kit/Toast';
import { CloudStatus } from '../backups/CloudStatus';
import { CLOUD, CLOUD_SETTINGS } from '../backups/cloudCopy';
import { hasSavedKeys, hasSavedSource, s3Body, s3FormFrom, s3Problem, type S3Form } from '../backups/cloudForm';
import { S3Fields } from '../backups/S3Fields';
import { cloudRow } from '../backups/view';
import { S3 } from '../setup/setupCopy';
import { accountError } from './accountView';
import './engine.css';
import './settings.css';

const CLASSES = { grid: 'st-cloud-grid', field: 'st-cloud-field', wide: 'st-cloud-wide', opt: 'st-cloud-opt' };

/** Settings > Backups, Cloud storage: set up, check and remove the S3-style source. Owner only (BackupSourceRoutes is ROLE_OWNER); any error hides it. */
export default function CloudPanel({ focus }: { focus: boolean }) {
  const { session } = useSession();
  const owner = session?.role === 'owner';
  const qc = useQueryClient();
  const toast = useToast();
  const headId = useId();
  const head = useRef<HTMLHeadingElement>(null);
  const [edited, setEdited] = useState<S3Form | null>(null);
  const [msg, setMsg] = useState<{ bad: boolean; text: string } | null>(null);
  const [confirming, setConfirming] = useState(false);

  const q = useQuery({ queryKey: KEYS.backupsSources, queryFn: () => getJson<WireBackupsSources>('/api/backups/sources'), enabled: owner, retry: false });
  const source = q.data?.sources.find((s) => s.id === 's3');
  const form = edited ?? s3FormFrom(source);
  const savedKeys = hasSavedKeys(source);
  const row = useMemo(() => {
    const r = cloudRow(q.data, new Date());
    return r && r.kind === 'not-set-up' ? { ...r, link: null } : r;
  }, [q.data]);

  useEffect(() => {
    if (focus && q.data) {
      head.current?.scrollIntoView({ block: 'start' });
      head.current?.focus();
    }
  }, [focus, !!q.data]);

  const refresh = () => qc.invalidateQueries({ queryKey: KEYS.backupsSources });
  const save = useMutation({
    mutationFn: () => putJson('/api/backups/sources', s3Body(form)),
    onSuccess: async () => {
      setMsg(null);
      await refresh();
      setEdited(null);
      toast.show({ id: 'cloud-saved', text: CLOUD_SETTINGS.saved });
    },
    onError: (e) => setMsg({ bad: true, text: accountError(e, S3.failed) }),
  });
  const gateOff = q.data?.check_enabled === false;
  const check = useMutation({
    mutationFn: () => postJson<{ ran?: boolean }>('/api/backups/sources/check'),
    onSuccess: async (r) => {
      // With the gate off the server answers ran:false; say that, not "try again".
      setMsg(r?.ran === true || gateOff ? null : { bad: true, text: S3.notRun });
      await refresh();
    },
    onError: (e) => setMsg({ bad: true, text: accountError(e, S3.failed) }),
  });
  const remove = useMutation({
    mutationFn: () => deleteCloudSource('s3'),
    onSuccess: async () => {
      setConfirming(false);
      setMsg(null);
      await refresh();
      setEdited(null);
      toast.show({ id: 'cloud-saved', text: CLOUD_SETTINGS.removed });
    },
    onError: (e) => {
      setConfirming(false);
      setMsg({ bad: true, text: accountError(e, S3.failed) });
    },
  });

  if (!owner || q.isError || !q.data) return null;
  const busy = save.isPending || check.isPending || remove.isPending;
  const saved = hasSavedSource(source);
  const onSave = () => {
    if (busy) return;
    const why = s3Problem(form, savedKeys);
    if (why) return setMsg({ bad: true, text: why });
    setMsg(null);
    save.mutate();
  };

  return (
    <section className="en-panel" id="cloud" aria-labelledby={headId}>
      <div className="en-head">
        <h3 id={headId} className="en-h" tabIndex={-1} ref={head}>
          {CLOUD.title}
        </h3>
        <p className="en-note">{CLOUD_SETTINGS.lead}</p>
      </div>
      <div className="st-cloud">
        {row ? <CloudStatus row={row} /> : null}
        <S3Fields form={form} cls={CLASSES} savedKeys={savedKeys} readOnly={busy} onChange={(k, v) => setEdited({ ...form, [k]: v })} />
        <p className="st-help">{S3.use}</p>
        <p className="st-help">{CLOUD_SETTINGS.gateNote}</p>
        <div className="st-cloud-actions">
          <Button aria-disabled={busy} onClick={onSave}>
            {save.isPending ? CLOUD_SETTINGS.saving : CLOUD_SETTINGS.save}
          </Button>
          <Button kind="ghost" aria-disabled={busy || !saved} onClick={() => !busy && saved && check.mutate()}>
            {check.isPending ? CLOUD_SETTINGS.checking : CLOUD_SETTINGS.check}
          </Button>
          {saved ? (
            <Button kind="ghost" aria-disabled={busy} onClick={() => !busy && setConfirming(true)}>
              {CLOUD_SETTINGS.remove}
            </Button>
          ) : null}
        </div>
        <div aria-live="polite">{msg ? <p className={msg.bad ? 'st-err' : 'st-help'}>{msg.text}</p> : null}</div>
      </div>
      <ConfirmDialog open={confirming} title={CLOUD_SETTINGS.removeTitle} confirmLabel={CLOUD_SETTINGS.remove} destructive busy={remove.isPending} onConfirm={() => remove.mutate()} onCancel={() => setConfirming(false)}>
        {CLOUD_SETTINGS.removeBody}
      </ConfirmDialog>
    </section>
  );
}
