export type CopyOutcome = 'copied' | 'fallback';

export type CopyDocumentLike = {
  body?: {
    appendChild?: (node: unknown) => unknown;
    removeChild?: (node: unknown) => unknown;
  } | null;
  createElement?: (tag: string) => unknown;
  execCommand?: (commandId: string) => boolean;
};

export type CopyEnv = {
  navigator?: {
    clipboard?: {
      writeText?: (text: string) => Promise<void>;
    };
  };
  document?: Document | CopyDocumentLike;
  openFallback?: (text: string) => void;
};

function defaultOpenFallback(text: string): void {
  if (typeof document === 'undefined' || !document.body) return;

  const dialog = document.createElement('dialog');
  dialog.className = 'k-dialog k-dialog-narrow k-copy-dialog';

  const head = document.createElement('header');
  head.className = 'k-dialog-head';
  const headText = document.createElement('div');
  headText.className = 'k-dialog-headtext';
  const title = document.createElement('h2');
  title.className = 'k-dialog-title';
  title.textContent = 'Copy text';
  const sub = document.createElement('p');
  sub.className = 'k-dialog-sub';
  sub.textContent = 'Press Ctrl+C to copy';
  headText.appendChild(title);
  headText.appendChild(sub);
  head.appendChild(headText);
  dialog.appendChild(head);

  const body = document.createElement('div');
  body.className = 'k-copy-body';
  const box = document.createElement('textarea');
  box.className = 'k-copy-textarea';
  box.readOnly = true;
  box.value = text;
  box.rows = Math.min(10, Math.max(3, text.split('\n').length));
  box.setAttribute('aria-label', 'Text to copy');
  box.addEventListener('click', () => {
    box.select();
  });
  body.appendChild(box);
  dialog.appendChild(body);

  const actions = document.createElement('div');
  actions.className = 'k-dialog-actions k-dialog-foot';
  const closeBtn = document.createElement('button');
  closeBtn.type = 'button';
  closeBtn.className = 'k-btn k-btn-ghost';
  closeBtn.textContent = 'Close';
  closeBtn.addEventListener('click', () => {
    dialog.close();
  });
  actions.appendChild(closeBtn);
  dialog.appendChild(actions);

  dialog.addEventListener('close', () => {
    dialog.remove();
  });

  document.body.appendChild(dialog);
  if (typeof dialog.showModal === 'function') {
    dialog.showModal();
  } else {
    dialog.setAttribute('open', 'true');
  }
  box.focus();
  box.select();
}

type HiddenTextarea = {
  value: string;
  setAttribute?: (k: string, v: string) => void;
  style?: Record<string, string>;
  focus?: () => void;
  select?: () => void;
  setSelectionRange?: (start: number, end: number) => void;
  remove?: () => void;
};

function tryExecCommandCopy(text: string, doc: NonNullable<CopyEnv['document']>): boolean {
  if (!doc.createElement || !doc.body?.appendChild || typeof doc.execCommand !== 'function') {
    return false;
  }
  const ta = doc.createElement('textarea') as HiddenTextarea;
  ta.value = text;
  ta.setAttribute?.('readonly', '');
  ta.setAttribute?.('aria-hidden', 'true');
  if (ta.style) {
    ta.style.position = 'fixed';
    ta.style.top = '0';
    ta.style.left = '-9999px';
    ta.style.opacity = '0';
  }
  doc.body.appendChild(ta as never);
  try {
    ta.focus?.();
    ta.select?.();
    ta.setSelectionRange?.(0, text.length);
    return Boolean(doc.execCommand('copy'));
  } catch {
    return false;
  } finally {
    if (typeof ta.remove === 'function') {
      ta.remove();
    } else if (doc.body.removeChild) {
      doc.body.removeChild(ta as never);
    }
  }
}

/**
 * Copy text to the clipboard cleanly on both HTTPS/localhost and plain HTTP LAN URLs.
 * Uses navigator.clipboard first, falls back to a hidden textarea + execCommand('copy'),
 * and opens a pre-selected "Press Ctrl+C to copy" box if the browser blocks both.
 */
export async function copyText(text: string, env?: CopyEnv): Promise<CopyOutcome> {
  const nav = env && 'navigator' in env ? env.navigator : (typeof navigator !== 'undefined' ? navigator : undefined);
  const doc = env && 'document' in env ? env.document : (typeof document !== 'undefined' ? document : undefined);
  const openFallback = env?.openFallback ?? defaultOpenFallback;

  const writeText = nav?.clipboard?.writeText;
  if (typeof writeText === 'function') {
    try {
      await writeText.call(nav!.clipboard, text);
      return 'copied';
    } catch {
      // Fall through to execCommand fallback.
    }
  }

  if (doc && tryExecCommandCopy(text, doc)) {
    return 'copied';
  }

  openFallback(text);
  return 'fallback';
}
