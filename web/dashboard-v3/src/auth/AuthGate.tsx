import { lazy, Suspense, useEffect, useState, type ReactNode } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useSearch } from 'wouter/use-browser-location';
import { getJson } from '../api/client';
import { KEYS } from '../api/keys';
import type { WireOnboardingWizard } from '../api/wire.gen';
import { setupParams } from '../app/pages';
import { AuthScreen } from '../screens/AuthScreen';
import { BootLoading } from '../screens/BootLoading';
import { LostConnection } from '../screens/States';
import { bootDecision, cleanSetupSearch, setupReadEnabled } from './setupGate';
import { useSession } from './useSession';

const SetupWizard = lazy(() => import('../pages/setup/SetupWizard'));

/** The shell and its polls mount only once the gate is ready. */
export function AuthGate({ children }: { children: ReactNode }) {
  const { gate, lastTry } = useSession();
  if (gate === 'ready') return <SetupBoot>{children}</SetupBoot>;
  if (gate === 'boot') return <BootLoading />;
  if (gate === 'lost') return <LostConnection lastTry={lastTry} />;
  return <AuthScreen gate={gate} />;
}

/** Owner boot check: the wizard full screen on a first or unfinished setup, else the desk. Once opened it stays until Open the desk. */
function SetupBoot({ children }: { children: ReactNode }) {
  const { session } = useSession();
  const role = session?.role;
  const search = useSearch();
  const q = useQuery({
    queryKey: KEYS.onboardingWizard,
    queryFn: () => getJson<WireOnboardingWizard>('/api/onboarding/wizard'),
    enabled: setupReadEnabled(role, search),
    retry: false,
    refetchOnWindowFocus: false,
  });
  const [latched, setLatched] = useState(false);
  const [dismissed, setDismissed] = useState(false);
  const asked = setupParams(search).open;
  const d = bootDecision({ role, reply: q.data, pending: q.isPending && q.fetchStatus !== 'idle', failed: q.isError, search, latched, dismissed });

  useEffect(() => {
    if (asked && dismissed) setDismissed(false);
  }, [asked, dismissed]);
  useEffect(() => {
    if (d.screen === 'wizard' && !latched) {
      setLatched(true);
    }
  }, [d.screen, latched]);

  if (d.screen === 'wait') return <BootLoading />;
  if (d.screen === 'wizard') {
    const done = () => {
      setDismissed(true);
      setLatched(false);
      const clean = cleanSetupSearch(window.location.search);
      window.history.replaceState(window.history.state, '', `${window.location.pathname}${clean}${window.location.hash}`);
    };
    return (
      <Suspense fallback={<BootLoading />}>
        <SetupWizard onDone={done} />
      </Suspense>
    );
  }
  return <>{children}</>;
}
