/** The boot check for the owner's setup wizard: pure decisions, no React. */
import type { WireOnboardingWizard } from '../api/wire.gen';
import { setupParams } from '../app/pages';

/** The wizard's "How to lock it down" link opens Docs in a new tab; that tab must show Docs. */
export const isDocsTab = (search: string): boolean => (new URLSearchParams(search).get('tab') || '').toLowerCase() === 'docs';

/** Only the owner reads the record, and never on a Docs tab. */
export const setupReadEnabled = (role: string | undefined, search: string): boolean => role === 'owner' && !isDocsTab(search);

export type BootInput = {
  role: string | undefined;
  reply: WireOnboardingWizard | undefined;
  pending: boolean;
  failed: boolean;
  search: string;
  /** The wizard was opened once and stays until Open the desk. */
  latched: boolean;
  /** Open the desk was pressed. A new setup=1 starts over. */
  dismissed: boolean;
};

export type BootDecision = { screen: 'wait' | 'wizard' | 'desk' };

/** Same rule as shouldOpenSetup in setupView (a test pins them together). It is repeated here so the first load does not pull the wizard's copy in. The wizard shows the damaged-file sentence itself. */
export function recordNeedsSetup(reply: WireOnboardingWizard | undefined, failed: boolean): boolean {
  if (failed || !reply) return false;
  if (reply.damaged === true) return true;
  const state = reply.state as { completed?: unknown } | null | undefined;
  return reply.saved !== true || state?.completed !== true;
}

export function bootDecision(i: BootInput): BootDecision {
  if (!setupReadEnabled(i.role, i.search)) return { screen: 'desk' };
  const params = setupParams(i.search);
  if (i.dismissed && !params.open) return { screen: 'desk' };
  if (i.latched && !i.dismissed) return { screen: 'wizard' };
  if (i.pending && !params.open) return { screen: 'wait' };
  return { screen: params.open || recordNeedsSetup(i.reply, i.failed) ? 'wizard' : 'desk' };
}

/** The query string without setup=1 and tab=wizard, with a leading ? only when something is left. */
export function cleanSetupSearch(search: string): string {
  const p = new URLSearchParams(search);
  p.delete('setup');
  if ((p.get('tab') || '').toLowerCase() === 'wizard') p.delete('tab');
  const s = p.toString();
  return s ? `?${s}` : '';
}
