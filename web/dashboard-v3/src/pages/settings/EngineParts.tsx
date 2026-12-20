import type { ReactNode } from 'react';

/** The board switch (DeskSettings swStyle): a track, a dot and the word On or Off. */
export function SwitchButton({ id, on, disabled, labelledBy, title, onClick }: { id?: string; on: boolean; disabled?: boolean; labelledBy: string; title?: string; onClick: () => void }) {
  return (
    <button type="button" id={id} className="en-sw" aria-pressed={on} aria-labelledby={labelledBy} disabled={disabled} title={title || undefined} onClick={onClick}>
      <span className="en-track" aria-hidden="true">
        <span className="en-dot" />
      </span>
      {on ? 'On' : 'Off'}
    </button>
  );
}

/** Panel head with the hairline under it. */
export function PanelHead({ id, title, children }: { id: string; title: string; children?: ReactNode }) {
  return (
    <div className="en-head">
      <span className="en-head-main">
        <h3 id={id} className="en-h">
          {title}
        </h3>
        {children}
      </span>
    </div>
  );
}
