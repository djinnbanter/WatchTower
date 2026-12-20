import type { MouseEvent, ReactNode } from 'react';
import { Rail } from './Rail';
import { SearchPalette } from './search/SearchPalette';
import { TopBar } from './TopBar';
import { StorageBanner } from '../storage/StorageBanner';
import { useZoneMigration } from '../pages/settings/useZoneSync';

function skipToContent(e: MouseEvent<HTMLAnchorElement>) {
  e.preventDefault();
  document.getElementById('main')?.focus();
}

export function Shell({ children }: { children: ReactNode }) {
  // Once per signed in session, on every page: copies a zone left in this browser up to the account.
  useZoneMigration();
  return (
    <div className="shell">
      <a className="skip-link" href="#main" onClick={skipToContent}>Skip to content</a>
      <Rail />
      <SearchPalette />
      <div className="shell-main">
        <TopBar />
        <main id="main" tabIndex={-1} className="shell-content"><StorageBanner />{children}</main>
      </div>
    </div>
  );
}
