import { useState, useMemo, useEffect } from 'react';
import { useQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { api, apiFetch } from '../api/client';
import { keys, invalidate } from '../api/query-keys';
import { DeskPage } from './layout/DeskPage';
import { PageHeader } from './PageHero';
import { Plate } from './Plate';
import { MetaButton, MetaLink } from '@/components/ui/desk';
import { Badge } from '@/components/ui/badge';
import {
  ServerCog,
  SlidersHorizontal,
  Wrench,
  AlertTriangle,
  Shield,
  Package,
  Users,
  ScrollText,
  Info,
  Lock,
  Bell,
  Activity,
  HardDrive,
  Plus,
  Download,
  CheckCircle2,
  Save,
  Check,
  Search,
  Sliders,
  Sparkles,
  ExternalLink,
  Palette,
  Sun,
  Moon,
  Laptop,
  Tv,
  Clock,
} from 'lucide-react';
import { asRecord, bool, cn, num, str, timeAgo, totpQrSrc } from '@/lib/utils';
import { useNav } from '../nav';
import { relaunchSetupWizard } from '@/features/wizard/persist';
import { useTheme } from '../theme';
import { useDashboardTimezone } from '@/app/timezone';
import { HeroTabNav } from '@/ui/patterns';
import { useSessionStore } from '@/app/session-store';
import {
  LOCAL_FIRST_STAMP,
  useCanWrite,
  useIsOwner,
  VIEW_ONLY_TITLE,
} from '@/app/permissions';
import {
  BIND_EXPOSED_COPY,
  BIND_WIKI_SLUG,
  shouldShowBindWarning,
} from '@/app/bind-warning';
import { parseAuditRows, describeAuditEvent } from '../features/settings/audit-log-helpers';
import { accountErrorMessage, parseAccounts } from '../features/settings/accounts-panel';
import { parseUpdateCheck, updateCheckSentence } from '../features/settings/update-check';
import { SelfMinecraftLink } from '../features/settings/minecraft-link';
import {
  formsEqual,
  pickEditable,
  toSettingsWritePayload,
} from '../features/settings/conf-payload';
import { ACCENT_PRESETS } from '../app/accents';
import { ArcGauge, HashMeter } from './charts';

type SettingsTab =
  | 'general'
  | 'appearance'
  | 'monitoring'
  | 'backups'
  | 'alerts'
  | 'security'
  | 'integrations'
  | 'accounts'
  | 'audit'
  | 'about';

const TABS: { id: SettingsTab; label: string; icon: any }[] = [
  { id: 'general', label: 'General', icon: ServerCog },
  { id: 'appearance', label: 'Appearance', icon: Palette },
  { id: 'monitoring', label: 'Monitoring', icon: SlidersHorizontal },
  { id: 'backups', label: 'Backups', icon: Wrench },
  { id: 'alerts', label: 'Alerts', icon: Bell },
  { id: 'security', label: 'Security & 2FA', icon: Shield },
  { id: 'integrations', label: 'Integrations', icon: Package },
  { id: 'accounts', label: 'Accounts', icon: Users },
  { id: 'audit', label: 'Audit Log', icon: ScrollText },
  { id: 'about', label: 'About', icon: Info },
];

const VALID_TABS = new Set<string>(TABS.map((t) => t.id));

export function Settings() {
  const { params, setRoute, setPage } = useNav();
  const queryClient = useQueryClient();
  const rawPanel = typeof params.panel === 'string' ? params.panel : '';
  const initialTab: SettingsTab = VALID_TABS.has(rawPanel)
    ? (rawPanel as SettingsTab)
    : 'general';
  const [tab, setTabState] = useState<SettingsTab>(initialTab);

  useEffect(() => {
    if (params.panel && typeof params.panel === 'string' && VALID_TABS.has(params.panel) && params.panel !== tab) {
      setTabState(params.panel as SettingsTab);
    }
  }, [params.panel, tab]);

  const setTab = (nextTab: SettingsTab) => {
    setTabState(nextTab);
    setRoute({ panel: nextTab });
  };

  const {
    themeMode,
    resolvedTheme,
    accent,
    density,
    scanlines,
    clock24h,
    setThemeMode,
    setAccent,
    setDensity,
    setScanlines,
    setClock24h,
  } = useTheme();

  const { preference, resolvedZone, setBrowser, setUtc, setIana, availableZones } =
    useDashboardTimezone();
  const tzMode = preference.mode === 'iana' ? 'iana' : preference.mode;
  const tzZoneValue =
    preference.mode === 'iana' ? preference.zone || resolvedZone : resolvedZone;

  // TanStack Queries
  const settingsQ = useQuery({ queryKey: keys.settings, queryFn: api.settings, retry: false });
  const accountsQ = useQuery({ queryKey: keys.accounts, queryFn: api.accounts, retry: false });
  const auditQ = useQuery({ queryKey: keys.auditLog, queryFn: () => apiFetch<any>('/api/audit-log'), retry: false });
  const updateQ = useQuery({
    queryKey: keys.updateCheck,
    queryFn: api.updateCheck,
    staleTime: Infinity,
    retry: false,
  });
  const configQ = useQuery({
    queryKey: keys.config,
    queryFn: api.config,
    retry: false,
  });
  const intelPacksQ = useQuery({
    queryKey: keys.intelPacks,
    queryFn: api.intelPacks,
    retry: false,
  });
  const [intelPackCheckMessage, setIntelPackCheckMessage] = useState<string | null>(null);
  const intelPackCheckMutation = useMutation({
    mutationFn: () => api.intelPackCheck(),
    onSuccess: (res) => {
      const body = asRecord(res);
      const message = str(body.message);
      if (message) setIntelPackCheckMessage(message);
      void queryClient.invalidateQueries({ queryKey: keys.intelPacks });
    },
  });
  const checkToggleMutation = useMutation({
    mutationFn: ({ key, enabled }: { key: string; enabled: boolean }) =>
      api.saveSettings({ checks: { [key]: enabled } }),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: keys.settings });
    },
  });
  const settingsChecks = useMemo(() => {
    if (!settingsQ.isSuccess) return null;
    const raw = asRecord(settingsQ.data).checks;
    return Array.isArray(raw) ? raw : null;
  }, [settingsQ.data, settingsQ.isSuccess]);
  const updateView = parseUpdateCheck(updateQ.data ?? null);
  const showBind = shouldShowBindWarning(
    configQ.data ?? null,
    typeof window !== 'undefined' ? window.location.search : '',
  );
  const updateSentence =
    updateQ.isError && !updateView.error
      ? 'Could not reach GitHub/Modrinth. Offline is allowed.'
      : updateCheckSentence(updateView);

  const session = useSessionStore((s) => s.session);
  const canWrite = useCanWrite();
  const isOwner = useIsOwner();
  const totpEnabled = !!(session?.totp_enabled || session?.totpEnabled);

  // Settings form state
  const [form, setForm] = useState<Record<string, any>>({});
  const [serverForm, setServerForm] = useState<Record<string, any>>({});
  const [saveAck, setSaveAck] = useState(false);
  const [saveError, setSaveError] = useState<string | null>(null);

  useEffect(() => {
    if (settingsQ.data) {
      const next = settingsQ.data as Record<string, any>;
      setForm(next);
      setServerForm(next);
    }
  }, [settingsQ.data]);

  const dirty = useMemo(
    () => !formsEqual(pickEditable(form), pickEditable(serverForm)),
    [form, serverForm],
  );

  const updateField = (key: string, val: any) => {
    setSaveAck(false);
    setSaveError(null);
    setForm((prev) => ({ ...prev, [key]: val }));
  };

  const saveMutation = useMutation({
    mutationFn: (payload: Record<string, any>) =>
      api.saveSettings(toSettingsWritePayload(payload)),
    onSuccess: () => {
      setSaveAck(true);
      setServerForm(form);
      for (const queryKey of invalidate.afterSettingsSave) {
        void queryClient.invalidateQueries({ queryKey });
      }
      setTimeout(() => setSaveAck(false), 3000);
    },
    onError: (err: any) => {
      setSaveError(err?.message || 'Failed to save settings.');
    },
  });

  // Security / 2FA State
  const [totpStep, setTotpStep] = useState<'idle' | 'qr' | 'codes'>('idle');
  const [qrData, setQrData] = useState<Record<string, unknown> | null>(null);
  const [totpCode, setTotpCode] = useState('');
  const [totpError, setTotpError] = useState<string | null>(null);
  const [recoveryCodes, setRecoveryCodes] = useState<string[]>([]);
  const [disablePw, setDisablePw] = useState('');
  const [disableCode, setDisableCode] = useState('');
  const [localTotpOn, setLocalTotpOn] = useState(totpEnabled);
  const qrSrc = totpQrSrc(qrData);
  const [currentPw, setCurrentPw] = useState('');
  const [newPw, setNewPw] = useState('');
  const [confirmPw, setConfirmPw] = useState('');
  const [pwMsg, setPwMsg] = useState<{ ok?: boolean; text: string } | null>(null);

  useEffect(() => {
    setLocalTotpOn(totpEnabled);
  }, [totpEnabled]);

  const passwordMutation = useMutation({
    mutationFn: () => {
      if (!currentPw || !newPw) throw new Error('Please fill in current and new password.');
      if (newPw !== confirmPw) throw new Error('New passwords do not match.');
      return api.changePassword(currentPw, newPw);
    },
    onSuccess: () => {
      setCurrentPw('');
      setNewPw('');
      setConfirmPw('');
      setPwMsg({ ok: true, text: 'Password updated.' });
    },
    onError: (err: unknown) => {
      setPwMsg({
        text: err instanceof Error ? err.message.replace(/^\d+\s+\S+:\s*/, '') : 'Password change failed.',
      });
    },
  });

  const totpSetupMutation = useMutation({
    mutationFn: () => api.totpSetup(),
    onSuccess: (res) => {
      setQrData(asRecord(res));
      setTotpStep('qr');
      setTotpError(null);
    },
    onError: (err: unknown) => {
      setTotpError(err instanceof Error ? err.message.replace(/^\d+\s+\S+:\s*/, '') : 'Setup failed.');
    },
  });

  const totpConfirmMutation = useMutation({
    mutationFn: () => api.totpConfirm(totpCode),
    onSuccess: (res) => {
      const body = asRecord(res);
      const codes = body.recovery_codes;
      setRecoveryCodes(Array.isArray(codes) ? codes.filter((c): c is string => typeof c === 'string') : []);
      setTotpStep('codes');
      setLocalTotpOn(true);
      setTotpError(null);
    },
    onError: (err: unknown) => {
      setTotpError(err instanceof Error ? err.message.replace(/^\d+\s+\S+:\s*/, '') : 'Confirmation failed.');
    },
  });

  const totpDisableMutation = useMutation({
    mutationFn: () => api.totpDisable(disablePw, disableCode),
    onSuccess: () => {
      setDisablePw('');
      setDisableCode('');
      setTotpStep('idle');
      setLocalTotpOn(false);
      setQrData(null);
      setTotpError(null);
      setPwMsg({ ok: true, text: 'Two-factor authentication disabled.' });
    },
    onError: (err: unknown) => {
      setTotpError(err instanceof Error ? err.message.replace(/^\d+\s+\S+:\s*/, '') : 'Disable failed.');
    },
  });

  // Accounts state & modal
  const [showAddAccount, setShowAddAccount] = useState(false);
  const [newUsername, setNewUsername] = useState('');
  const [newRole, setNewRole] = useState<'owner' | 'admin' | 'viewer'>('admin');
  const [accountFormError, setAccountFormError] = useState('');
  const [accountRowErrors, setAccountRowErrors] = useState<Record<string, string>>({});
  const [tempPassword, setTempPassword] = useState<{ username: string; password: string } | null>(null);
  const [confirmAccount, setConfirmAccount] = useState<{ id: string; kind: 'disable' | 'enable' | 'remove' | 'reset' } | null>(null);

  const accountsList = useMemo(
    () => (accountsQ.data ? parseAccounts(asRecord(accountsQ.data)) : []),
    [accountsQ.data],
  );

  const invalidateAccounts = () => {
    for (const queryKey of invalidate.afterAccountsChange) {
      void queryClient.invalidateQueries({ queryKey });
    }
  };

  const createAccountMutation = useMutation({
    mutationFn: () => api.createAccount(newUsername.trim(), newRole),
    onSuccess: (res) => {
      const body = asRecord(res);
      const password = str(body.temp_password);
      const username = str(body.username, newUsername.trim());
      setNewUsername('');
      setAccountFormError('');
      setShowAddAccount(false);
      if (password) setTempPassword({ username, password });
      invalidateAccounts();
    },
    onError: (err: unknown) => setAccountFormError(accountErrorMessage(err)),
  });

  const updateAccountMutation = useMutation({
    mutationFn: (args: {
      id: string;
      patch: {
        disabled?: boolean;
        role?: string;
        mods_mutate?: boolean;
        mods_disable?: boolean;
        mods_config?: boolean;
        crashes_review?: boolean;
        support_compose?: boolean;
      };
    }) => api.updateAccount(args.id, args.patch),
    onSuccess: (_res, vars) => {
      setAccountRowErrors((prev) => {
        const next = { ...prev };
        delete next[vars.id];
        return next;
      });
      setConfirmAccount(null);
      invalidateAccounts();
    },
    onError: (err: unknown, vars) => {
      setAccountRowErrors((prev) => ({ ...prev, [vars.id]: accountErrorMessage(err) }));
      setConfirmAccount(null);
    },
  });

  const resetAccountMutation = useMutation({
    mutationFn: (id: string) => api.resetAccountPassword(id),
    onSuccess: (res, id) => {
      const body = asRecord(res);
      const password = str(body.temp_password);
      const row = accountsList.find((a) => a.id === id);
      setConfirmAccount(null);
      setAccountRowErrors((prev) => {
        const next = { ...prev };
        delete next[id];
        return next;
      });
      if (password) setTempPassword({ username: row?.username ?? 'account', password });
      invalidateAccounts();
    },
    onError: (err: unknown, id) => {
      setAccountRowErrors((prev) => ({ ...prev, [id]: accountErrorMessage(err) }));
      setConfirmAccount(null);
    },
  });

  const deleteAccountMutation = useMutation({
    mutationFn: (id: string) => api.deleteAccount(id),
    onSuccess: (_res, id) => {
      setConfirmAccount(null);
      setAccountRowErrors((prev) => {
        const next = { ...prev };
        delete next[id];
        return next;
      });
      invalidateAccounts();
    },
    onError: (err: unknown, id) => {
      setAccountRowErrors((prev) => ({ ...prev, [id]: accountErrorMessage(err) }));
      setConfirmAccount(null);
    },
  });

  const accountsBusy =
    createAccountMutation.isPending ||
    updateAccountMutation.isPending ||
    resetAccountMutation.isPending ||
    deleteAccountMutation.isPending;

  // Audit log state & filters
  const [auditBand, setAuditBand] = useState<'all' | 'changes' | 'accounts' | 'signins' | 'blocked'>('all');
  const [auditSearch, setAuditSearch] = useState('');

  const auditRows = useMemo(
    () => parseAuditRows(asRecord(auditQ.data ?? {})),
    [auditQ.data],
  );

  const filteredAudit = useMemo(() => {
    return auditRows.filter((item) => {
      if (auditBand === 'changes' && !item.event.includes('changed') && !item.event.includes('mod_') && !item.event.includes('acked')) return false;
      if (auditBand === 'accounts' && !item.event.includes('account')) return false;
      if (auditBand === 'signins' && !item.event.includes('login') && !item.event.includes('logout') && !item.event.includes('totp') && !item.event.includes('password')) return false;
      if (auditBand === 'blocked' && item.result !== 'denied' && item.result !== 'failed') return false;
      if (auditSearch.trim()) {
        const query = auditSearch.toLowerCase();
        const summary = describeAuditEvent(item);
        return (
          item.actor?.toLowerCase().includes(query) ||
          item.event?.toLowerCase().includes(query) ||
          (item.detail ?? '').toLowerCase().includes(query) ||
          summary.toLowerCase().includes(query)
        );
      }
      return true;
    });
  }, [auditRows, auditBand, auditSearch]);

  const handleExportAuditCsv = () => {
    const header = 'Timestamp,Event,Actor,Role,Detail,Result\n';
    const rows = filteredAudit
      .map((e: any) => `"${e.at}","${e.event}","${e.actor}","${e.role || ''}","${e.detail || ''}","${e.result}"`)
      .join('\n');
    const blob = new Blob([header + rows], { type: 'text/csv;charset=utf-8;' });
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = `watchtower-audit-log-${new Date().toISOString().slice(0, 10)}.csv`;
    link.click();
    URL.revokeObjectURL(url);
  };

  return (
    <DeskPage>
      <PageHeader
        group="System"
        title="Settings & System Configuration"
        sub="Thresholds, retention policy, TOTP security, multi-user RBAC, and audit log."
        aside={
          <div className="flex items-center gap-2">
            {saveAck && (
              <span className="font-mono text-xs text-[color:var(--wt-ok)] flex items-center gap-1">
                <Check size={13} /> Saved
              </span>
            )}
            {saveError && (
              <span className="font-mono text-xs text-destructive flex items-center gap-1">
                <AlertTriangle size={13} /> {saveError}
              </span>
            )}
            {['general', 'monitoring', 'backups', 'alerts', 'integrations'].includes(tab) && (
              <MetaButton
                type="button"
                onClick={() => saveMutation.mutate(pickEditable(form))}
                disabled={saveMutation.isPending || !dirty || !canWrite}
                title={canWrite ? undefined : VIEW_ONLY_TITLE}
                className="bg-accent font-semibold text-accent-foreground text-xs"
              >
                <Save size={13} className="mr-1.5 inline" />
                {saveMutation.isPending ? 'Saving...' : 'Save Changes'}
              </MetaButton>
            )}
          </div>
        }
      />

      <div className="overflow-x-auto">
        <HeroTabNav
          layoutGroupId="settings-section"
          aria-label="Settings sections"
          items={TABS.map((t) => {
            const Icon = t.icon;
            return {
              id: t.id,
              label: (
                <>
                  <Icon size={13} className="wt-hero-tab__icon" aria-hidden />
                  {t.label}
                </>
              ),
              count: t.id === 'accounts' ? accountsList.length : undefined,
            };
          })}
          value={tab}
          onChange={(id) => setTab(id as SettingsTab)}
          stretch
          embedded
          size="sm"
          scroll
        />
      </div>

      {/* PANEL 1: GENERAL */}
      {tab === 'general' && (
        <div className="grid gap-4 lg:grid-cols-2 wt-tab-enter">
          <Plate className="p-5 space-y-4">
            <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2 border-b border-border pb-2">
              <ServerCog size={15} className="text-primary" /> Server Identification & Networking
            </h3>
            <div className="space-y-3 font-mono text-xs">
              <p className="text-[0.68rem] text-muted-foreground">
                Detected for this install — not edited here.
              </p>
              <div>
                <label className="block text-muted-foreground mb-1">Server Host / Display Name</label>
                <div className="h-8 w-full border border-border bg-muted/10 px-3 flex items-center text-foreground">
                  {str(form.hostname) || '—'}
                </div>
              </div>
              <div className="grid grid-cols-2 gap-3">
                <div>
                  <label className="block text-muted-foreground mb-1">Embedded Port</label>
                  <div className="h-8 w-full border border-border bg-muted/10 px-3 flex items-center text-foreground">
                    {num(form.dashboard_port) ? String(num(form.dashboard_port)) : '—'}
                  </div>
                </div>
                <div>
                  <label className="block text-muted-foreground mb-1">Lookback Window</label>
                  <div className="h-8 w-full border border-border bg-muted/10 px-3 flex items-center text-foreground">
                    {num(form.lookback_hours) ? `${num(form.lookback_hours)} hours` : '—'}
                  </div>
                </div>
              </div>
              <p className="text-[0.68rem] text-muted-foreground">
                Change dashboard port in watchtower-common.toml, then restart. Prefer localhost or SSH tunnel — do not expose directly to open internet.
              </p>
            </div>
          </Plate>

          <Plate className="p-5 space-y-4">
            <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2 border-b border-border pb-2">
              <Sliders size={15} className="text-primary" /> Display & UI Preferences
            </h3>
            <div className="space-y-3 font-mono text-xs">
              <label className="flex items-center justify-between gap-2 text-foreground cursor-pointer p-2 border border-border bg-muted/10">
                <div>
                  <span className="font-bold">Modrinth Update Checking</span>
                  <p className="text-[0.68rem] text-muted-foreground">Check Modrinth periodically for new mod releases and security updates</p>
                </div>
                <input
                  type="checkbox"
                  checked={form.update_check ?? true}
                  onChange={(e) => updateField('update_check', e.target.checked)}
                  className="rounded-none h-4 w-4"
                />
              </label>
              <label className="flex items-center justify-between gap-2 text-foreground cursor-pointer p-2 border border-border bg-muted/10">
                <div>
                  <span className="font-bold">Metrics Context Banner</span>
                  <p className="text-[0.68rem] text-muted-foreground">Show operational takeaways above live performance charts</p>
                </div>
                <input
                  type="checkbox"
                  checked={form.metrics_context_banner ?? true}
                  onChange={(e) => updateField('metrics_context_banner', e.target.checked)}
                  className="rounded-none h-4 w-4"
                />
              </label>
            </div>
          </Plate>

          {/* Minecraft In-Game Player Account Link */}
          <Plate className="p-5 space-y-3 font-mono text-xs lg:col-span-2">
            <SelfMinecraftLink />
          </Plate>
        </div>
      )}

      {/* PANEL 2: APPEARANCE & PERSONALIZATION */}
      {tab === 'appearance' && (
        <div className="space-y-4 wt-tab-enter">
          {/* Surface Theme Selection Cards */}
          <Plate className="p-5 space-y-4">
            <div className="flex items-center justify-between border-b border-border pb-2">
              <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2">
                <Palette size={15} className="text-primary" /> Surface Theme Mode
              </h3>
              <span className="font-mono text-xs text-muted-foreground">
                Active: <span className="text-foreground font-bold uppercase">{themeMode}</span> ({resolvedTheme})
              </span>
            </div>

            <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
              {[
                {
                  id: 'dark' as const,
                  label: 'Dark Tactical',
                  sub: 'Industrial slate (#141416)',
                  icon: Moon,
                  previewBg: 'bg-[#141416]',
                  previewCard: 'bg-[#1c1c20]',
                  previewLine: 'border-[#3f3f46]',
                  previewText: 'text-[#f4f4f5]',
                },
                {
                  id: 'black' as const,
                  label: 'Black (OLED)',
                  sub: 'Pure pitch black (#000000)',
                  icon: Sparkles,
                  previewBg: 'bg-[#000000]',
                  previewCard: 'bg-[#09090b]',
                  previewLine: 'border-[#27272a]',
                  previewText: 'text-[#fafafa]',
                },
                {
                  id: 'light' as const,
                  label: 'Swiss Light Print',
                  sub: 'Cool paper print (#f4f4f5)',
                  icon: Sun,
                  previewBg: 'bg-[#f4f4f5]',
                  previewCard: 'bg-[#ffffff]',
                  previewLine: 'border-[#d4d4d8]',
                  previewText: 'text-[#18181b]',
                },
                {
                  id: 'system' as const,
                  label: 'System OS Sync',
                  sub: 'Follows operating system',
                  icon: Laptop,
                  previewBg: 'bg-[#141416]',
                  previewCard: 'bg-[#1c1c20]',
                  previewLine: 'border-[#3f3f46]',
                  previewText: 'text-[#f4f4f5]',
                },
              ].map((t) => {
                const Icon = t.icon;
                const isSelected = themeMode === t.id;
                return (
                  <div
                    key={t.id}
                    onClick={() => setThemeMode(t.id)}
                    className={cn(
                      'cursor-pointer border p-3.5 space-y-3 transition-all select-none',
                      isSelected
                        ? 'border-primary bg-[color:var(--wt-accent-soft)] ring-1 ring-primary'
                        : 'border-border bg-card hover:border-border/80 hover:bg-muted/30',
                    )}
                  >
                    {/* Mini Wireframe Preview */}
                    <div
                      className={cn(
                        'h-20 w-full border p-2 flex flex-col justify-between overflow-hidden relative',
                        t.previewBg,
                        t.previewLine,
                      )}
                    >
                      <div className="flex items-center justify-between">
                        <div className="flex items-center gap-1">
                          <span className="h-1.5 w-1.5 rounded-full bg-primary" />
                          <div className={cn('h-1.5 w-8 rounded-none bg-muted-foreground/40')} />
                        </div>
                        <span className="font-mono text-[0.55rem] text-muted-foreground">WT</span>
                      </div>
                      <div className="grid grid-cols-2 gap-1">
                        <div className={cn('h-7 border p-1', t.previewCard, t.previewLine)}>
                          <div className="h-1 w-5 bg-primary/70 mb-1" />
                          <div className="h-2 w-8 bg-muted-foreground/30" />
                        </div>
                        <div className={cn('h-7 border p-1', t.previewCard, t.previewLine)}>
                          <div className="h-1 w-4 bg-[color:var(--wt-ok)] mb-1" />
                          <div className="h-2 w-7 bg-muted-foreground/30" />
                        </div>
                      </div>
                      {isSelected ? (
                        <div className="absolute top-1 right-1 h-4 w-4 bg-primary flex items-center justify-center">
                          <Check size={10} className="text-primary-foreground stroke-[3]" />
                        </div>
                      ) : null}
                    </div>

                    <div className="flex items-center justify-between">
                      <div className="space-y-0.5">
                        <div className="flex items-center gap-1.5">
                          <Icon size={13} className={isSelected ? 'text-primary' : 'text-muted-foreground'} />
                          <span className="font-mono text-xs font-bold text-foreground">{t.label}</span>
                        </div>
                        <p className="text-[0.68rem] text-muted-foreground">{t.sub}</p>
                      </div>
                    </div>
                  </div>
                );
              })}
            </div>
          </Plate>

          {/* Accent Color Palette Studio with Live Preview */}
          <div className="grid gap-4 lg:grid-cols-12">
            {/* Color Swatch Picker */}
            <Plate className="p-5 space-y-4 lg:col-span-7">
              <div className="flex items-center justify-between border-b border-border pb-2">
                <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2">
                  <Palette size={15} className="text-primary" /> Industrial Accent Palette
                </h3>
                <span className="font-mono text-xs font-bold uppercase text-primary">
                  {ACCENT_PRESETS.find((p) => p.id === accent)?.label ?? accent}
                </span>
              </div>
              <p className="font-mono text-xs text-muted-foreground">
                Calibrated operational color presets that dynamically theme buttons, active instruments, dials, and highlights.
              </p>

              <div className="grid grid-cols-2 gap-2.5 sm:grid-cols-4">
                {ACCENT_PRESETS.map((p) => {
                  const isSelected = accent === p.id;
                  return (
                    <button
                      key={p.id}
                      type="button"
                      onClick={() => setAccent(p.id)}
                      className={cn(
                        'flex flex-col items-start p-2.5 border text-left transition-all relative select-none',
                        isSelected
                          ? 'border-foreground bg-muted/60 shadow-xs ring-1 ring-foreground/60'
                          : 'border-border bg-card hover:bg-muted/30 hover:border-border/80',
                      )}
                    >
                      <div className="flex items-center justify-between w-full mb-2">
                        <span
                          className="h-4 w-4 rounded-full border border-black/30 shadow-xs flex items-center justify-center"
                          style={{ backgroundColor: p.swatch }}
                        >
                          {isSelected ? <Check size={10} className="text-black stroke-[3]" /> : null}
                        </span>
                        <span className="font-mono text-[0.62rem] text-muted-foreground uppercase">{p.id}</span>
                      </div>
                      <span className="font-mono text-xs font-semibold text-foreground truncate w-full">
                        {p.label}
                      </span>
                      <span className="font-mono text-[0.62rem] text-muted-foreground">{p.swatch}</span>
                    </button>
                  );
                })}
              </div>
            </Plate>

            {/* Live Instrument Preview */}
            <Plate className="p-5 space-y-4 lg:col-span-5 bg-[color:var(--wt-bg1)]">
              <div className="flex items-center justify-between border-b border-border pb-2">
                <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2">
                  <Tv size={15} className="text-primary" /> Live Instrument Preview
                </h3>
                <Badge variant="outline" className="font-mono text-[0.62rem] border-primary text-primary">
                  Accent In Action
                </Badge>
              </div>

              <div className="space-y-4">
                <div className="flex items-center justify-center p-3 border border-border/80 bg-background/50">
                  <ArcGauge
                    value={20.0}
                    max={20.0}
                    label="TELEMETRY"
                    unit=""
                    ink="var(--wt-accent)"
                    size={130}
                  />
                </div>

                <div className="space-y-1.5 font-mono text-xs">
                  <div className="flex justify-between text-[0.68rem] text-muted-foreground">
                    <span>Memory Allocation (Heap)</span>
                    <span className="font-bold text-foreground">66%</span>
                  </div>
                  <HashMeter value={66} ink="var(--wt-accent)" />
                </div>

                <div className="flex items-center justify-between gap-2 pt-1 border-t border-border/60">
                  <button
                    type="button"
                    className="flex-1 bg-primary text-primary-foreground font-mono text-xs font-bold py-1.5 px-3 uppercase tracking-wider hover:opacity-90 transition-opacity"
                  >
                    Action Button
                  </button>
                  <span className="font-mono text-xs text-muted-foreground">
                    Live UI Preview
                  </span>
                </div>
              </div>
            </Plate>
          </div>

          {/* Display & Triage Personalizations */}
          <Plate className="p-5 space-y-4">
            <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2 border-b border-border pb-2">
              <Sliders size={15} className="text-primary" /> Interface & Triage Personalizations
            </h3>

            <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3 font-mono text-xs">
              {/* Display Density */}
              <div className="p-3.5 border border-border bg-card space-y-2">
                <div className="flex items-center justify-between">
                  <span className="font-bold text-foreground">Display Density</span>
                  <span className="text-[0.68rem] text-primary font-bold uppercase">{density}</span>
                </div>
                <p className="text-[0.68rem] text-muted-foreground">
                  Adjust row spacing and table padding for multi-monitor command desks.
                </p>
                <div className="grid grid-cols-2 gap-1.5 pt-1">
                  <button
                    type="button"
                    onClick={() => setDensity('default')}
                    className={cn(
                      'py-1 text-center border font-mono text-xs transition-colors',
                      density === 'default'
                        ? 'border-primary bg-primary/10 text-primary font-bold'
                        : 'border-border text-muted-foreground hover:text-foreground',
                    )}
                  >
                    Default
                  </button>
                  <button
                    type="button"
                    onClick={() => setDensity('compact')}
                    className={cn(
                      'py-1 text-center border font-mono text-xs transition-colors',
                      density === 'compact'
                        ? 'border-primary bg-primary/10 text-primary font-bold'
                        : 'border-border text-muted-foreground hover:text-foreground',
                    )}
                  >
                    Compact
                  </button>
                </div>
              </div>

              {/* CRT Scanlines Overlay */}
              <div className="p-3.5 border border-border bg-card space-y-2">
                <div className="flex items-center justify-between">
                  <span className="font-bold text-foreground">CRT Terminal Scanlines</span>
                  <input
                    type="checkbox"
                    checked={scanlines}
                    onChange={(e) => setScanlines(e.target.checked)}
                    className="h-4 w-4 rounded-none cursor-pointer"
                  />
                </div>
                <p className="text-[0.68rem] text-muted-foreground">
                  Renders subtle vintage CRT phosphor horizontal raster lines across dark surfaces.
                </p>
                <span className="inline-block font-mono text-[0.62rem] text-muted-foreground">
                  Status: {scanlines ? 'ENABLED (DARK/OLED)' : 'DISABLED'}
                </span>
              </div>

              {/* Military Clock Format */}
              <div className="p-3.5 border border-border bg-card space-y-2">
                <div className="flex items-center justify-between">
                  <span className="font-bold text-foreground">Time & Clock Format</span>
                  <Clock size={13} className="text-primary" />
                </div>
                <p className="text-[0.68rem] text-muted-foreground">
                  Display timestamps across logs, incidents, and the desk in 24h military or standard 12h.
                </p>
                <div className="grid grid-cols-2 gap-1.5 pt-1">
                  <button
                    type="button"
                    onClick={() => setClock24h(true)}
                    className={cn(
                      'py-1 text-center border font-mono text-xs transition-colors',
                      clock24h
                        ? 'border-primary bg-primary/10 text-primary font-bold'
                        : 'border-border text-muted-foreground hover:text-foreground',
                    )}
                  >
                    24-Hour (14:30)
                  </button>
                  <button
                    type="button"
                    onClick={() => setClock24h(false)}
                    className={cn(
                      'py-1 text-center border font-mono text-xs transition-colors',
                      !clock24h
                        ? 'border-primary bg-primary/10 text-primary font-bold'
                        : 'border-border text-muted-foreground hover:text-foreground',
                    )}
                  >
                    12-Hour (2:30 PM)
                  </button>
                </div>
              </div>
            </div>
          </Plate>

          <Plate className="p-5 space-y-4">
            <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2 border-b border-border pb-2">
              <Clock size={15} className="text-primary" /> Timezone
            </h3>
            <p className="font-mono text-xs text-muted-foreground">
              Browser-local only — Schedule and restart advice times. Backend data stays UTC. Resolved:{' '}
              <span className="text-foreground font-bold">{resolvedZone}</span>
            </p>
            <div className="grid grid-cols-3 gap-2 font-mono text-xs">
              <button
                type="button"
                onClick={() => setBrowser()}
                className={cn(
                  'border px-2 py-1.5 text-center transition-colors',
                  tzMode === 'browser'
                    ? 'border-primary bg-accent text-accent-foreground font-semibold'
                    : 'border-border text-muted-foreground',
                )}
              >
                Browser Local
              </button>
              <button
                type="button"
                onClick={() => setUtc()}
                className={cn(
                  'border px-2 py-1.5 text-center transition-colors',
                  tzMode === 'utc'
                    ? 'border-primary bg-accent text-accent-foreground font-semibold'
                    : 'border-border text-muted-foreground',
                )}
              >
                UTC
              </button>
              <button
                type="button"
                onClick={() => setIana(tzZoneValue || resolvedZone || 'UTC')}
                className={cn(
                  'border px-2 py-1.5 text-center transition-colors',
                  tzMode === 'iana'
                    ? 'border-primary bg-accent text-accent-foreground font-semibold'
                    : 'border-border text-muted-foreground',
                )}
              >
                Specific Zone
              </button>
            </div>
            <div>
              <label className="block text-muted-foreground mb-1 font-mono text-xs">IANA zone</label>
              <select
                disabled={tzMode !== 'iana'}
                value={tzZoneValue}
                onChange={(e) => setIana(e.target.value)}
                className="h-8 w-full border border-border bg-card px-2 text-foreground focus:border-primary focus:outline-none disabled:opacity-50 font-mono text-xs"
              >
                {availableZones.map((z) => (
                  <option key={z} value={z}>
                    {z}
                  </option>
                ))}
              </select>
            </div>
          </Plate>
        </div>
      )}

      {/* PANEL 3: MONITORING */}
      {tab === 'monitoring' && (
        <div className="grid gap-4 lg:grid-cols-2 wt-tab-enter">
          <Plate className="p-5 space-y-4">
            <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2 border-b border-border pb-2">
              <Activity size={15} className="text-primary" /> Tick Rate & Lag Thresholds
            </h3>
            <div className="space-y-3 font-mono text-xs">
              <div>
                <label className="block text-muted-foreground mb-1">TPS Warning Floor</label>
                <div className="flex items-center gap-2">
                  <input
                    type="number"
                    step="0.1"
                    value={form.tps_warn ?? 19.5}
                    onChange={(e) => updateField('tps_warn', Number(e.target.value))}
                    className="h-8 w-28 border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                  />
                  <span className="text-muted-foreground">TPS (Flags severe tick drops &lt; target)</span>
                </div>
              </div>
              <div>
                <label className="block text-muted-foreground mb-1">MSPT Warning Ceiling</label>
                <div className="flex items-center gap-2">
                  <input
                    type="number"
                    value={form.mspt_warn ?? 50}
                    onChange={(e) => updateField('mspt_warn', Number(e.target.value))}
                    className="h-8 w-28 border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                  />
                  <span className="text-muted-foreground">ms (50ms = full 20.0 TPS tick budget)</span>
                </div>
              </div>
              <div>
                <label className="block text-muted-foreground mb-1">CPU Display Normalization</label>
                <select
                  value={str(form.cpu_display) || 'auto'}
                  onChange={(e) => updateField('cpu_display', e.target.value)}
                  className="h-8 w-full border border-border bg-card px-2 text-foreground focus:border-primary focus:outline-none"
                >
                  <option value="auto">Auto (Smart Cores + Host Normalization)</option>
                  <option value="host_pct">Host Total % (0–100% across all cores)</option>
                  <option value="cores_equiv">Equivalent Dedicated Cores (e.g. 3.4 / 8.0)</option>
                  <option value="panel_pct">Panel Normalized % (Container allocated limit)</option>
                </select>
              </div>
            </div>
          </Plate>

          <Plate className="p-5 space-y-4">
            <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2 border-b border-border pb-2">
              <Package size={15} className="text-primary" /> Intelligence packs
            </h3>
            {(() => {
              const intelMeta = intelPacksQ.isSuccess ? asRecord(intelPacksQ.data) : null;
              const updatedAt = intelMeta ? str(intelMeta.updated_at) : '';
              const hasUpdatedAt = updatedAt.length > 0;
              return (
                <p className="text-muted-foreground font-mono text-xs leading-relaxed">
                  {hasUpdatedAt ? (
                    <>
                      Last update: {new Date(updatedAt).toLocaleString()}. You do not edit this file.
                    </>
                  ) : (
                    <>Shipped with this mod. You do not edit this file.</>
                  )}
                </p>
              );
            })()}
            <div className="flex flex-wrap items-center gap-2">
              <MetaButton
                type="button"
                onClick={() => intelPackCheckMutation.mutate()}
                disabled={intelPackCheckMutation.isPending || !canWrite}
                title={canWrite ? undefined : VIEW_ONLY_TITLE}
                className="text-xs"
              >
                {intelPackCheckMutation.isPending ? 'Checking…' : 'Check for update'}
              </MetaButton>
            </div>
            {intelPackCheckMessage ? (
              <p className="text-muted-foreground font-mono text-xs leading-relaxed">{intelPackCheckMessage}</p>
            ) : null}
            <div className="space-y-3 font-mono text-xs">
              {intelPacksQ.isPending && (
                <p className="text-muted-foreground">Loading intelligence packs…</p>
              )}
              {intelPacksQ.isError && (
                <p className="text-muted-foreground">Could not load intelligence packs.</p>
              )}
              {intelPacksQ.isSuccess &&
                (Array.isArray(asRecord(intelPacksQ.data).packs)
                  ? (asRecord(intelPacksQ.data).packs as unknown[])
                  : []
                ).map((raw, index) => {
                  const pack = asRecord(raw);
                  const packId = str(pack.pack_id) || 'unknown';
                  const version = str(pack.version) || '—';
                  const rules = Array.isArray(pack.rules) ? pack.rules : [];
                  return (
                    <div
                      key={`${packId}-${index}`}
                      className="border border-border bg-card/50 px-3 py-2 space-y-1"
                    >
                      <div className="flex flex-wrap items-baseline justify-between gap-2">
                        <span className="font-semibold text-foreground">{packId}</span>
                        <span className="text-muted-foreground">version {version}</span>
                      </div>
                      {rules.length === 0 ? (
                        <p className="text-muted-foreground">No rules in this pack yet.</p>
                      ) : (
                        <ul className="m-0 list-none space-y-1 p-0 text-muted-foreground">
                          {rules.map((ruleRaw, ruleIndex) => {
                            const rule = asRecord(ruleRaw);
                            const ruleId = str(rule.id) || 'rule';
                            const kind = str(rule.kind) || 'issue';
                            return (
                              <li key={`${ruleId}-${ruleIndex}`}>
                                {kind} · {ruleId}
                              </li>
                            );
                          })}
                        </ul>
                      )}
                    </div>
                  );
                })}
            </div>
          </Plate>

          <Plate className="p-5 space-y-4">
            <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2 border-b border-border pb-2">
              <Activity size={15} className="text-primary" /> Checks
            </h3>
            <p className="text-muted-foreground font-mono text-xs leading-relaxed">
              Turning a check off only stops that warning. It does not edit the intelligence pack, delete
              anything, or restart the server.
            </p>
            {settingsChecks ? (
              <div className="space-y-2 font-mono text-xs">
                {settingsChecks.map((raw, index) => {
                  const row = asRecord(raw);
                  const key = str(row.key);
                  const name = str(row.name) || key;
                  const enabled = bool(row.enabled);
                  return (
                    <label
                      key={key || `check-${index}`}
                      className="flex items-center justify-between gap-3 border border-border bg-card/50 px-3 py-2 cursor-pointer"
                    >
                      <div className="min-w-0 space-y-0.5">
                        <span className="font-semibold text-foreground">{name}</span>
                        {key ? (
                          <span className="block text-[0.65rem] text-muted-foreground truncate">{key}</span>
                        ) : null}
                      </div>
                      <input
                        type="checkbox"
                        checked={enabled}
                        disabled={!canWrite || checkToggleMutation.isPending}
                        title={canWrite ? undefined : VIEW_ONLY_TITLE}
                        onChange={(e) => {
                          if (!key) return;
                          checkToggleMutation.mutate({ key, enabled: e.target.checked });
                        }}
                        className="rounded-none h-4 w-4 shrink-0"
                      />
                    </label>
                  );
                })}
              </div>
            ) : null}
          </Plate>

          <Plate className="p-5 space-y-4">
            <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2 border-b border-border pb-2">
              <HardDrive size={15} className="text-primary" /> Ops Scan Cadence
            </h3>
            <div className="space-y-3 font-mono text-xs">
              <div className="grid grid-cols-2 gap-3 pt-1">
                <div>
                  <label className="block text-muted-foreground mb-1">Ops Poller Cadence</label>
                  <input
                    type="number"
                    value={form.ops_poll_sec ?? 60}
                    onChange={(e) => updateField('ops_poll_sec', Number(e.target.value))}
                    className="h-8 w-full border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                  />
                </div>
                <div>
                  <label className="block text-muted-foreground mb-1">Log Scanner Cadence</label>
                  <input
                    type="number"
                    value={form.ops_log_scan_sec ?? 60}
                    onChange={(e) => updateField('ops_log_scan_sec', Number(e.target.value))}
                    className="h-8 w-full border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                  />
                </div>
              </div>
            </div>
          </Plate>
        </div>
      )}

      {/* PANEL 3: BACKUPS */}
      {tab === 'backups' && (
        <div className="grid gap-4 lg:grid-cols-2 wt-tab-enter">
          <Plate className="p-5 space-y-4">
            <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2 border-b border-border pb-2">
              <Wrench size={15} className="text-primary" /> Backup Tracking & Paths
            </h3>
            <div className="space-y-3 font-mono text-xs">
              <p className="text-[0.68rem] text-muted-foreground">
                Backup folders are managed on the Backups page — not saved via Save Changes here.
              </p>
              <div>
                <label className="block text-muted-foreground mb-1">Primary Backup Directory</label>
                <div className="flex items-center gap-2">
                  <div className="h-8 w-full border border-border bg-muted/10 px-3 flex items-center text-foreground truncate">
                    {str(form.backup_dir) || '—'}
                  </div>
                  <MetaButton type="button" onClick={() => setPage('backups')} className="text-xs shrink-0">
                    Browse →
                  </MetaButton>
                </div>
              </div>
              <div>
                <label className="block text-muted-foreground mb-1">Additional Tracking Roots (comma separated)</label>
                <div className="min-h-8 w-full border border-border bg-muted/10 px-3 py-2 flex items-center text-foreground break-all">
                  {str(form.backup_dirs) || '—'}
                </div>
              </div>
              <div>
                <label className="block text-muted-foreground mb-1">Freshness Stale Warning Window</label>
                <div className="flex items-center gap-2">
                  <input
                    type="number"
                    value={form.backup_stale_hours ?? 24}
                    onChange={(e) => updateField('backup_stale_hours', Number(e.target.value))}
                    className="h-8 w-28 border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                  />
                  <span className="text-muted-foreground">hours before an archive is considered overdue</span>
                </div>
              </div>
            </div>
          </Plate>

          <Plate className="p-5 space-y-4">
            <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2 border-b border-border pb-2">
              <ScrollText size={15} className="text-primary" /> External Host Integration
            </h3>
            <div className="space-y-3 font-mono text-xs">
              <div className="border border-border p-3 bg-muted/10 space-y-1.5">
                <span className="font-bold text-foreground">External Host Integration</span>
                <p className="text-[0.68rem] text-muted-foreground">
                  Running under Crafty, Pterodactyl, or a host panel? WatchTower tracks host-managed zip archives without taking over your scheduling.
                </p>
                <MetaLink onClick={() => setPage('backups')} className="text-xs">
                  Configure External Tracker →
                </MetaLink>
              </div>
            </div>
          </Plate>
        </div>
      )}

      {/* PANEL 4: ALERTS */}
      {tab === 'alerts' && (
        <div className="grid gap-4 lg:grid-cols-2 wt-tab-enter">
          <Plate className="p-5 space-y-4 font-mono text-xs">
            <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2 border-b border-border pb-2">
              <Bell size={15} className="text-primary" /> Disk & Storage Alerts
            </h3>
            <p className="text-muted-foreground">
              When disk use, runway, or write latency looks bad, Issues and Overview warn you.
            </p>
            <div className="space-y-3">
              <div className="grid grid-cols-2 gap-3">
                <div>
                  <label className="block text-muted-foreground mb-1">Disk Use Warning</label>
                  <div className="flex items-center gap-1.5">
                    <input
                      type="number"
                      value={typeof form.disk_warn_pct === 'number' && Number.isFinite(form.disk_warn_pct) ? form.disk_warn_pct : ''}
                      onChange={(e) => updateField('disk_warn_pct', Number(e.target.value))}
                      className="h-8 w-full border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                    />
                    <span className="text-muted-foreground">%</span>
                  </div>
                </div>
                <div>
                  <label className="block text-muted-foreground mb-1">Runway Warning</label>
                  <div className="flex items-center gap-1.5">
                    <input
                      type="number"
                      value={typeof form.disk_fill_warn_days === 'number' && Number.isFinite(form.disk_fill_warn_days) ? form.disk_fill_warn_days : ''}
                      onChange={(e) => updateField('disk_fill_warn_days', Number(e.target.value))}
                      className="h-8 w-full border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                    />
                    <span className="text-muted-foreground">days</span>
                  </div>
                </div>
              </div>
              <div>
                <label className="block text-muted-foreground mb-1">Disk Write Latency Warning</label>
                <div className="flex items-center gap-1.5">
                  <input
                    type="number"
                    value={typeof form.disk_io_latency_warn_ms === 'number' && Number.isFinite(form.disk_io_latency_warn_ms) ? form.disk_io_latency_warn_ms : ''}
                    onChange={(e) => updateField('disk_io_latency_warn_ms', Number(e.target.value))}
                    className="h-8 w-full border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                  />
                  <span className="text-muted-foreground">ms</span>
                </div>
              </div>
            </div>
          </Plate>

          <Plate className="p-5 space-y-4 font-mono text-xs">
            <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2 border-b border-border pb-2">
              <HardDrive size={15} className="text-primary" /> Chunk Write & Report Retention
            </h3>
            <div className="space-y-3">
              <label className="flex items-center justify-between gap-2 text-foreground cursor-pointer p-2 border border-border bg-muted/10">
                <div>
                  <span className="font-bold">Chunk Write Pressure Detector</span>
                  <p className="text-[0.68rem] text-muted-foreground">Alert when region files write &gt; threshold chunks/scan across sustained scans</p>
                </div>
                <input
                  type="checkbox"
                  checked={form.chunk_write_pressure_enabled === true}
                  onChange={(e) => updateField('chunk_write_pressure_enabled', e.target.checked)}
                  className="rounded-none h-4 w-4"
                />
              </label>
              <div className="grid grid-cols-2 gap-3">
                <div>
                  <label className="block text-muted-foreground mb-1">Heavy Growth Threshold</label>
                  <input
                    type="number"
                    value={typeof form.chunk_write_growth_chunks === 'number' && Number.isFinite(form.chunk_write_growth_chunks) ? form.chunk_write_growth_chunks : ''}
                    onChange={(e) => updateField('chunk_write_growth_chunks', Number(e.target.value))}
                    className="h-8 w-full border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                  />
                  <span className="text-[0.65rem] text-muted-foreground">chunks</span>
                </div>
                <div>
                  <label className="block text-muted-foreground mb-1">Sustained Scans</label>
                  <input
                    type="number"
                    value={typeof form.chunk_write_sustained_scans === 'number' && Number.isFinite(form.chunk_write_sustained_scans) ? form.chunk_write_sustained_scans : ''}
                    onChange={(e) => updateField('chunk_write_sustained_scans', Number(e.target.value))}
                    className="h-8 w-full border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                  />
                  <span className="text-[0.65rem] text-muted-foreground">scans</span>
                </div>
              </div>
              <div className="grid grid-cols-2 gap-3 pt-1 border-t border-border">
                <div>
                  <label className="block text-muted-foreground mb-1">Retention Days</label>
                  <input
                    type="number"
                    value={typeof form.report_retention_days === 'number' && Number.isFinite(form.report_retention_days) ? form.report_retention_days : ''}
                    onChange={(e) => updateField('report_retention_days', Number(e.target.value))}
                    className="h-8 w-full border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                  />
                </div>
                <div>
                  <label className="block text-muted-foreground mb-1">Max Report Count</label>
                  <input
                    type="number"
                    value={typeof form.report_retention_count === 'number' && Number.isFinite(form.report_retention_count) ? form.report_retention_count : ''}
                    onChange={(e) => updateField('report_retention_count', Number(e.target.value))}
                    className="h-8 w-full border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                  />
                </div>
              </div>
            </div>
          </Plate>
        </div>
      )}

      {/* PANEL 5: SECURITY & 2FA */}
      {tab === 'security' && (
        <div className="grid gap-4 lg:grid-cols-2 wt-tab-enter">
          <Plate className="p-5 space-y-4 font-mono text-xs">
            <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2 border-b border-border pb-2">
              <Lock size={15} className="text-primary" /> Change Admin Password
            </h3>
            <div className="space-y-3">
              <div>
                <label className="block text-muted-foreground mb-1">Current Password</label>
                <input
                  type="password"
                  value={currentPw}
                  onChange={(e) => setCurrentPw(e.target.value)}
                  placeholder="••••••••••••"
                  className="h-8 w-full border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                />
              </div>
              <div>
                <label className="block text-muted-foreground mb-1">New Password</label>
                <input
                  type="password"
                  value={newPw}
                  onChange={(e) => setNewPw(e.target.value)}
                  placeholder="Minimum 12 characters"
                  className="h-8 w-full border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                />
              </div>
              <div>
                <label className="block text-muted-foreground mb-1">Confirm New Password</label>
                <input
                  type="password"
                  value={confirmPw}
                  onChange={(e) => setConfirmPw(e.target.value)}
                  placeholder="Re-enter new password"
                  className="h-8 w-full border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                />
              </div>
              {pwMsg && (
                <div className={cn('p-2 text-xs border', pwMsg.ok ? 'border-[color:var(--wt-ok)] text-[color:var(--wt-ok)] bg-[color:var(--wt-ok)]/10' : 'border-destructive text-destructive bg-destructive/10')}>
                  {pwMsg.text}
                </div>
              )}
              <MetaButton
                type="button"
                onClick={() => passwordMutation.mutate()}
                disabled={passwordMutation.isPending || !currentPw || !newPw || !canWrite}
                title={canWrite ? undefined : VIEW_ONLY_TITLE}
                className="text-xs"
              >
                {passwordMutation.isPending ? 'Updating…' : 'Update Password'}
              </MetaButton>
            </div>
          </Plate>

          <Plate className="p-5 space-y-4 font-mono text-xs">
            <div className="flex items-center justify-between border-b border-border pb-2">
              <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2">
                <Shield size={15} className="text-primary" /> TOTP Two-Factor Authentication
              </h3>
              <Badge variant="outline" className={localTotpOn ? 'border-[color:var(--wt-ok)] text-[color:var(--wt-ok)]' : ''}>
                {localTotpOn ? 'Active' : 'Off'}
              </Badge>
            </div>

            <p className="text-muted-foreground">
              Protect dashboard access with Google Authenticator, 1Password, or any standard RFC 6238 TOTP client.
            </p>

            {totpStep === 'idle' ? (
              <div className="border border-border p-3.5 bg-muted/10 space-y-3">
                {!localTotpOn ? (
                  <MetaButton
                    type="button"
                    onClick={() => totpSetupMutation.mutate()}
                    disabled={totpSetupMutation.isPending || !canWrite}
                    title={canWrite ? undefined : VIEW_ONLY_TITLE}
                    className="text-xs"
                  >
                    {totpSetupMutation.isPending ? 'Starting setup…' : 'Set up two-factor authentication'}
                  </MetaButton>
                ) : (
                  <>
                    <p className="text-[0.68rem] text-muted-foreground">
                      2FA is on. Use an authenticator app when signing in.
                    </p>
                    <div className="pt-2 border-t border-border space-y-2">
                      <label className="block text-muted-foreground text-[0.68rem]">Disable 2FA (requires password + code)</label>
                      <input
                        type="password"
                        value={disablePw}
                        onChange={(e) => setDisablePw(e.target.value)}
                        placeholder="Current password"
                        className="h-8 w-full border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                      />
                      <input
                        type="text"
                        value={disableCode}
                        onChange={(e) => setDisableCode(e.target.value)}
                        placeholder="Authenticator or recovery code"
                        className="h-8 w-full border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                      />
                      <MetaButton
                        type="button"
                        onClick={() => totpDisableMutation.mutate()}
                        disabled={totpDisableMutation.isPending || !disablePw || !disableCode || !canWrite}
                        title={canWrite ? undefined : VIEW_ONLY_TITLE}
                        className="text-xs"
                      >
                        Disable 2FA
                      </MetaButton>
                    </div>
                  </>
                )}
              </div>
            ) : null}

            {totpStep === 'qr' ? (
              <div className="border border-border p-3.5 bg-muted/10 space-y-3">
                {qrSrc ? (
                  <img src={qrSrc} alt="TOTP QR code" width={128} height={128} className="border border-border bg-card" />
                ) : null}
                {str(qrData?.secret) ? (
                  <p className="text-[0.68rem] text-muted-foreground">
                    Manual key: <code className="bg-card px-2 py-0.5 border border-border text-foreground">{str(qrData?.secret)}</code>
                  </p>
                ) : null}
                <div className="pt-2 border-t border-border space-y-2">
                  <label className="block text-muted-foreground text-[0.68rem]">Confirm 6-digit authenticator code</label>
                  <div className="flex items-center gap-2">
                    <input
                      type="text"
                      maxLength={6}
                      value={totpCode}
                      onChange={(e) => setTotpCode(e.target.value)}
                      placeholder="123456"
                      className="h-8 w-28 border border-border bg-card px-3 text-foreground font-mono text-center tracking-widest focus:border-primary focus:outline-none"
                    />
                    <MetaButton
                      type="button"
                      onClick={() => totpConfirmMutation.mutate()}
                      disabled={totpConfirmMutation.isPending || totpCode.trim().length < 6 || !canWrite}
                      title={canWrite ? undefined : VIEW_ONLY_TITLE}
                      className="text-xs"
                    >
                      Verify & Enable
                    </MetaButton>
                  </div>
                </div>
              </div>
            ) : null}

            {totpStep === 'codes' ? (
              <div className="border border-border p-3.5 bg-muted/10 space-y-2">
                <p className="text-[color:var(--wt-ok)] text-[0.68rem] flex items-center gap-1 font-bold">
                  <CheckCircle2 size={12} /> Two-factor authentication enabled.
                </p>
                {recoveryCodes.length > 0 ? (
                  <div className="space-y-1">
                    <p className="text-[0.68rem] text-muted-foreground">Save these recovery codes:</p>
                    <code className="block bg-card border border-border p-2 text-[0.65rem] whitespace-pre-wrap">
                      {recoveryCodes.join('\n')}
                    </code>
                  </div>
                ) : null}
                <MetaButton type="button" onClick={() => setTotpStep('idle')} className="text-xs">
                  Done
                </MetaButton>
              </div>
            ) : null}

            {totpError ? (
              <p className="text-destructive text-[0.68rem]">{totpError}</p>
            ) : null}
          </Plate>
        </div>
      )}

      {/* PANEL 6: INTEGRATIONS */}
      {tab === 'integrations' && (
        <div className="space-y-4 font-mono text-xs wt-tab-enter">
          <p className="text-muted-foreground">
            Incident Discord webhooks are not in this build.
          </p>
          <div className="grid gap-4 lg:grid-cols-2">
          <Plate className="p-5 space-y-4">
            <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2 border-b border-border pb-2">
              <Search size={15} className="text-primary" /> Modrinth Lookups
            </h3>
            <div className="space-y-3">
              <label className="flex items-center justify-between gap-2 text-foreground cursor-pointer p-2 border border-border bg-muted/10">
                <div>
                  <span className="font-bold">Modrinth Lookups</span>
                  <p className="text-[0.68rem] text-muted-foreground">Allow Modrinth scans from Mods — WatchTower never downloads jars</p>
                </div>
                <input
                  type="checkbox"
                  checked={form.modrinth_lookup === true}
                  onChange={(e) => {
                    updateField('modrinth_lookup', e.target.checked);
                    if (!e.target.checked) updateField('modrinth_auto_scan_on_mod_changes', false);
                  }}
                  className="rounded-none h-4 w-4"
                />
              </label>
              <label className="flex items-center justify-between gap-2 text-foreground cursor-pointer p-2 border border-border bg-muted/10">
                <div>
                  <span className="font-bold">Auto-Scan When Mods Change</span>
                  <p className="text-[0.68rem] text-muted-foreground">Scan when jars are added, removed, or updated</p>
                </div>
                <input
                  type="checkbox"
                  checked={form.modrinth_auto_scan_on_mod_changes === true}
                  onChange={(e) => updateField('modrinth_auto_scan_on_mod_changes', e.target.checked)}
                  disabled={form.modrinth_lookup !== true}
                  className="rounded-none h-4 w-4"
                />
              </label>
            </div>
          </Plate>

          <Plate className="p-5 space-y-4">
            <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2 border-b border-border pb-2">
              <Sparkles size={15} className="text-primary" /> Spark Companion Integration
            </h3>
            <div className="space-y-3">
              <label className="flex items-center justify-between gap-2 text-foreground cursor-pointer p-2 border border-border bg-muted/10">
                <div>
                  <span className="font-bold">Spark Enabled</span>
                  <p className="text-[0.68rem] text-muted-foreground">Allow WatchTower to use Spark profiles and auto-capture</p>
                </div>
                <input
                  type="checkbox"
                  checked={form.spark_enabled === true}
                  onChange={(e) => updateField('spark_enabled', e.target.checked)}
                  className="rounded-none h-4 w-4"
                />
              </label>
              <label className="flex items-center justify-between gap-2 text-foreground cursor-pointer p-2 border border-border bg-muted/10">
                <div>
                  <span className="font-bold">Auto-Capture Spark Profile on Lag Spike</span>
                  <p className="text-[0.68rem] text-muted-foreground">Trigger /spark sampler automatically when MSPT &gt; 50ms for &gt; 30s</p>
                </div>
                <input
                  type="checkbox"
                  checked={form.spark_auto_capture_on_lag === true}
                  onChange={(e) => updateField('spark_auto_capture_on_lag', e.target.checked)}
                  className="rounded-none h-4 w-4"
                />
              </label>
              <div className="grid grid-cols-2 gap-3">
                <div>
                  <label className="block text-muted-foreground mb-1">Sampler Window</label>
                  <input
                    type="number"
                    value={
                      typeof form.spark_auto_capture_window_sec === 'number' &&
                      Number.isFinite(form.spark_auto_capture_window_sec)
                        ? form.spark_auto_capture_window_sec
                        : ''
                    }
                    onChange={(e) => updateField('spark_auto_capture_window_sec', Number(e.target.value))}
                    className="h-8 w-full border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                  />
                  <span className="text-[0.65rem] text-muted-foreground">seconds</span>
                </div>
                <div>
                  <label className="block text-muted-foreground mb-1">Cooldown Duration</label>
                  <input
                    type="number"
                    value={
                      typeof form.spark_auto_capture_cooldown_sec === 'number' &&
                      Number.isFinite(form.spark_auto_capture_cooldown_sec)
                        ? form.spark_auto_capture_cooldown_sec
                        : ''
                    }
                    onChange={(e) => updateField('spark_auto_capture_cooldown_sec', Number(e.target.value))}
                    className="h-8 w-full border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                  />
                  <span className="text-[0.65rem] text-muted-foreground">seconds between captures</span>
                </div>
              </div>
            </div>
          </Plate>
          </div>
        </div>
      )}

      {/* PANEL 7: ACCOUNTS (RBAC) */}
      {tab === 'accounts' && (
        <div className="wt-tab-enter">
          <Plate className="p-5 space-y-4 font-mono text-xs">
            <div className="flex flex-wrap items-center justify-between border-b border-border pb-3 gap-2">
              <div>
                <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2">
                  <Users size={15} className="text-primary" /> Multi-User RBAC Account Directory
                </h3>
                <p className="text-muted-foreground">Manage administrator, operator, and read-only viewer accounts with individual credentials.</p>
              </div>
              <MetaButton
                type="button"
                onClick={() => setShowAddAccount(true)}
                disabled={!isOwner}
                title={isOwner ? undefined : VIEW_ONLY_TITLE}
                className="text-xs"
              >
                <Plus size={12} className="mr-1 inline" />
                Add User
              </MetaButton>
            </div>

            {tempPassword ? (
              <div className="border border-primary/40 bg-muted/20 p-3 space-y-2">
                <p className="font-bold text-foreground">Temporary password for {tempPassword.username}</p>
                <code className="block bg-card border border-border p-2 text-foreground">{tempPassword.password}</code>
                <MetaButton type="button" onClick={() => setTempPassword(null)} className="text-xs">
                  Dismiss
                </MetaButton>
              </div>
            ) : null}

            {showAddAccount && (
              <div className="border border-border p-4 bg-muted/20 space-y-3">
                <h4 className="font-bold text-foreground">Create New Dashboard Account</h4>
                <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                  <div>
                    <label className="block text-muted-foreground mb-1">Username</label>
                    <input
                      type="text"
                      value={newUsername}
                      onChange={(e) => {
                        setNewUsername(e.target.value);
                        setAccountFormError('');
                      }}
                      placeholder="e.g. devops"
                      className="h-8 w-full border border-border bg-card px-3 text-foreground focus:border-primary focus:outline-none"
                    />
                  </div>
                  <div>
                    <label className="block text-muted-foreground mb-1">Role</label>
                    <select
                      value={newRole}
                      onChange={(e) => setNewRole(e.target.value as typeof newRole)}
                      className="h-8 w-full border border-border bg-card px-2 text-foreground focus:border-primary focus:outline-none"
                    >
                      <option value="owner">Owner (Full admin + delete)</option>
                      <option value="admin">Admin (Triage & config mutations)</option>
                      <option value="viewer">Viewer (Read-only)</option>
                    </select>
                  </div>
                </div>
                {accountFormError ? (
                  <p className="text-destructive text-[0.68rem]">{accountFormError}</p>
                ) : null}
                <div className="flex items-center gap-2 pt-2">
                  <MetaButton
                    type="button"
                    onClick={() => createAccountMutation.mutate()}
                    disabled={accountsBusy || !newUsername.trim() || !isOwner}
                    title={isOwner ? undefined : VIEW_ONLY_TITLE}
                    className="text-xs"
                  >
                    {createAccountMutation.isPending ? 'Creating…' : 'Create Account'}
                  </MetaButton>
                  <MetaButton type="button" onClick={() => setShowAddAccount(false)} className="text-xs text-muted-foreground">
                    Cancel
                  </MetaButton>
                </div>
              </div>
            )}

            {accountsQ.isLoading ? (
              <p className="text-muted-foreground">Loading accounts…</p>
            ) : accountsQ.isError ? (
              <p className="text-destructive">
                {(accountsQ.error as Error)?.message?.replace(/^\d+\s+\S+:\s*/, '') || 'Could not load accounts.'}
              </p>
            ) : accountsList.length === 0 ? (
              <p className="text-muted-foreground border border-border p-4">No dashboard accounts yet.</p>
            ) : (
            <div className="divide-y divide-border border border-border">
              {accountsList.map((acc) => {
                const pending = confirmAccount?.id === acc.id ? confirmAccount.kind : null;
                return (
                <div key={acc.id} className="p-3.5 flex flex-wrap items-center justify-between gap-3 hover:bg-muted/10 transition-colors">
                  <div className="space-y-1 min-w-0">
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="font-bold text-foreground text-sm">{acc.username}</span>
                      <Badge variant="outline" className={cn('text-[0.65rem] capitalize font-mono', acc.role === 'owner' ? 'border-primary text-primary' : acc.role === 'admin' ? 'border-amber-500/40 text-amber-400' : 'border-muted text-muted-foreground')}>
                        {acc.role}
                      </Badge>
                      {acc.is_you && (
                        <Badge variant="outline" className="text-[0.6rem] border-primary text-primary">
                          You
                        </Badge>
                      )}
                      {acc.totp_enabled && (
                        <Badge variant="outline" className="text-[0.6rem] border-[color:var(--wt-ok)] text-[color:var(--wt-ok)]">
                          2FA Enforced
                        </Badge>
                      )}
                      {acc.disabled && (
                        <Badge variant="outline" className="text-[0.6rem] border-destructive text-destructive">
                          Disabled
                        </Badge>
                      )}
                    </div>
                    <p className="text-[0.68rem] text-muted-foreground">
                      {acc.minecraft_name ? `Linked: ${acc.minecraft_name}` : 'No Minecraft link'}
                      {acc.created_at ? ` · Created ${timeAgo(acc.created_at)}` : ''}
                      {acc.last_login_at ? ` · Last login ${timeAgo(acc.last_login_at)}` : ' · Last login: Never'}
                    </p>
                    {acc.role === 'owner' ? (
                      <p className="text-[0.68rem] text-muted-foreground">Always allowed</p>
                    ) : acc.role === 'admin' ? (
                      <div className="flex flex-col gap-1 pt-1">
                        {(
                          [
                            ['mods_mutate', 'Allow mod jar changes', acc.mods_mutate],
                            ['mods_disable', 'Allow disable / enable', acc.mods_disable],
                            ['mods_config', 'Allow mod config edits', acc.mods_config],
                            ['crashes_review', 'Allow crash review', acc.crashes_review],
                            ['support_compose', 'Allow support compose', acc.support_compose],
                          ] as const
                        ).map(([key, label, checked]) => (
                          <label key={key} className="flex items-center gap-2 text-[0.68rem] text-foreground">
                            <input
                              type="checkbox"
                              checked={checked}
                              disabled={accountsBusy || !isOwner || acc.disabled}
                              aria-label={`${label} for ${acc.username}`}
                              onChange={(e) => {
                                updateAccountMutation.mutate({
                                  id: acc.id,
                                  patch: { [key]: e.target.checked },
                                });
                              }}
                            />
                            <span>{label}</span>
                          </label>
                        ))}
                      </div>
                    ) : null}
                    {accountRowErrors[acc.id] ? (
                      <p className="text-destructive text-[0.68rem]">{accountRowErrors[acc.id]}</p>
                    ) : null}
                  </div>
                  <div className="flex flex-wrap items-center gap-2">
                    {acc.is_you ? (
                      <span className="text-xs text-muted-foreground">Self</span>
                    ) : pending ? (
                      <>
                        <span className="text-xs text-muted-foreground">
                          {pending === 'remove'
                            ? `Remove ${acc.username}?`
                            : pending === 'reset'
                              ? `Reset password for ${acc.username}?`
                              : pending === 'disable'
                                ? `Disable ${acc.username}?`
                                : `Enable ${acc.username}?`}
                        </span>
                        <button
                          type="button"
                          disabled={accountsBusy || !isOwner}
                          title={isOwner ? undefined : VIEW_ONLY_TITLE}
                          onClick={() => setConfirmAccount(null)}
                          className="text-xs text-muted-foreground border border-border px-2 py-1"
                        >
                          Cancel
                        </button>
                        <button
                          type="button"
                          disabled={accountsBusy || !isOwner}
                          title={isOwner ? undefined : VIEW_ONLY_TITLE}
                          onClick={() => {
                            if (pending === 'remove') deleteAccountMutation.mutate(acc.id);
                            else if (pending === 'reset') resetAccountMutation.mutate(acc.id);
                            else updateAccountMutation.mutate({ id: acc.id, patch: { disabled: pending === 'disable' } });
                          }}
                          className="text-xs border border-primary text-primary px-2 py-1"
                        >
                          Confirm
                        </button>
                      </>
                    ) : (
                      <>
                        <button
                          type="button"
                          disabled={accountsBusy || !isOwner}
                          title={isOwner ? undefined : VIEW_ONLY_TITLE}
                          onClick={() => setConfirmAccount({ id: acc.id, kind: 'reset' })}
                          className="text-xs text-muted-foreground hover:text-foreground border border-border px-2 py-1"
                        >
                          Reset password
                        </button>
                        <button
                          type="button"
                          disabled={accountsBusy || !isOwner}
                          title={isOwner ? undefined : VIEW_ONLY_TITLE}
                          onClick={() => setConfirmAccount({ id: acc.id, kind: acc.disabled ? 'enable' : 'disable' })}
                          className="text-xs text-muted-foreground hover:text-foreground border border-border px-2 py-1"
                        >
                          {acc.disabled ? 'Enable' : 'Disable'}
                        </button>
                        <button
                          type="button"
                          disabled={accountsBusy || !isOwner}
                          title={isOwner ? undefined : VIEW_ONLY_TITLE}
                          onClick={() => setConfirmAccount({ id: acc.id, kind: 'remove' })}
                          className="text-xs text-destructive hover:text-destructive/80 border border-destructive/30 px-2 py-1"
                        >
                          Delete
                        </button>
                      </>
                    )}
                  </div>
                </div>
              );
              })}
            </div>
            )}
          </Plate>
        </div>
      )}

      {/* PANEL 8: AUDIT LOG */}
      {tab === 'audit' && (
        <div className="wt-tab-enter">
          <Plate className="p-5 space-y-4 font-mono text-xs">
            <div className="flex flex-wrap items-center justify-between border-b border-border pb-3 gap-2">
              <div>
                <h3 className="font-heading text-sm font-semibold text-foreground flex items-center gap-2">
                  <ScrollText size={15} className="text-primary" /> Security & Mutation Audit Trail
                </h3>
                <p className="text-muted-foreground">Immutable audit record of user logins, setting changes, mod swaps, and triage actions.</p>
              </div>
              <MetaButton type="button" onClick={handleExportAuditCsv} className="text-xs">
                <Download size={12} className="mr-1 inline" />
                Export CSV ({filteredAudit.length})
              </MetaButton>
            </div>

            {/* Filter Bar */}
            <div className="flex flex-wrap items-center justify-between gap-2 bg-muted/20 border border-border p-2">
              <div className="flex flex-wrap items-center gap-1">
                {(['all', 'changes', 'accounts', 'signins', 'blocked'] as const).map((b) => (
                  <button
                    key={b}
                    type="button"
                    onClick={() => setAuditBand(b)}
                    className={cn(
                      'border px-2.5 py-0.5 text-xs capitalize transition-colors',
                      auditBand === b ? 'border-primary bg-accent text-accent-foreground font-semibold' : 'border-border text-muted-foreground'
                    )}
                  >
                    {b}
                  </button>
                ))}
              </div>
              <div className="relative">
                <Search size={12} className="absolute left-2 top-2 text-muted-foreground" />
                <input
                  type="text"
                  placeholder="Search actor or event..."
                  value={auditSearch}
                  onChange={(e) => setAuditSearch(e.target.value)}
                  className="h-7 w-48 border border-border bg-card pl-6 pr-2 text-xs text-foreground focus:border-primary focus:outline-none"
                />
              </div>
            </div>

            {/* Audit Rows */}
            {auditQ.isLoading ? (
              <p className="text-muted-foreground border border-border p-4">Loading audit log…</p>
            ) : auditQ.isError ? (
              <p className="text-destructive border border-border p-4">
                {(auditQ.error as Error)?.message?.replace(/^\d+\s+\S+:\s*/, '') || 'Could not load audit log.'}
              </p>
            ) : filteredAudit.length === 0 ? (
              <p className="text-muted-foreground border border-border p-4">No audit entries match this filter.</p>
            ) : (
            <div className="divide-y divide-border border border-border">
              {filteredAudit.map((e) => {
                const isDenied = e.result === 'denied' || e.result === 'failed';
                return (
                  <div key={e.id} className="p-3 flex flex-wrap items-center justify-between gap-2 hover:bg-muted/10 transition-colors">
                    <div className="flex items-center gap-2.5 min-w-0">
                      <span className={cn('h-2 w-2 rounded-full shrink-0', isDenied ? 'bg-destructive' : 'bg-[color:var(--wt-ok)]')} />
                      <div className="min-w-0">
                        <div className="flex items-center gap-2">
                          <span className="font-bold text-foreground">{e.actor}</span>
                          <Badge variant="outline" className="text-[0.6rem]">{e.event}</Badge>
                          {isDenied && (
                            <Badge variant="outline" className="text-[0.6rem] border-destructive text-destructive font-bold">
                              Blocked
                            </Badge>
                          )}
                        </div>
                        <p className="text-[0.7rem] text-muted-foreground truncate mt-0.5">
                          {describeAuditEvent(e)}
                          {e.detail ? ` — ${e.detail}` : ''}
                        </p>
                      </div>
                    </div>
                    <span className="text-[0.68rem] text-muted-foreground shrink-0">{timeAgo(e.at)}</span>
                  </div>
                );
              })}
            </div>
            )}
          </Plate>
        </div>
      )}

      {/* PANEL 9: ABOUT */}
      {tab === 'about' && (
        <div className="wt-tab-enter">
          <Plate className="p-5 space-y-4 max-w-2xl font-mono text-xs">
          <div className="border-b border-border pb-3">
            <span className="wt-meta text-primary">About this install</span>
            <h3 className="font-heading text-base font-bold text-foreground mt-1">WatchTower</h3>
          </div>

          <p className="text-[0.68rem] text-muted-foreground leading-relaxed">{LOCAL_FIRST_STAMP}</p>

          <div className="space-y-2 border border-border p-3 bg-muted/10">
            <p className="text-foreground leading-relaxed">{updateSentence}</p>
            {updateView.current ? (
              <p>
                Current: <span className="text-foreground font-semibold">{updateView.current}</span>
              </p>
            ) : null}
            {updateView.latest && updateView.available ? (
              <p>
                Latest: <span className="text-foreground font-semibold">{updateView.latest}</span>
              </p>
            ) : null}
            <div className="flex flex-wrap items-center gap-3 pt-1">
              {updateView.modrinthUrl ? (
                <a
                  href={updateView.modrinthUrl}
                  target="_blank"
                  rel="noreferrer"
                  className="text-primary hover:underline text-xs flex items-center gap-1"
                >
                  Modrinth <ExternalLink size={11} />
                </a>
              ) : null}
              <MetaButton
                type="button"
                className="text-xs"
                disabled={updateQ.isFetching}
                onClick={() => void queryClient.invalidateQueries({ queryKey: keys.updateCheck })}
              >
                {updateQ.isFetching ? 'Checking…' : 'Check now'}
              </MetaButton>
            </div>
          </div>

          {showBind ? (
            <p className="text-xs text-muted-foreground">
              {BIND_EXPOSED_COPY}{' '}
              <a
                className="text-primary underline"
                href={`?tab=docs&wiki=${encodeURIComponent(BIND_WIKI_SLUG)}`}
              >
                Security and Access
              </a>
            </p>
          ) : null}

          <div className="space-y-2 text-muted-foreground leading-relaxed">
            <p>Hostname: <span className="text-foreground font-semibold">{str(form.hostname) || '—'}</span></p>
            <p>Dashboard port: <span className="text-foreground font-semibold">{num(form.dashboard_port) || '—'}</span></p>
            <p>Hosting panel: <span className="text-foreground font-semibold">{str(form.panel_display_name) || str(form.panel) || 'none'}</span></p>
            {form.spark_mod_loaded != null ? (
              <p>Spark: <span className="text-foreground font-semibold">{bool(form.spark_mod_loaded) ? 'Mod loaded' : 'Mod not loaded'}</span></p>
            ) : null}
            <p>Mod License: <span className="text-foreground font-semibold">GPL-3.0-or-later</span></p>
          </div>

          {isOwner ? (
            <>
              <p className="text-[0.68rem] text-muted-foreground pt-2 border-t border-border">
                Want to run first-run again?
              </p>
              <MetaButton
                type="button"
                className="text-xs mt-2"
                onClick={() => {
                  relaunchSetupWizard();
                  useSessionStore.getState().setBootPhase('wizard');
                  setRoute({ setup: '1' });
                }}
              >
                Relaunch setup wizard
              </MetaButton>
            </>
          ) : null}

          <div className="pt-3 border-t border-border flex flex-wrap items-center gap-4">
            <a
              href="https://github.com/djinnbanter/WatchTower"
              target="_blank"
              rel="noreferrer"
              className="text-primary hover:underline text-xs flex items-center gap-1"
            >
              GitHub Source <ExternalLink size={11} />
            </a>
            <a
              href="https://modrinth.com/mod/watchtower"
              target="_blank"
              rel="noreferrer"
              className="text-primary hover:underline text-xs flex items-center gap-1"
            >
              Modrinth Release <ExternalLink size={11} />
            </a>
            <button
              type="button"
              onClick={() => setPage('docs')}
              className="text-muted-foreground hover:text-foreground text-xs"
            >
              Wiki Documentation →
            </button>
            </div>
          </Plate>
        </div>
      )}
    </DeskPage>
  );
}
