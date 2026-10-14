export type InboxItem = {
  id: string;
  kind: string;
  title: string;
  body: string;
  href?: string;
  meta?: Record<string, unknown>;
};

export type InboxNav =
  | { kind: 'desk'; tab: string; panel?: string; group?: string }
  | { kind: 'external'; url: string };

export function parseInboxPayload(raw: Record<string, unknown> | null | undefined): InboxItem[] {
  const items = raw && Array.isArray(raw.items) ? raw.items : [];
  const out: InboxItem[] = [];
  for (const el of items) {
    if (!el || typeof el !== 'object' || Array.isArray(el)) continue;
    const o = el as Record<string, unknown>;
    const id = typeof o.id === 'string' ? o.id : '';
    if (!id) continue;
    const meta = o.meta && typeof o.meta === 'object' && !Array.isArray(o.meta)
      ? (o.meta as Record<string, unknown>)
      : undefined;
    out.push({
      id,
      kind: typeof o.kind === 'string' ? o.kind : '',
      title: typeof o.title === 'string' ? o.title : id,
      body: typeof o.body === 'string' ? o.body : '',
      href: typeof o.href === 'string' ? o.href : undefined,
      meta,
    });
  }
  return out;
}

export function inboxOpenTarget(item: InboxItem): InboxNav | null {
  if (item.kind === 'crash_group') {
    const group = typeof item.meta?.fingerprint === 'string' ? item.meta.fingerprint : undefined;
    return { kind: 'desk', tab: 'crashes', group };
  }
  if (item.kind === 'update_check') {
    return { kind: 'desk', tab: 'settings', panel: 'about' };
  }
  const href = item.href || '';
  if (/^https?:\/\//i.test(href)) return { kind: 'external', url: href };
  if (href.startsWith('?')) {
    const q = new URLSearchParams(href.slice(1));
    const tab = q.get('tab') || '';
    if (tab) {
      return {
        kind: 'desk',
        tab,
        panel: q.get('panel') || undefined,
        group: q.get('group') || undefined,
      };
    }
  }
  return null;
}
