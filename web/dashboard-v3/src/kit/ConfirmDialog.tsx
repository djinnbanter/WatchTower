import { useEffect, useId, useRef } from 'react';
import type { ReactNode } from 'react';
import { Button } from './Button';

type Props = {
  open: boolean;
  title: string;
  children: ReactNode;
  /** Names the action, for example "Delete this backup". */
  confirmLabel: string;
  cancelLabel?: string;
  /** True when the action loses data. */
  destructive?: boolean;
  /** True while the action runs: confirm is disabled and reads Working. */
  busy?: boolean;
  /** Disables the confirm button while still showing confirmLabel (e.g. awaiting checkbox). */
  confirmDisabled?: boolean;
  /** Hides the cancel button (e.g. terminal state with a single Close action). */
  hideCancel?: boolean;
  /** Extra class on the dialog, for a width or a layout the page needs. */
  className?: string;
  /** Reads on the confirm button while busy. Defaults to "Working". */
  busyLabel?: string;
  /** Reads on the cancel button while busy (it stays disabled). */
  cancelBusyLabel?: string;
  /** Moves keyboard focus to the confirm button when the dialog opens. */
  focusConfirm?: boolean;
  onConfirm: () => void;
  onCancel: () => void;
};

export function ConfirmDialog({
  open,
  title,
  children,
  confirmLabel,
  cancelLabel = 'Cancel',
  destructive = false,
  busy = false,
  confirmDisabled = false,
  hideCancel = false,
  className,
  busyLabel = 'Working',
  cancelBusyLabel,
  focusConfirm = false,
  onConfirm,
  onCancel,
}: Props) {
  const ref = useRef<HTMLDialogElement>(null);
  const opener = useRef<HTMLElement | null>(null);
  const titleId = useId();

  useEffect(() => {
    const dlg = ref.current;
    if (!dlg) return;
    if (open && !dlg.open) {
      opener.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
      dlg.showModal();
      if (focusConfirm) dlg.querySelector<HTMLElement>('[data-confirm]')?.focus();
    } else if (!open && dlg.open) {
      dlg.close();
    }
  }, [open]);

  function handleClose() {
    if (opener.current?.isConnected) opener.current.focus();
    opener.current = null;
    if (open) onCancel();
  }

  function cancel() {
    if (!busy) onCancel();
  }

  return (
    <dialog
      ref={ref}
      className={className ? `k-dialog ${className}` : 'k-dialog'}
      aria-labelledby={titleId}
      onCancel={(e) => {
        e.preventDefault();
        cancel();
      }}
      onClose={handleClose}
    >
      <h2 id={titleId} className="k-dialog-title">
        {title}
      </h2>
      <div className="k-dialog-body">{children}</div>
      <div className="k-dialog-actions">
        {!hideCancel && (
          <Button kind="ghost" onClick={cancel} disabled={busy}>
            {busy && cancelBusyLabel ? cancelBusyLabel : cancelLabel}
          </Button>
        )}
        <Button
          kind={destructive ? 'danger' : 'primary'}
          onClick={onConfirm}
          disabled={busy || confirmDisabled}
          aria-busy={busy}
          data-confirm=""
        >
          {busy ? busyLabel : confirmLabel}
        </Button>
      </div>
    </dialog>
  );
}
