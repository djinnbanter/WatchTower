import { useCallback, useState, type JSX } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Archive, Shield, X } from 'lucide-react';
import { api } from '@/api/client';
import { keys } from '@/api/query-keys';
import { roleFromSession } from '@/app/permissions';
import { useSessionStore } from '@/app/session-store';
import { parseBackupDirs } from '@/features/backups/local-folder-setup';
import { readSetupWizard } from '@/features/wizard/persist';
import {
  ONBOARDING_CHIPS_KEY,
  parseDismissedChips,
  visibleOnboardingChips,
  type OnboardingChipId,
} from '@/features/wizard/chips';
import { Plate } from '@/components/Plate';
import { MetaButton } from '@/components/ui/desk';
import { asRecord, bool } from '@/lib/utils';
import { useNav } from '@/nav';

const CHIP_COPY: Record<OnboardingChipId, { label: string; hint: string; icon: typeof Archive }> = {
  backups: {
    label: 'Set backup tracking',
    hint: 'You skipped this during setup. Point WatchTower at backup archives, or turn tracking on later.',
    icon: Archive,
  },
  totp: {
    label: 'Turn on 2FA',
    hint: 'You skipped 2FA during setup. Protect sign-in with an authenticator app.',
    icon: Shield,
  },
};

function readDismissedFromStorage(): OnboardingChipId[] {
  try {
    const raw = localStorage.getItem(ONBOARDING_CHIPS_KEY);
    if (!raw) return [];
    return parseDismissedChips(JSON.parse(raw));
  } catch {
    return [];
  }
}

function backupsConfiguredFromSettings(data: Record<string, unknown> | null | undefined): boolean {
  if (!data) return false;
  if (data.backup_tracking_enabled === true || bool(data.backup_tracking)) return true;
  if (parseBackupDirs(data).length > 0) return true;
  if (bool(data.backup_external_configured) || bool(data.backup_webhook_enabled)) return true;
  return false;
}

export function OnboardingChips(): JSX.Element | null {
  const session = useSessionStore((s) => s.session);
  const { setPage, setRoute } = useNav();
  const settingsQ = useQuery({ queryKey: keys.settings, queryFn: api.settings, retry: false });
  const [dismissed, setDismissed] = useState<OnboardingChipId[]>(() => readDismissedFromStorage());

  const wiz = readSetupWizard();
  const role = roleFromSession(session);
  const totpEnabled = !!(session?.totp_enabled || session?.totpEnabled);
  const settings = settingsQ.isSuccess ? asRecord(settingsQ.data) : {};
  const backupsConfigured = backupsConfiguredFromSettings(settings);

  const chips = visibleOnboardingChips({
    role,
    backupsDeferred: wiz?.backupsDeferred === true,
    totpDeferred: wiz?.totpDeferred === true,
    totpEnabled,
    backupsConfigured,
    dismissed,
  });

  const dismiss = useCallback((id: OnboardingChipId) => {
    setDismissed((prev) => {
      if (prev.includes(id)) return prev;
      const next = [...prev, id];
      localStorage.setItem(ONBOARDING_CHIPS_KEY, JSON.stringify(next));
      return next;
    });
  }, []);

  const openChip = useCallback(
    (id: OnboardingChipId) => {
      if (id === 'backups') setPage('backups');
      else setRoute({ tab: 'settings', panel: 'security' });
    },
    [setPage, setRoute],
  );

  if (!chips.length) return null;

  return (
    <div className="flex flex-col gap-2">
      {chips.map((id) => {
        const { label, hint, icon: Icon } = CHIP_COPY[id];
        return (
          <Plate
            key={id}
            className="flex items-start justify-between gap-3 border-primary/25 bg-[color:var(--wt-bg1)] px-3.5 py-2.5"
          >
            <button
              type="button"
              onClick={() => openChip(id)}
              className="flex min-w-0 flex-1 items-start gap-2.5 text-left cursor-pointer"
            >
              <span className="mt-0.5 flex h-7 w-7 shrink-0 items-center justify-center border border-[color:var(--wt-line)] bg-[color:var(--wt-bg3)]">
                <Icon size={14} className="text-primary" aria-hidden />
              </span>
              <span className="min-w-0 space-y-0.5">
                <span className="block font-mono text-xs font-bold text-foreground">{label}</span>
                <span className="block font-mono text-[0.68rem] leading-relaxed text-muted-foreground">
                  {hint}
                </span>
              </span>
            </button>
            <MetaButton
              type="button"
              onClick={() => dismiss(id)}
              className="shrink-0 gap-1 px-2"
              aria-label={`Dismiss ${label}`}
            >
              <X size={12} aria-hidden />
              Dismiss
            </MetaButton>
          </Plate>
        );
      })}
    </div>
  );
}
