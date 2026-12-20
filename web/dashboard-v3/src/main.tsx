import { QueryClientProvider } from '@tanstack/react-query';
import { Router as WouterRouter } from 'wouter';
import { createRoot } from 'react-dom/client';
import { createQueryClient } from './api/query';
import { installDemoApi } from './api/demo';
import { useTabLocation } from './app/locationHook';
import { AppearanceProvider, applyCachedAppearance } from './app/AppearanceProvider';
import { Router } from './app/router';
import { AuthGate } from './auth/AuthGate';
import { installUnauthorizedHandler } from './auth/useSession';
import { Shell } from './app/Shell';
import { ToastProvider } from './kit/Toast';
import { RootBoundary } from './screens/Boundary';
import './styles/tokens.css';
import './styles/fonts.css';
import './styles/font-choice.css';
import './styles/base.css';
import './styles/type.css';
import './styles/shell.css';
import './styles/page.css';
import './kit/kit.css';
import './screens/screens.css';
import './styles/black.css';

if (import.meta.env.VITE_STATIC_DEMO) installDemoApi();

const queryClient = createQueryClient();
installUnauthorizedHandler(queryClient);
applyCachedAppearance();

createRoot(document.getElementById('root')!).render(
  <RootBoundary>
    <QueryClientProvider client={queryClient}>
      <AppearanceProvider>
        <WouterRouter hook={useTabLocation}>
          <AuthGate>
            <ToastProvider>
              <Shell>
                <Router />
              </Shell>
            </ToastProvider>
          </AuthGate>
        </WouterRouter>
      </AppearanceProvider>
    </QueryClientProvider>
  </RootBoundary>,
);
