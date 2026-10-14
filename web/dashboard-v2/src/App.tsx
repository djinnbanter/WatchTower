import { lazy, Suspense, useEffect } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { AuthGate } from '@/app/auth-gate';
import { roleFromSession } from '@/app/permissions';
import { DeskShell } from './components/layout/DeskShell';
import { PageSkeleton } from './components/layout/PageSkeleton';
import { OnboardingShell } from './components/onboarding/OnboardingShell';
import { NavProvider, useNav } from './nav';
import { ThemeProvider } from './theme';
import { useSessionStore } from '@/app/session-store';
import { completeSetupWizard } from '@/features/wizard/persist';

// POC components with the Night Watch Desk design
const Overview = lazy(() => import('./components/Overview').then((m) => ({ default: m.Overview })));
const Live = lazy(() => import('./components/Live').then((m) => ({ default: m.Live })));
const Insights = lazy(() => import('./components/Insights').then((m) => ({ default: m.Insights })));
const Issues = lazy(() => import('./components/Issues').then((m) => ({ default: m.Issues })));
const Crashes = lazy(() => import('./components/Crashes').then((m) => ({ default: m.Crashes })));
const Spark = lazy(() => import('./components/Spark').then((m) => ({ default: m.Spark })));
const Logs = lazy(() => import('./components/Logs').then((m) => ({ default: m.Logs })));
const Mods = lazy(() => import('./components/Mods').then((m) => ({ default: m.Mods })));
const ModTree = lazy(() => import('./components/ModTree').then((m) => ({ default: m.ModTree })));
const Backups = lazy(() => import('./components/Backups').then((m) => ({ default: m.Backups })));
const Session = lazy(() => import('./components/Session').then((m) => ({ default: m.Session })));
const Startup = lazy(() => import('./components/Startup').then((m) => ({ default: m.Startup })));
const Activity = lazy(() => import('./components/Activity').then((m) => ({ default: m.Activity })));
const Sources = lazy(() => import('./components/Sources').then((m) => ({ default: m.Sources })));
const Docs = lazy(() => import('./components/Docs').then((m) => ({ default: m.Docs })));
const Roadmap = lazy(() => import('./components/Roadmap').then((m) => ({ default: m.Roadmap })));
const Settings = lazy(() => import('./components/Settings').then((m) => ({ default: m.Settings })));
const Kit = lazy(() => import('./components/Kit').then((m) => ({ default: m.Kit })));

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 10_000,
      refetchOnWindowFocus: false,
      retry: 1,
    },
  },
});

function MainContent() {
  const { page } = useNav();

  if (page === 'issues') return <Issues key="issues" />;
  if (page === 'live') return <Live key="live" />;
  if (page === 'startup') return <Startup key="startup" />;
  if (page === 'backups') return <Backups key="backups" />;
  if (page === 'insights') return <Insights key="insights" />;
  if (page === 'session') return <Session key="session" />;
  if (page === 'crashes') return <Crashes key="crashes" />;
  if (page === 'spark') return <Spark key="spark" />;
  if (page === 'logs') return <Logs key="logs" />;
  if (page === 'mods') return <Mods key="mods" />;
  if (page === 'mod-tree') return <ModTree key="mod-tree" />;
  if (page === 'activity') return <Activity key="activity" />;
  if (page === 'sources') return <Sources key="sources" />;
  if (page === 'docs') return <Docs key="docs" />;
  if (page === 'roadmap') return <Roadmap key="roadmap" />;
  if (page === 'settings') return <Settings key="settings" />;
  if (page === 'kit') return <Kit key="kit" />;
  return <Overview key="overview" />;
}

import { Component, type ErrorInfo, type ReactNode } from 'react';
import { TimezoneProvider } from '@/app/timezone';

class ErrorBoundary extends Component<{ children: ReactNode }, { hasError: boolean; error: Error | null }> {
  constructor(props: { children: ReactNode }) {
    super(props);
    this.state = { hasError: false, error: null };
  }

  static getDerivedStateFromError(error: Error) {
    return { hasError: true, error };
  }

  componentDidCatch(error: Error, errorInfo: ErrorInfo) {
    console.error('WatchTower UI Render Error:', error, errorInfo);
  }

  render() {
    if (this.state.hasError) {
      return (
        <div className="p-8 max-w-2xl mx-auto my-12 border border-red-500/40 bg-red-500/10 text-red-400 font-mono text-xs space-y-4">
          <div className="flex items-center gap-2 font-bold text-sm text-red-300">
            <span>[UI Render Exception]</span>
          </div>
          <p className="m-0 font-sans text-muted-foreground">{this.state.error?.message || 'An unexpected rendering error occurred.'}</p>
          <pre className="p-3 bg-black/50 border border-border text-[0.7rem] overflow-x-auto whitespace-pre-wrap">
            {this.state.error?.stack || String(this.state.error)}
          </pre>
          <button
            type="button"
            onClick={() => window.location.reload()}
            className="px-3 py-1.5 bg-red-500 text-white font-bold hover:bg-red-600 transition-colors cursor-pointer"
          >
            Reload Dashboard
          </button>
        </div>
      );
    }
    return this.props.children;
  }
}

function Main() {
  const { page } = useNav();
  const bootstrap = useSessionStore((s) => s.bootstrap);
  const bootPhase = useSessionStore((s) => s.bootPhase);
  const session = useSessionStore((s) => s.session);

  useEffect(() => {
    void bootstrap();
  }, [bootstrap]);

  const role = roleFromSession(session);
  const showApp =
    (bootPhase === 'wizard' || bootPhase === 'ready') && role !== 'unknown';

  if (!showApp) {
    return <AuthGate />;
  }

  if (bootPhase === 'wizard') {
    return (
      <OnboardingShell
        onFinished={() => {
          completeSetupWizard();
          useSessionStore.getState().setBootPhase('ready');
        }}
      />
    );
  }

  return (
    <DeskShell>
      <ErrorBoundary>
        <Suspense fallback={<PageSkeleton page={page} />}>
          <MainContent />
        </Suspense>
      </ErrorBoundary>
    </DeskShell>
  );
}

export function App() {
  return (
    <QueryClientProvider client={queryClient}>
      <ThemeProvider>
        <TimezoneProvider>
          <NavProvider>
            <Main />
          </NavProvider>
        </TimezoneProvider>
      </ThemeProvider>
    </QueryClientProvider>
  );
}
