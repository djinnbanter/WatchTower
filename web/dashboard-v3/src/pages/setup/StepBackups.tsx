import { useEffect, useState, type KeyboardEvent } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { ApiError, postJson, putJson } from '../../api/client';
import { afterBackupWrite, afterSetupWrite } from '../../api/keys';
import { Button } from '../../kit/Button';
import { backupErrorText } from '../backups/view';
import FolderBrowser from '../backups/FolderBrowser';
import { accountError } from '../settings/accountView';
import { BACKUPS, BACKUP_UI, S3 } from './setupCopy';
import { backupBodies } from './setupView';
import { CopyButton } from './StepTwoStep';
import { backupSummary, s3Outcome, s3Problem, s3Requests, webhookAddress } from './wizardState';
import { S3_EMPTY, type S3Form } from '../backups/cloudForm';
import { S3Fields } from '../backups/S3Fields';
import '../backups/backups.css';

type Choice = '' | 'folder' | 's3' | 'other' | 'none';
const CARDS = ['folder', 'other', 's3'] as const;
/** Board icon paths (setup.py ICON), 24 px grid. */
const CARD_ICON: Record<(typeof CARDS)[number], string> = { folder: 'M3 6h6l2 2h10v11H3z', other: 'M8 8l-4 4 4 4 M16 8l4 4-4 4', s3: 'M7 17a4 4 0 1 1 1-7.9A5 5 0 0 1 18 9a4 4 0 0 1-1 8z' };
export type BackupGate = { chosen: boolean; busy: boolean; saved: string };
type Props = { owner: boolean; webhookOn: boolean; saved: string; onGate: (g: BackupGate) => void };

const S3_CLASSES = { grid: 'su-grid2', field: 'su-field', wide: 'su-field-wide', opt: 'su-opt' };

/** Step 6: where the backups end up. One save per choice; the secret and the webhook token only ever live in this component's state. */
export default function StepBackups({ owner, webhookOn, saved, onGate }: Props) {
  const qc = useQueryClient();
  const [choice, setChoice] = useState<Choice>('');
  const [busy, setBusy] = useState(false);
  const [done, setDone] = useState(saved);
  const [msg, setMsg] = useState<{ bad: boolean; text: string } | null>(null);
  const [path, setPath] = useState('');
  const [browsing, setBrowsing] = useState(false);
  const [s3, setS3] = useState<S3Form>(S3_EMPTY);
  const [marker, setMarker] = useState('');
  const [rotate, setRotate] = useState(false);
  const [token, setToken] = useState('');
  useEffect(() => onGate({ chosen: choice !== '', busy, saved: done }), [choice, busy, done, onGate]);

  const touch = () => {
    setDone('');
    setMsg(null);
  };
  const pick = (c: Choice) => {
    setChoice(c);
    touch();
  };
  const arrows = (e: KeyboardEvent) => {
    const step = e.key === 'ArrowRight' || e.key === 'ArrowDown' ? 1 : e.key === 'ArrowLeft' || e.key === 'ArrowUp' ? -1 : 0;
    if (!step) return;
    e.preventDefault();
    const open = CARDS.filter((c) => c !== 's3' || owner);
    const at = open.indexOf(choice as (typeof CARDS)[number]);
    const next = open[(Math.max(at, 0) + step + open.length) % open.length]!;
    pick(next);
    (e.currentTarget.querySelector(`[data-card="${next}"]`) as HTMLElement | null)?.focus();
  };

  async function run(work: () => Promise<{ summary: string; text: string } | { error: string }>) {
    if (busy) return;
    setBusy(true);
    setMsg(null);
    try {
      const out = await work();
      if ('error' in out) {
        setDone('');
        setMsg({ bad: true, text: out.error });
      } else {
        setDone(out.summary);
        setMsg({ bad: false, text: out.text });
        void afterBackupWrite(qc);
        void afterSetupWrite(qc);
      }
    } finally {
      setBusy(false);
    }
  }

  const saveFolder = (p: string) =>
    run(async () => {
      const body = backupBodies.folder(p);
      if (!body) return { error: BACKUP_UI.needFolder };
      try {
        await postJson('/api/backups/dirs', body.dirs);
        await postJson('/api/backups/external', body.external);
      } catch (e) {
        return { error: backupErrorText(e).text };
      }
      return { summary: backupSummary('folder', p), text: BACKUPS.savedFolder(p.trim()) };
    });
  const saveNone = () =>
    run(async () => {
      try {
        await postJson('/api/backups/external', backupBodies.none());
      } catch (e) {
        return { error: backupErrorText(e).text };
      }
      return { summary: backupSummary('none', ''), text: BACKUPS.savedNone };
    });
  const saveOther = () =>
    run(async () => {
      try {
        const r = await postJson<{ backup_webhook_token?: string }>('/api/backups/external', backupBodies.other(webhookOn, rotate, marker));
        if (r?.backup_webhook_token) setToken(r.backup_webhook_token);
        setRotate(false);
        await postJson('/api/backups/external/test');
      } catch (e) {
        return { error: backupErrorText(e).text };
      }
      return { summary: backupSummary('other', ''), text: BACKUPS.savedOther };
    });
  const saveS3 = () => {
    const why = s3Problem(s3, false);
    if (why) return setMsg({ bad: true, text: why });
    return run(async () => {
      try {
        const [save, gate, check] = s3Requests(s3);
        await putJson('/api/backups/sources', save!.body);
        try {
          await postJson('/api/settings', gate!.body);
        } catch {
          return { error: S3.gateFailed };
        }
        const out = s3Outcome(await postJson(check!.path));
        setS3((f) => ({ ...f, secretKey: '' }));
        return out.ok ? { summary: backupSummary('s3', s3.bucket), text: out.text } : { error: out.text };
      } catch (e) {
        return { error: e instanceof ApiError && e.status === 403 ? S3.owner : accountError(e, S3.failed) };
      }
    });
  };

  return (
    <div className="su-stack su-enter">
      <div className="su-cards su-cards-2 su-cards-top" role="radiogroup" aria-label={BACKUPS.legend} onKeyDown={arrows}>
        {CARDS.map((c) => {
          const card = BACKUPS.cards[c];
          const off = c === 's3' && !owner;
          return (
            <button
              key={c}
              type="button"
              role="radio"
              data-card={c}
              className="su-card"
              aria-checked={choice === c}
              aria-disabled={off}
              tabIndex={choice === c || (choice === '' && c === 'folder') ? 0 : -1}
              onClick={() => !off && pick(c)}
            >
              <svg className="su-card-ic" aria-hidden="true" width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8">
                <path d={CARD_ICON[c]} />
              </svg>
              <span className="su-card-name">{card.label}</span>
              <span className="su-card-sub">{card.hint}</span>
            </button>
          );
        })}
      </div>
      <button type="button" className="st-link su-none" aria-pressed={choice === 'none'} onClick={() => pick('none')}>
        {BACKUPS.none}
      </button>

      {choice === 'folder' ? (
        <div className="su-box-panel su-form">
          <label className="su-field">
            {BACKUPS.folder.label}
            <span className="su-inline">
              <input type="text" className="su-mono" placeholder={BACKUP_UI.folderPh} value={path} onChange={(e) => { setPath(e.target.value); touch(); }} />
              <Button kind="ghost" onClick={() => setBrowsing(true)}>
                {BACKUP_UI.browse}
              </Button>
            </span>
          </label>
          <p className="st-note">{BACKUPS.folder.note}</p>
          <div>
            <Button aria-disabled={busy} onClick={() => void saveFolder(path)}>
              {busy ? BACKUP_UI.saving : BACKUPS.folder.check}
            </Button>
          </div>
        </div>
      ) : null}

      {choice === 's3' ? (
        <div className="su-box-panel su-form">
          <S3Fields form={s3} cls={S3_CLASSES} onChange={(k, v) => { setS3((f) => ({ ...f, [k]: v })); touch(); }} />
          <p className="st-note">{S3.use}</p>
          <p className="st-note">{S3.gate}</p>
          <div>
            <Button aria-disabled={busy} onClick={() => void saveS3()}>
              {busy ? S3.saving : S3.save}
            </Button>
          </div>
          <p className="su-foot-note">{BACKUPS.internetNote}</p>
        </div>
      ) : null}

      {choice === 'other' ? (
        <div className="su-box-panel su-form">
          <div>
            <p className="su-box-h">{BACKUPS.other.lead}</p>
            <p className="su-box-p">{BACKUP_UI.hookLead}</p>
          </div>
          <div className="su-hook">
            <code>{webhookAddress(window.location.origin)}</code>
            <CopyButton text={webhookAddress(window.location.origin)} label={BACKUP_UI.copy} />
          </div>
          <label className="su-field">
            {BACKUPS.other.marker.replace(' (optional)', '')} <span className="su-opt">{S3.optional}</span>
            <input type="text" className="su-mono" placeholder="/srv/backups/last-ok" value={marker} onChange={(e) => { setMarker(e.target.value); touch(); }} />
          </label>
          {token ? (
            <div role="status">
              <p className="su-box-p">
                {BACKUPS.other.tokenNote} <code className="su-key">{token}</code> <CopyButton text={token} label={BACKUP_UI.copy} />
              </p>
              <p className="st-note">
                {BACKUP_UI.tokenOnce} {BACKUP_UI.tokenHow}
              </p>
            </div>
          ) : webhookOn ? (
            <p className="st-note">
              {BACKUP_UI.tokenKept}{' '}
              <Button kind="ghost" small aria-pressed={rotate} onClick={() => setRotate((r) => !r)}>
                {BACKUP_UI.newToken}
              </Button>
            </p>
          ) : null}
          <div>
            <Button aria-disabled={busy} onClick={() => void saveOther()}>
              {busy ? BACKUP_UI.saving : BACKUPS.other.save}
            </Button>
          </div>
        </div>
      ) : null}

      {choice === 'none' ? (
        <div className="su-box-panel su-form">
          <p className="su-box-p">{BACKUPS.noneBody}</p>
          <div>
            <Button aria-disabled={busy} onClick={() => void saveNone()}>
              {BACKUPS.noneSave}
            </Button>
          </div>
        </div>
      ) : null}

      <div aria-live="polite">
        {msg ? (
          <p className="su-msg" data-tone={msg.bad ? 'warn' : 'ink'}>
            {msg.text}
          </p>
        ) : done && choice === '' ? (
          <p className="su-msg" data-tone="ink">
            {BACKUP_UI.savedLine(done)}
          </p>
        ) : null}
      </div>
      <FolderBrowser
        open={browsing}
        busy={busy}
        onPick={(p) => {
          setPath(p);
          setBrowsing(false);
          touch();
        }}
        onClose={() => setBrowsing(false)}
      />
    </div>
  );
}
