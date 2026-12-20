import { useEffect, useId, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { Button } from './Button';
import { ConfirmDialog } from './ConfirmDialog';

type Props = {
  open: boolean;
  title: string;
  onClose: () => void;
  children: ReactNode;
  /** Wide is about 960px; narrow matches the confirm dialog. */
  size?: 'wide' | 'narrow';
  /** Optional footer row, pinned under the scrolling body. */
  footer?: ReactNode;
  /** True when the content holds edits that closing would lose. Closing then asks first. */
  dirty?: boolean;
  /** Small line under the title, for example a file size. */
  subtitle?: ReactNode;
};

/** A general dialog on the native <dialog> element. Content scrolls, the title stays. */
export function Dialog({ open, title, onClose, children, size = 'wide', footer, dirty = false, subtitle }: Props) {
  const ref = useRef<HTMLDialogElement>(null);
  const opener = useRef<HTMLElement | null>(null);
  const titleId = useId();
  const [asking, setAsking] = useState(false);

  useEffect(() => {
    const dlg = ref.current;
    if (!dlg) return;
    if (open && !dlg.open) {
      opener.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
      dlg.showModal();
    } else if (!open && dlg.open) {
      dlg.close();
    }
    if (!open) setAsking(false);
  }, [open]);

  function handleClose() {
    if (opener.current?.isConnected) opener.current.focus();
    opener.current = null;
    if (open) onClose();
  }

  function requestClose() {
    if (dirty) setAsking(true);
    else onClose();
  }

  return (
    <>
      <dialog
        ref={ref}
        className={`k-dialog k-dialog-${size}`}
        aria-labelledby={titleId}
        onCancel={(e) => {
          e.preventDefault();
          requestClose();
        }}
        onClose={handleClose}
        onMouseDown={(e) => {
          // A press on the backdrop lands on the dialog element itself, not on its content.
          if (e.target === ref.current) requestClose();
        }}
      >
        <header className="k-dialog-head">
          <div className="k-dialog-headtext">
            <h2 id={titleId} className="k-dialog-title">
              {title}
            </h2>
            {subtitle ? <p className="k-dialog-sub">{subtitle}</p> : null}
          </div>
          <Button kind="ghost" small onClick={requestClose}>
            Close
          </Button>
        </header>
        <div className="k-dialog-scroll">{open ? children : null}</div>
        {footer ? <footer className="k-dialog-foot">{footer}</footer> : null}
      </dialog>
      <ConfirmDialog
        open={asking}
        title="Discard your changes?"
        confirmLabel="Discard changes"
        cancelLabel="Keep editing"
        destructive
        onConfirm={() => {
          setAsking(false);
          onClose();
        }}
        onCancel={() => setAsking(false)}
      >
        You have edits that are not saved. Closing now loses them.
      </ConfirmDialog>
    </>
  );
}
