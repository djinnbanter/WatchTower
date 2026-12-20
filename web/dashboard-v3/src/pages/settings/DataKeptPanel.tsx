import { useEffect, useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Link } from 'wouter';
import { getJson, postJson } from '../../api/client';
import { KEYS, afterSettingsWrite } from '../../api/keys';
import { POLL } from '../../api/query';
import { hrefFor } from '../../app/pages';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { Dialog } from '../../kit/Dialog';
import { ErrorState, LoadingState } from '../../kit/States';
import { useToast } from '../../kit/Toast';
import { VIEW_ONLY_TITLE } from '../mods/view';
import {
  anyCategoryNotDefault,
  categoryDefaultLabel,
  createDebouncer,
  rowPreviewMessage,
  changedCategoryIds,
  effectiveDays,
  engineDisplayName,
  formatDataBytes,
  hasTightenedSettings,
  isCategoryAtDefault,
  previewNoticeText,
  removalPopupLines,
  resetAllDrafts,
  resetCategoryDraft,
  toDataKeptWritePayload,
  validateDataKeptDrafts,
  type DataKeptCategory,
  type DataKeptDoc,
  type DataKeptDrafts,
  type DataKeptPreviewDoc,
} from './dataKeptView';
import { SAVE_FAILED, settingsWriteError } from './settingsView';
import './settings.css';
import './data-kept.css';

export default function DataKeptPanel() {
  const { session } = useSession();
  const qc = useQueryClient();
  const toast = useToast();
  const canWrite = session?.can_write === true;
  const role = session?.role;

  const [drafts, setDrafts] = useState<DataKeptDrafts>({});
  const [previewDoc, setPreviewDoc] = useState<DataKeptPreviewDoc | null>(null);
  const [saveError, setSaveError] = useState('');

  const q = useQuery({
    queryKey: KEYS.settingsDataKept,
    queryFn: () => getJson<DataKeptDoc>('/api/settings/data-kept'),
    refetchInterval: POLL.page,
  });

  const categories = q.data?.categories ?? [];
  const errors = useMemo(() => validateDataKeptDrafts(categories, drafts), [categories, drafts]);
  const changed = useMemo(() => changedCategoryIds(categories, drafts), [categories, drafts]);
  const hasError = Object.keys(errors).length > 0;
  const payload = useMemo(() => toDataKeptWritePayload(categories, drafts), [categories, drafts]);

  const applySave = useMutation({
    mutationFn: (body: Record<string, number>) => postJson('/api/settings', body),
    onSuccess: async () => {
      setDrafts({});
      setPreviewDoc(null);
      setSaveError('');
      await Promise.all([
        afterSettingsWrite(qc),
        qc.invalidateQueries({ queryKey: KEYS.settingsDataKept }),
      ]);
      toast.show({
        id: 'data-kept-saved',
        text: 'Saved. New retention settings apply now and at the next tidy-up.',
      });
    },
    onError: (e) => setSaveError(settingsWriteError(e) || SAVE_FAILED),
  });

  const checkPreview = useMutation({
    mutationFn: (body: Record<string, number>) => postJson<DataKeptPreviewDoc>('/api/settings/data-kept/preview', body),
    onSuccess: (res) => {
      setPreviewDoc(res);
    },
    onError: (e) => setSaveError(settingsWriteError(e) || SAVE_FAILED),
  });

  const [livePreview, setLivePreview] = useState<DataKeptPreviewDoc | null>(null);
  const [liveError, setLiveError] = useState('');
  const payloadKey = JSON.stringify(payload);

  useEffect(() => {
    setLivePreview(null);
    setLiveError('');
    if (!canWrite || hasError || changed.length === 0) return undefined;
    let stale = false;
    const deb = createDebouncer(() => {
      postJson<DataKeptPreviewDoc>('/api/settings/data-kept/preview', JSON.parse(payloadKey) as Record<string, number>)
        .then((res) => {
          if (!stale) setLivePreview(res);
        })
        .catch((e: unknown) => {
          if (!stale) setLiveError(settingsWriteError(e) || 'Could not check what would be removed.');
        });
    });
    deb.call();
    return () => {
      stale = true;
      deb.cancel();
    };
  }, [payloadKey, canWrite, hasError, changed.length]);

  const updateDraft = (id: string, patch: Partial<DataKeptDrafts[string]>) => {
    setPreviewDoc(null);
    setSaveError('');
    setDrafts((cur) => ({ ...cur, [id]: { ...(cur[id] ?? {}), ...patch } }));
  };

  const handleSave = () => {
    if (hasError || changed.length === 0 || applySave.isPending || checkPreview.isPending) return;
    if (hasTightenedSettings(categories, drafts)) {
      checkPreview.mutate(payload);
    } else {
      applySave.mutate(payload);
    }
  };

  if (q.isPending) return <LoadingState what="data retention settings" />;
  if (!q.data) {
    return (
      <ErrorState
        error={q.error}
        action={<Button kind="ghost" small onClick={() => void q.refetch()}>Try again</Button>}
      />
    );
  }

  return (
    <div className="st-stack">
      <div className="dk-summary">
        <div className="dk-summary-main">
          Total tracked footprint: <strong>{formatDataBytes(q.data.total_bytes)}</strong>
        </div>
        <div className="dk-summary-meta">
          Storage mode: {engineDisplayName(q.data.storage_engine)} · Caps always apply so WatchTower never fills your disk.
        </div>
      </div>

      <section className="dk-list" aria-label="Retained data categories">
        {categories.map((c: DataKeptCategory) => {
          const d = drafts[c.id];
          const err = errors[c.id];
          const disabled = !canWrite || !c.editable || (c.owner_only && role !== 'owner');
          const lockTitle = !canWrite
            ? VIEW_ONLY_TITLE
            : c.owner_only && role !== 'owner'
              ? 'Only the owner can change this.'
              : undefined;

          const curDays = effectiveDays(c, d);
          const isUntilFull = c.supports_until_full && curDays === 0;
          const daysText = d?.daysText !== undefined
            ? d.daysText
            : c.days !== undefined
              ? String(c.days === 0 ? Math.max(1, c.days_min ?? 1) : c.days)
              : '';
          const capText = d?.capText !== undefined ? d.capText : c.cap !== undefined ? String(c.cap) : '';
          const keysLine = [c.days_conf_key, c.cap_conf_key].filter(Boolean).join(' · ');

          return (
            <article key={c.id} className="dk-row">
              <div>
                <div className="dk-head">
                  <h3 className="dk-title">{c.label}</h3>
                  <span className="dk-size">
                    {formatDataBytes(c.bytes)}
                    {c.current_count > 0 ? ` · ${c.current_count.toLocaleString('en-US')} ${c.cap_label ?? 'items'}` : ''}
                  </span>
                </div>
                <p className="dk-desc">{c.description}</p>
                {keysLine ? <p className="dk-conf">{keysLine}</p> : null}
                {err?.days ? <p className="st-err" role="alert">{err.days}</p> : null}
                {err?.cap ? <p className="st-err" role="alert">{err.cap}</p> : null}
                {changed.includes(c.id) && !err ? (
                  liveError ? (
                    <p className="st-err" role="alert">{liveError}</p>
                  ) : livePreview ? (
                    <p className="dk-conf" role="status">{rowPreviewMessage(livePreview, c.id)}</p>
                  ) : null
                ) : null}
              </div>

              <div className="dk-controls">
                {!c.editable ? (
                  <div className="dk-ro">
                    <span>
                      {c.days !== undefined ? `${c.days} ${c.unit}` : 'Managed in Database'}
                    </span>
                    <Link href={hrefFor('settings', { panel: 'storage' })} className="st-link">
                      Open Database
                    </Link>
                  </div>
                ) : (
                  <>
                    {c.days_key !== undefined ? (
                      <div className="dk-ctrl-line">
                        {c.supports_until_full ? (
                          <label className="dk-check" title={lockTitle}>
                            <input
                              type="checkbox"
                              checked={isUntilFull}
                              disabled={disabled}
                              onChange={(e) => {
                                const checked = e.target.checked;
                                updateDraft(c.id, {
                                  untilFull: checked,
                                  daysText: checked ? undefined : (d?.daysText ?? String(c.days && c.days > 0 ? c.days : 30)),
                                });
                              }}
                            />
                            Keep until full
                          </label>
                        ) : null}
                        {!isUntilFull ? (
                          <span className="st-num">
                            <span className="dk-ctrl-label">Keep for</span>
                            <input
                              className="st-input"
                              type="number"
                              inputMode="numeric"
                              min={Math.max(1, c.days_min ?? 1)}
                              max={c.days_max ?? 3650}
                              value={daysText}
                              disabled={disabled}
                              title={lockTitle}
                              data-changed={curDays !== c.days}
                              aria-invalid={err?.days ? 'true' : 'false'}
                              aria-label={`${c.label} retention ${c.unit}`}
                              onChange={(e) => updateDraft(c.id, { untilFull: false, daysText: e.target.value })}
                            />
                            <span className="st-unit">{c.unit}</span>
                          </span>
                        ) : null}
                      </div>
                    ) : null}

                    {c.cap_key !== undefined ? (
                      <div className="dk-ctrl-line">
                        <span className="st-num">
                          <span className="dk-ctrl-label">Max kept</span>
                          <input
                            className="st-input"
                            type="number"
                            inputMode="numeric"
                            min={c.cap_min ?? 1}
                            max={c.cap_max ?? 50000}
                            value={capText}
                            disabled={disabled}
                            title={lockTitle}
                            data-changed={Number(capText) !== c.cap}
                            aria-invalid={err?.cap ? 'true' : 'false'}
                            aria-label={`${c.label} maximum kept`}
                            onChange={(e) => updateDraft(c.id, { capText: e.target.value })}
                          />
                          <span className="st-unit">{c.cap_label ?? 'items'}</span>
                        </span>
                      </div>
                    ) : null}

                    {c.days_default !== undefined || c.cap_default !== undefined ? (
                      <div className="dk-ctrl-line">
                        {categoryDefaultLabel(c) ? <span className="dk-conf">{categoryDefaultLabel(c)}</span> : null}
                        <Button
                          kind="ghost"
                          small
                          disabled={disabled || isCategoryAtDefault(c, d)}
                          onClick={() => updateDraft(c.id, resetCategoryDraft(c))}
                        >
                          Reset to default
                        </Button>
                      </div>
                    ) : null}
                  </>
                )}
              </div>
            </article>
          );
        })}
      </section>

      {canWrite ? (
        <div className="dk-reset-row">
          <Button
            kind="ghost"
            small
            disabled={!anyCategoryNotDefault(categories, drafts)}
            onClick={() => {
              setPreviewDoc(null);
              setSaveError('');
              setDrafts(resetAllDrafts(categories));
            }}
          >
            Reset all
          </Button>
        </div>
      ) : null}

      <Dialog
        open={previewDoc !== null}
        size="narrow"
        title="This will remove"
        onClose={() => setPreviewDoc(null)}
        footer={
          <>
            <Button kind="ghost" onClick={() => setPreviewDoc(null)}>
              Keep editing
            </Button>
            <Button disabled={applySave.isPending} onClick={() => applySave.mutate(payload)}>
              {applySave.isPending ? 'Saving…' : removalPopupLines(previewDoc).length > 0 ? 'Remove and save' : 'Save'}
            </Button>
          </>
        }
      >
        <div className="k-copy-body">
        <p>{previewNoticeText(previewDoc)}</p>
        <ul className="dk-popup-list">
          {removalPopupLines(previewDoc).map((line) => (
            <li key={line.id}>
              {line.text}
              {line.names.length > 0 ? (
                <ul className="dk-popup-files">
                  {line.names.map((n) => (
                    <li key={n}>{n}</li>
                  ))}
                  {line.more ? <li className="dk-popup-more">{line.more}</li> : null}
                </ul>
              ) : null}
            </li>
          ))}
        </ul>
        </div>
      </Dialog>

      {changed.length > 0 && canWrite && !previewDoc ? (
        <div className="st-bar" role="region" aria-label="Unsaved retention changes">
          <span>
            {saveError ||
              `${changed.length} unsaved retention ${changed.length === 1 ? 'change' : 'changes'}.${hasError ? ' Fix the one in red first.' : ''}`}
          </span>
          <Button
            kind="ghost"
            small
            onClick={() => {
              setDrafts({});
              setSaveError('');
              setPreviewDoc(null);
            }}
          >
            Discard
          </Button>
          <Button
            small
            className="st-bar-save"
            aria-disabled={hasError || applySave.isPending || checkPreview.isPending}
            onClick={handleSave}
          >
            {checkPreview.isPending ? 'Checking impact…' : applySave.isPending ? 'Saving…' : 'Save changes'}
          </Button>
        </div>
      ) : null}
    </div>
  );
}
