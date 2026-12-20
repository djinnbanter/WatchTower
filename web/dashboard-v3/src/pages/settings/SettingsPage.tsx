import { lazy, Suspense, useEffect, useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Link } from 'wouter';
import { useSearch } from 'wouter/use-browser-location';
import { getJson, postJson } from '../../api/client';
import { KEYS, afterSettingsWrite } from '../../api/keys';
import { POLL } from '../../api/query';
import type { WireAuditLog, WireConfig, WireOpsCache, WireOutbound, WireSettings, WireUpdateCheck } from '../../api/wire.gen';
import { Glyph } from '../../app/Glyph';
import { SETTINGS_GLYPHS } from '../../app/icons';
import { hrefFor, settingsParams, type SettingsPanelId } from '../../app/pages';
import { useSession } from '../../auth/useSession';
import { Button } from '../../kit/Button';
import { ErrorPanel } from '../../kit/ErrorPanel';
import { Skeleton } from '../../kit/Skeleton';
import { useToast } from '../../kit/Toast';
import type { StorageDoc } from '../../storage/storage-view';
import FieldForm, { type FormCtx } from './FieldForm';
import { storageNeedsRecovery } from './engineView';
import {
  HOME_NOTE,
  SAVE_FAILED_BAR,
  UNDO_DONE,
  changedIn,
  editedKeys,
  fieldErrors,
  formWith,
  savedToast,
  sectionFromSearch,
  tileGroups,
  unsavedLine,
  type Edits,
} from './pageModel';
import { SAVE_FAILED, SETTINGS_STALE_LINE, formFromSettings, internetRows, internetStateLine, isFormPanel, settingsLoadState, settingsPageModel, settingsWriteError, toSettingsWritePayload } from './settingsView';
import './engine.css';
import './settings.css';

const AccountPanel = lazy(() => import('./AccountPanels').then((m) => ({ default: m.AccountPanel })));
const SecurityPanel = lazy(() => import('./AccountPanels').then((m) => ({ default: m.SecurityPanel })));
const AppearancePanel = lazy(() => import('./AccountPanels').then((m) => ({ default: m.AppearancePanel })));
const AccountsPanel = lazy(() => import('./AccountsPanels').then((m) => ({ default: m.AccountsPanel })));
const AuditPanel = lazy(() => import('./AccountsPanels').then((m) => ({ default: m.AuditPanel })));
const InternetPanel = lazy(() => import('./InternetPanel'));
const StoragePanel = lazy(() => import('./StoragePanel'));
const DataKeptPanel = lazy(() => import('./DataKeptPanel'));
const AlertsList = lazy(() => import('./AlertsList'));
const CloudPanel = lazy(() => import('./CloudPanel'));
const AboutPanel = lazy(() => import('./AboutPanel'));

const Chevron = ({ dir }: { dir: 'left' | 'right' }) => (
  <svg className="st-ico" width="16" height="16" viewBox="0 0 16 16" aria-hidden="true" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
    <path d={dir === 'left' ? 'M10 3 5 8l5 5' : 'M6 3l5 5-5 5'} />
  </svg>
);

export default function SettingsPage() {
  const search = useSearch();
  const { section } = sectionFromSearch(search);
  const { session } = useSession();
  const qc = useQueryClient();
  const toast = useToast();
  const [edits, setEdits] = useState<Edits>({});
  const [saveError, setSaveError] = useState('');
  const role = session?.role;
  const canWrite = session?.can_write === true;
  const home = !section;

  const settingsQ = useQuery({ queryKey: KEYS.settings, queryFn: () => getJson<WireSettings>('/api/settings'), retry: false });
  const configQ = useQuery({ queryKey: KEYS.config, queryFn: () => getJson<WireConfig>('/api/config'), retry: false });
  const storageQ = useQuery({ queryKey: KEYS.storage, queryFn: () => getJson<StorageDoc>('/api/storage'), refetchInterval: POLL.page });
  const opsQ = useQuery({ queryKey: KEYS.opsCache, queryFn: () => getJson<WireOpsCache>('/api/ops-cache'), retry: false, staleTime: 30_000 });
  const dataKeptQ = useQuery({ queryKey: KEYS.settingsDataKept, queryFn: () => getJson<{ total_bytes?: number }>('/api/settings/data-kept'), enabled: home, retry: false, staleTime: 30_000 });
  const accountsQ = useQuery({ queryKey: KEYS.accounts, queryFn: () => getJson<unknown>('/api/accounts'), enabled: home && role === 'owner', staleTime: 30_000, retry: false });
  const auditQ = useQuery({ queryKey: KEYS.auditLog, queryFn: () => getJson<WireAuditLog>('/api/audit-log'), enabled: home && canWrite, staleTime: 30_000, retry: false });

  const outboundQ = useQuery({ queryKey: KEYS.outbound, queryFn: () => getJson<WireOutbound>('/api/outbound'), enabled: home && role === 'owner', staleTime: 30_000, retry: false });
  const updateQ = useQuery({ queryKey: KEYS.updateCheck, queryFn: () => getJson<WireUpdateCheck>('/api/update/check'), enabled: home && settingsQ.data?.update_check === true, retry: false, staleTime: 60_000 });
  const model = settingsPageModel({ panel: section }, session);
  useEffect(() => {
    document.title = model.documentTitle;
  }, [model.documentTitle]);

  const settings = settingsQ.data;
  const base = useMemo(() => formFromSettings(settings), [settings]);
  const form = useMemo(() => formWith(base, edits), [base, edits]);
  const errors = useMemo(() => fieldErrors(base, edits), [base, edits]);
  const changed = editedKeys(base, edits);
  const hasError = Object.keys(errors).length > 0;

  const save = useMutation({
    mutationFn: (keys: string[]) => postJson('/api/settings', toSettingsWritePayload(form, keys)),
    onSuccess: async (_d, keys) => {
      const before = Object.fromEntries(keys.map((k) => [k, base[k]]));
      const secs = form.ops_log_scan_sec;
      setEdits({});
      setSaveError('');
      await afterSettingsWrite(qc);
      toast.show({
        id: 'settings-saved',
        text: savedToast(secs),
        undo: () => {
          void postJson('/api/settings', toSettingsWritePayload(before, keys))
            .then(() => afterSettingsWrite(qc))
            .then(() => toast.show({ id: 'settings-undone', text: UNDO_DONE }))
            .catch((e) => toast.show({ id: 'settings-undone', text: settingsWriteError(e) }));
        },
      });
    },
    onError: (e) => setSaveError(settingsWriteError(e) || SAVE_FAILED),
  });

  const onEdit = (key: string, value: string | boolean) => setEdits((cur) => ({ ...cur, [key]: value }));
  const ctx: FormCtx = { form, base, edits, errors, role, canWrite, onEdit };

  const load = settingsLoadState(settingsQ, !!settings);
  if (load === 'loading') {
    return (
      <div className="page st-home">
        <Skeleton plate />
      </div>
    );
  }
  if (load === 'error' || !settings) {
    return (
      <div className="page st-home">
        <ErrorPanel what="Settings" asked="the settings" error={settingsQ.error} onRetry={() => void settingsQ.refetch()} />
      </div>
    );
  }

  const stale = load === 'stale' ? (
    <p className="st-stale" role="status">
      {SETTINGS_STALE_LINE}{' '}
      <Button kind="ghost" small onClick={() => void settingsQ.refetch()}>Try again</Button>
    </p>
  ) : null;
  const now = new Date();
  const zone = session?.ui_timezone;
  const notes = {
    now,
    zone,
    daysUntilFull: opsQ.data?.disk_projection?.days_until_full,
    lastBackupAt: opsQ.data?.backups_live?.last_backup?.mtime ? new Date(opsQ.data.backups_live.last_backup.mtime * 1000).toISOString() : undefined,
    modrinthOn: settings.modrinth_lookup === true,
    sparkLoaded: typeof settings.spark_mod_loaded === 'boolean' ? settings.spark_mod_loaded : undefined,
  };

  const bar = changed.length > 0 && canWrite ? (
    <div className="st-bar" role="region" aria-label="Unsaved changes">
      <span>{saveError || unsavedLine(changedIn(changed), hasError)}</span>
      <Button kind="ghost" small onClick={() => { setEdits({}); setSaveError(''); }}>Discard</Button>
      <Button
        small
        className="st-bar-save"
        aria-disabled={hasError || save.isPending}
        title={hasError ? SAVE_FAILED_BAR : undefined}
        onClick={() => { if (!hasError && !save.isPending) save.mutate(changed); }}
      >
        {save.isPending ? 'Saving…' : 'Save changes'}
      </Button>
    </div>
  ) : null;

  if (home) {
    const groups = tileGroups(form, {
      role,
      username: session?.username,
      twoStep: session?.totp_enabled,
      theme: session?.ui_theme,
      accent: session?.ui_accent,
      zone,
      hostname: configQ.data?.hostname,
      port: settings.dashboard_port,
      backupDir: typeof settings.backup_dir === 'string' ? settings.backup_dir : undefined,
      storage: storageQ.data,
      dataKeptBytes: dataKeptQ.data?.total_bytes,
      accounts: accountsQ.data,
      audit: role === 'viewer' ? undefined : auditQ.data,
      canRead: role === 'viewer' ? false : undefined,
      internetLine: role === 'owner' && outboundQ.data ? internetStateLine(internetRows(outboundQ.data)) : undefined,
      version: configQ.data?.mod_version,
      update: settings.update_check === true ? updateQ.data : null,
      now,
    });
    return (
      <div className="page st-home">
        <header className="t-head">
          <h1 className="t-title">Settings</h1>
          <p className="st-note">{HOME_NOTE}</p>
        </header>
        {stale}
        {groups.map((g) => (
          <section key={g.name} className="st-group" aria-label={g.name}>
            <h2>{g.name}</h2>
            <div className="st-tiles">
              {g.tiles.map((t) => (
                <article key={t.id} className="st-tile">
                  <h3>
                    <Glyph d={SETTINGS_GLYPHS[t.id as SettingsPanelId]} size={16} className="st-glyph" />
                    {t.title}
                  </h3>
                  <p className="st-tile-line" title={t.line}>{t.line}</p>
                  <Link href={t.href} className="st-open">{t.openLabel}<Chevron dir="right" /></Link>
                </article>
              ))}
            </div>
          </section>
        ))}
        {bar}
      </div>
    );
  }

  const recovering = section === 'storage' && storageQ.data ? storageNeedsRecovery(storageQ.data) : false;
  const formPanel = isFormPanel(section) ? section : null;
  return (
    <div className="page st-sec">
      {recovering ? null : <Link href={hrefFor('settings')} className="st-back"><Chevron dir="left" />All settings</Link>}
      {recovering ? null : (
        <header>
          <h1 className="t-title st-ptitle">{model.title}</h1>
          <p className="st-lead">{model.lead}</p>
        </header>
      )}
      {stale}
      <Suspense fallback={<Skeleton plate />}>
        {formPanel ? (
          <>
            <FieldForm panel={formPanel} ctx={ctx} notes={notes} hostPanel={{ panel: settings.panel, name: settings.panel_display_name }} />
            {formPanel === 'backups' ? <CloudPanel focus={settingsParams(search).focus === 'cloud'} /> : null}
            {formPanel === 'alerts' ? <AlertsList /> : null}
          </>
        ) : null}
        {section === 'account' ? <AccountPanel /> : null}
        {section === 'security' ? <SecurityPanel /> : null}
        {section === 'appearance' ? <AppearancePanel /> : null}
        {section === 'accounts' ? <AccountsPanel /> : null}
        {section === 'audit' ? <AuditPanel /> : null}
        {section === 'internet' ? <InternetPanel /> : null}
        {section === 'storage' ? <StoragePanel /> : null}
        {section === 'data_kept' ? <DataKeptPanel /> : null}
        {section === 'about' ? <AboutPanel config={configQ.data} settings={settings} storage={storageQ.data} /> : null}
      </Suspense>
      {bar}
    </div>
  );
}
