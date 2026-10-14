export type OnboardingStepId =
  | 'server'
  | 'desk'
  | 'options'
  | 'discovery'
  | 'backups'
  | 'totp'
  | 'map-overview'
  | 'map-issues'
  | 'map-rest'
  | 'open';

export const ACT_I_STEPS = [
  'server',
  'desk',
  'options',
  'discovery',
  'backups',
  'totp',
] as const satisfies readonly OnboardingStepId[];

export const ACT_II_STEPS = [
  'map-overview',
  'map-issues',
  'map-rest',
  'open',
] as const satisfies readonly OnboardingStepId[];

const ALL: OnboardingStepId[] = [...ACT_I_STEPS, ...ACT_II_STEPS];

export function parseOnboardingStepId(raw: unknown): OnboardingStepId {
  return typeof raw === 'string' && (ALL as string[]).includes(raw)
    ? (raw as OnboardingStepId)
    : 'server';
}

export function actForStep(id: OnboardingStepId): 1 | 2 {
  return (ACT_II_STEPS as readonly string[]).includes(id) ? 2 : 1;
}

export function nextStep(id: OnboardingStepId): OnboardingStepId | null {
  const i = ALL.indexOf(id);
  if (i < 0 || i >= ALL.length - 1) return null;
  return ALL[i + 1]!;
}

export function prevStep(id: OnboardingStepId): OnboardingStepId | null {
  const i = ALL.indexOf(id);
  if (i <= 0) return null;
  return ALL[i - 1]!;
}

export function canAdvanceDiscovery(discovery: string | undefined, running: boolean): boolean {
  return discovery === 'ok' && !running;
}

export function discoveryPrevDisabled(running: boolean): boolean {
  return running;
}

export function footerPrimaryLabel(id: OnboardingStepId): string {
  return id === 'open' ? 'Open the desk' : 'Next';
}

export function showActIISkip(id: OnboardingStepId): boolean {
  return actForStep(id) === 2;
}
