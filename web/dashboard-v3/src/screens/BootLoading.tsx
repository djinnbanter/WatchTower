import { useRef } from 'react';
import { useFocusHeading, useScreenTitle } from './Frame';
import { BOOT, TITLES } from './states-copy';
import { buildVersion } from './version';
import './screens.css';

/** DeskLoading boot screen. Only the status line is live; the board's step list is a preview, so it is not built. */
export function BootLoading() {
  useScreenTitle(TITLES.boot);
  const ref = useRef<HTMLElement>(null);
  useFocusHeading(ref);
  const version = buildVersion();
  return (
    <div className="sc-boot">
      <main className="sc-boot-col" ref={ref}>
        <p className="sc-wm" aria-hidden="true">
          <span className="sc-wm-watch">WATCH</span>
          <span className="sc-wm-tower">TOWER</span>
        </p>
        <h1 className="sc-sr">{BOOT.heading}</h1>
        <p role="status" className="sc-status">
          {BOOT.status}
        </p>
      </main>
      <p className="sc-version">
        <span>{BOOT.footLeft}</span>
        {version ? <span>{version}</span> : null}
      </p>
      <div className="sc-stripe" aria-hidden="true" />
    </div>
  );
}
