import { useCallback, useEffect, useState, type JSX } from 'react';
import { useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query';
import { api } from '@/api/client';
import { invalidate, keys } from '@/api/query-keys';
import { FolderBrowseModal } from '@/features/backups/folder-browse';
import { LocalFolderSetup } from '@/features/backups/local-folder-setup';
import { patchSetupWizard } from '@/features/wizard/persist';
import { asRecord, cn, str } from '@/lib/utils';
import { MetaButton } from '@/components/ui/desk';
import { useCanWrite, VIEW_ONLY_TITLE } from '@/app/permissions';

type BackupChoice = 'folder' | 'webhook' | 'not-tracking';

const CHOICES: { id: BackupChoice; label: string; hint: string }[] = [
  {
    id: 'folder',
    label: 'Folder on this server',
    hint: 'Point WatchTower at backup archives on disk.',
  },
  {
    id: 'webhook',
    label: 'Panel or cloud',
    hint: 'Webhooks or a marker when backups live somewhere else.',
  },
  {
    id: 'not-tracking',
    label: 'Not tracking',
    hint: 'Turn off backup Issues and alerts on purpose.',
  },
];

const WEBHOOK_EVENTS = ['start', 'complete', 'fail'] as const;

async function invalidateBackups(queryClient: QueryClient) {
  for (const queryKey of invalidate.afterBackupsMutate) {
    await queryClient.invalidateQueries({ queryKey });
  }
}

export type OnboardingBackupsStepProps = {
  onReadyChange: (ready: boolean) => void;
};

export function OnboardingBackupsStep({ onReadyChange }: OnboardingBackupsStepProps): JSX.Element {
  const queryClient = useQueryClient();
  const canWrite = useCanWrite();
  const settingsQ = useQuery({ queryKey: keys.settings, queryFn: api.settings, retry: false });

  const [choice, setChoice] = useState<BackupChoice | null>(null);
  const [markerPath, setMarkerPath] = useState('');
  const [webhookToken, setWebhookToken] = useState('');
  const [markerBrowseOpen, setMarkerBrowseOpen] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const [info, setInfo] = useState('');

  useEffect(() => {
    if (!settingsQ.isSuccess) return;
    const data = asRecord(settingsQ.data);
    const marker = str(data.backup_external_marker_rel || data.backup_external_marker);
    if (marker) setMarkerPath(marker);
  }, [settingsQ.isSuccess, settingsQ.data]);

  const markReady = useCallback(() => {
    onReadyChange(true);
  }, [onReadyChange]);

  const handleFolderSaved = useCallback(async () => {
    setSaving(true);
    setError('');
    setInfo('');
    try {
      await api.saveBackupExternal({ trackingEnabled: true, trackingMode: 'off' });
      await invalidateBackups(queryClient);
      patchSetupWizard({ backupsDeferred: false });
      setInfo('Backup folder saved. WatchTower will scan for archives.');
      markReady();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Could not enable backup tracking.');
      onReadyChange(false);
    } finally {
      setSaving(false);
    }
  }, [markReady, onReadyChange, queryClient]);

  const saveNotTracking = useCallback(async () => {
    setSaving(true);
    setError('');
    setInfo('');
    try {
      await api.saveBackupExternal({ trackingEnabled: false, trackingMode: 'off' });
      await invalidateBackups(queryClient);
      patchSetupWizard({ backupsDeferred: false });
      setInfo('Backup tracking off. Issues and Overview stay quiet about backups.');
      markReady();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Could not save backup settings.');
      onReadyChange(false);
    } finally {
      setSaving(false);
    }
  }, [markReady, onReadyChange, queryClient]);

  const saveWebhook = useCallback(async () => {
    setSaving(true);
    setError('');
    setInfo('');
    try {
      const payload: Record<string, unknown> = {
        trackingEnabled: true,
        generateWebhookToken: true,
        backupSuppressLocalMissing: true,
      };
      const marker = markerPath.trim();
      if (marker) {
        payload.backupExternalMarker = marker;
        payload.trackingMode = 'both';
      } else {
        payload.trackingMode = 'webhook';
      }
      const result = asRecord(await api.saveBackupExternal(payload));
      if (str(result.backup_webhook_token)) {
        setWebhookToken(str(result.backup_webhook_token));
      }
      await api.testBackupExternal();
      await invalidateBackups(queryClient);
      patchSetupWizard({ backupsDeferred: false });
      setInfo('Panel backup tracking saved and test signal received.');
      markReady();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Could not save or test panel backup tracking.');
      onReadyChange(false);
    } finally {
      setSaving(false);
    }
  }, [markReady, markerPath, onReadyChange, queryClient]);

  const copyWebhook = (type: string) => {
    const url = `${window.location.origin}/api/backups/heartbeat/${type}`;
    void navigator.clipboard?.writeText(url).catch(() => {});
    setInfo(`${type} webhook URL copied`);
  };

  const selectChoice = (next: BackupChoice) => {
    setChoice(next);
    setError('');
    setInfo('');
    onReadyChange(false);
  };

  return (
    <div className="space-y-5">
      <div>
        <span className="wt-meta text-primary font-bold">Data backups</span>
        <h2 className="mt-1 wt-display text-xl">
          Point WatchTower at your backups, or say you&apos;re not tracking them.
        </h2>
      </div>

      <p className="font-mono text-xs text-muted-foreground leading-relaxed">
        WatchTower never guesses the path. Pick a folder, a panel webhook, or Not tracking. Or skip
        this and finish from the Backups tab later.
      </p>

      <div className="grid gap-3 sm:grid-cols-3" role="radiogroup" aria-label="Backup tracking choice">
        {CHOICES.map((opt) => (
          <button
            key={opt.id}
            type="button"
            onClick={() => selectChoice(opt.id)}
            className={cn(
              'border p-3 text-left transition-colors cursor-pointer',
              choice === opt.id
                ? 'border-primary bg-[color:var(--wt-accent-soft)] text-primary'
                : 'border-border bg-[color:var(--wt-bg0)] hover:bg-[color:var(--wt-bg2)] text-muted-foreground',
            )}
          >
            <p className="font-heading text-sm font-semibold">{opt.label}</p>
            <p className="mt-1 font-mono text-[0.68rem] leading-tight">{opt.hint}</p>
          </button>
        ))}
      </div>

      {choice === 'folder' ? (
        <div className="space-y-3 border border-border bg-[color:var(--wt-bg0)] p-4">
          <LocalFolderSetup
            compact
            settingsData={settingsQ.data ?? {}}
            onSaved={() => void handleFolderSaved()}
          />
          {saving ? (
            <p className="font-mono text-xs text-muted-foreground">Enabling backup tracking…</p>
          ) : null}
        </div>
      ) : null}

      {choice === 'webhook' ? (
        <div className="space-y-4 border border-border bg-[color:var(--wt-bg0)] p-4">
          <p className="font-mono text-xs text-muted-foreground leading-relaxed">
            For backups on a host panel or in the cloud. Save to get a webhook token, wire your
            panel script, then WatchTower sends a test.
          </p>

          <label className="block text-sm">
            <span className="font-medium text-foreground">Marker file (optional)</span>
            <div className="mt-1.5 flex gap-2">
              <input
                type="text"
                value={markerPath}
                placeholder="watchtower/backup-heartbeat.json"
                onChange={(e) => setMarkerPath(e.target.value)}
                className="min-w-0 flex-1 border border-border bg-[color:var(--wt-bg0)] px-3 py-2 font-mono text-sm outline-none focus:border-primary"
              />
              <MetaButton
                type="button"
                disabled={!canWrite}
                title={canWrite ? undefined : VIEW_ONLY_TITLE}
                onClick={() => setMarkerBrowseOpen(true)}
                className="text-xs shrink-0"
              >
                Browse…
              </MetaButton>
            </div>
            <span className="mt-1 block font-mono text-[0.68rem] text-muted-foreground">
              Relative to the server directory, or browse to pick a path
            </span>
          </label>

          <div>
            <p className="font-mono text-[0.68rem] font-semibold uppercase tracking-wide text-muted-foreground">
              Webhook URLs
            </p>
            <p className="mt-1 font-mono text-[0.68rem] text-muted-foreground">
              Add{' '}
              <code className="rounded bg-[color:var(--wt-bg2)] px-1">
                Authorization: Bearer &lt;token&gt;
              </code>{' '}
              when calling from your panel.
            </p>
            <ul className="mt-2 space-y-1.5">
              {WEBHOOK_EVENTS.map((t) => (
                <li
                  key={t}
                  className="flex flex-wrap items-center justify-between gap-2 border border-border bg-[color:var(--wt-bg2)] px-2.5 py-2"
                >
                  <code className="font-mono text-xs">/api/backups/heartbeat/{t}</code>
                  <button
                    type="button"
                    onClick={() => copyWebhook(t)}
                    className="font-mono text-xs text-muted-foreground hover:text-foreground cursor-pointer"
                  >
                    Copy
                  </button>
                </li>
              ))}
            </ul>
          </div>

          {webhookToken ? (
            <p className="font-mono text-xs text-muted-foreground">
              New token (save somewhere safe):{' '}
              <code className="rounded bg-[color:var(--wt-bg2)] px-1">{webhookToken}</code>
            </p>
          ) : null}

          <MetaButton
            type="button"
            disabled={!canWrite || saving}
            title={canWrite ? undefined : VIEW_ONLY_TITLE}
            onClick={() => void saveWebhook()}
            className="text-xs"
          >
            {saving ? 'Saving…' : 'Save panel tracking & test'}
          </MetaButton>
        </div>
      ) : null}

      {choice === 'not-tracking' ? (
        <div className="space-y-3 border border-border bg-[color:var(--wt-bg0)] p-4">
          <p className="font-mono text-xs text-muted-foreground leading-relaxed">
            No backup alerts or Issues. Saved folder paths stay around if you turn tracking on
            later.
          </p>
          <MetaButton
            type="button"
            disabled={!canWrite || saving}
            title={canWrite ? undefined : VIEW_ONLY_TITLE}
            onClick={() => void saveNotTracking()}
            className="text-xs"
          >
            {saving ? 'Saving…' : 'Save: not tracking'}
          </MetaButton>
        </div>
      ) : null}

      {error ? <p className="font-mono text-xs text-[color:var(--wt-danger)]">{error}</p> : null}
      {info ? <p className="font-mono text-xs text-[color:var(--wt-ok)]">{info}</p> : null}

      <FolderBrowseModal
        open={markerBrowseOpen}
        onClose={() => setMarkerBrowseOpen(false)}
        onSelect={(p) => setMarkerPath(p)}
        title="Choose marker file location"
      />
    </div>
  );
}
