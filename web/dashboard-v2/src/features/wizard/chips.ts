export type OnboardingChipId = 'backups' | 'totp';

export const ONBOARDING_CHIPS_KEY = 'wt.onboardingChips';

export function parseDismissedChips(raw: unknown): OnboardingChipId[] {
  if (!Array.isArray(raw)) return [];
  return raw.filter((id): id is OnboardingChipId => id === 'backups' || id === 'totp');
}

export function visibleOnboardingChips(input: {
  role: string;
  backupsDeferred: boolean;
  totpDeferred: boolean;
  totpEnabled: boolean;
  backupsConfigured: boolean;
  dismissed: OnboardingChipId[];
}): OnboardingChipId[] {
  if (input.role !== 'owner') return [];
  const out: OnboardingChipId[] = [];
  if (input.backupsDeferred && !input.backupsConfigured && !input.dismissed.includes('backups')) out.push('backups');
  if (input.totpDeferred && !input.totpEnabled && !input.dismissed.includes('totp')) out.push('totp');
  return out;
}
