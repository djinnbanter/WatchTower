import { useEffect, useRef, type ReactNode, type RefObject } from 'react';
import { Mark } from '../app/Wordmark';
import { Tag, type Tone } from '../kit/Tag';
import { BOOT } from './states-copy';
import './screens.css';

/** Sets the tab title while the screen shows and restores it after, as AuthScreen does. */
export function useScreenTitle(title: string): void {
  useEffect(() => {
    document.title = title;
    return () => {
      document.title = 'WatchTower';
    };
  }, [title]);
}

/** Moves focus to the screen's h1 so a screen reader reads it and focus never falls back to the body. */
export function useFocusHeading(ref: RefObject<HTMLElement | null>): void {
  useEffect(() => {
    const h1 = ref.current?.querySelector('h1');
    if (!h1) return;
    h1.tabIndex = -1;
    h1.focus({ preventScroll: true });
  }, [ref]);
}

type PanelProps = { tag: string; tone?: Tone; note?: string; alert?: boolean; children: ReactNode };

/** DeskErrors panel: a tag on the left of the head, a quiet note on the right, 30px 32px body. */
export function StatePanel({ tag, tone = 'neutral', note, alert, children }: PanelProps) {
  return (
    <section className="k-panel" role={alert ? 'alert' : undefined}>
      <div className="k-panel-head">
        <h3 className="k-errpanel-title">
          <Tag tone={tone}>{tag}</Tag>
        </h3>
        {note ? <span className="k-panel-note">{note}</span> : null}
      </div>
      <div className="k-errpanel-body">{children}</div>
    </section>
  );
}

/** The brand row of DeskErrors full screens: mark, 18px wordmark, "Server dashboard". */
function BrandRow() {
  return (
    <div className="sc-brand">
      <Mark height={36} />
      <span className="sc-brand-text">
        <span className="wordmark" style={{ fontSize: 18 }}>
          <span className="sc-wm-watch">WATCH</span>
          <span className="sc-wm-on">TOWER</span>
        </span>
        <span className="sc-brand-sub">{BOOT.footLeft}</span>
      </span>
    </div>
  );
}

/** A whole-window screen for states where the shell cannot draw. */
export function FullScreen({ title, children }: { title: string; children: ReactNode }) {
  useScreenTitle(title);
  const ref = useRef<HTMLDivElement>(null);
  useFocusHeading(ref);
  return (
    <main className="sc-full" ref={ref}>
      <div className="sc-full-col">
        <BrandRow />
        {children}
      </div>
    </main>
  );
}

/** A state that replaces a page's content while the rail and top bar stay. `pageTitle` is the board's uppercase title above the panel. */
export function PagePanel({ title, pageTitle, children }: { title: string; pageTitle?: string; children: ReactNode }) {
  useScreenTitle(title);
  const ref = useRef<HTMLDivElement>(null);
  useFocusHeading(ref);
  return (
    <div className="page" ref={ref}>
      {pageTitle ? (
        <div className="t-head">
          <h1 className="t-title">{pageTitle}</h1>
        </div>
      ) : null}
      {children}
    </div>
  );
}
