export type DataKeptCategory = {
  id: string;
  label: string;
  description: string;
  unit: 'days' | 'hours';
  supports_until_full: boolean;
  current_count: number;
  bytes: number;
  editable: boolean;
  owner_only: boolean;
  restart_required: boolean;
  days_key?: string;
  days_conf_key?: string;
  days?: number;
  days_default?: number;
  days_min?: number;
  days_max?: number;
  cap_key?: string;
  cap_conf_key?: string;
  cap?: number;
  cap_default?: number;
  cap_min?: number;
  cap_max?: number;
  cap_label?: string;
};

export const EMPTY_REMOVAL_TEXT = 'Nothing is old enough to be removed yet';

export type DataKeptDoc = {
  storage_engine: string;
  total_bytes: number;
  categories: DataKeptCategory[];
};

export type DataKeptPreviewItem = {
  id: string;
  label: string;
  remove_count: number;
  unit: string;
  message: string;
  /** Only saved reports and database backups: the files that go, oldest first (first 20). */
  names?: string[];
  names_more?: number;
};

export type DataKeptPreviewDoc = {
  total_remove: number;
  items: DataKeptPreviewItem[];
};

export type CategoryDraft = {
  untilFull?: boolean;
  daysText?: string;
  capText?: string;
};

export type DataKeptDrafts = Record<string, CategoryDraft>;

export type DataKeptErrors = Record<string, { days?: string; cap?: string }>;

const camel = (k: string): string => k.replace(/_([a-z])/g, (_, c: string) => c.toUpperCase());

export function formatDataBytes(bytes: number | undefined): string {
  const b = typeof bytes === 'number' && Number.isFinite(bytes) && bytes >= 0 ? bytes : 0;
  if (b < 1024) return `${Math.round(b)} B`;
  if (b < 1024 * 1024) return `${Math.round(b / 1024)} KB`;
  if (b < 1024 * 1024 * 1024) return `${(b / (1024 * 1024)).toFixed(1)} MB`;
  return `${(b / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

export function engineDisplayName(engine: string | undefined): string {
  if (engine === 'sqlite') return 'Database (SQLite)';
  if (engine === 'memory') return 'Memory only';
  return 'JSON files';
}

export function effectiveDays(c: DataKeptCategory, draft?: CategoryDraft): number | undefined {
  if (c.days_key === undefined || c.days === undefined) return undefined;
  if (draft?.untilFull !== undefined) {
    if (draft.untilFull && c.supports_until_full) return 0;
  } else if (c.days === 0 && c.supports_until_full && draft?.daysText === undefined) {
    return 0;
  }
  if (draft?.daysText !== undefined) {
    const n = Number(draft.daysText.trim());
    return Number.isInteger(n) ? n : NaN;
  }
  return c.days === 0 ? Math.max(1, c.days_min ?? 1) : c.days;
}

export function effectiveCap(c: DataKeptCategory, draft?: CategoryDraft): number | undefined {
  if (c.cap_key === undefined || c.cap === undefined) return undefined;
  if (draft?.capText !== undefined) {
    const n = Number(draft.capText.trim());
    return Number.isInteger(n) ? n : NaN;
  }
  return c.cap;
}

export function validateDataKeptDrafts(
  categories: readonly DataKeptCategory[],
  drafts: DataKeptDrafts,
): DataKeptErrors {
  const errors: DataKeptErrors = {};
  for (const c of categories) {
    if (!c.editable) continue;
    const d = drafts[c.id];
    if (!d) continue;
    const entry: { days?: string; cap?: string } = {};

    if (c.days_key !== undefined && c.days !== undefined) {
      const isUntilFull =
        c.supports_until_full &&
        (d.untilFull === true || (d.untilFull === undefined && c.days === 0 && d.daysText === undefined));
      if (!isUntilFull) {
        const min = Math.max(1, c.days_min ?? 1);
        const max = c.days_max ?? 3650;
        const text = d.daysText !== undefined ? d.daysText.trim() : String(c.days === 0 ? '' : c.days);
        const parsed = Number(text);
        if (text === '' || !Number.isInteger(parsed) || parsed < min || parsed > max) {
          entry.days = `Use a whole number from ${min} to ${max}.`;
        }
      }
    }

    if (c.cap_key !== undefined && c.cap !== undefined && d.capText !== undefined) {
      const min = c.cap_min ?? 1;
      const max = c.cap_max ?? 50000;
      const text = d.capText.trim();
      const parsed = Number(text);
      if (text === '' || !Number.isInteger(parsed) || parsed < min || parsed > max) {
        entry.cap = `Use a whole number from ${min} to ${max}.`;
      }
    }

    if (entry.days || entry.cap) errors[c.id] = entry;
  }
  return errors;
}

export function changedCategoryIds(
  categories: readonly DataKeptCategory[],
  drafts: DataKeptDrafts,
): string[] {
  const changed: string[] = [];
  for (const c of categories) {
    if (!c.editable) continue;
    const d = drafts[c.id];
    if (!d) continue;
    const daysNow = effectiveDays(c, d);
    const capNow = effectiveCap(c, d);
    const daysChanged = c.days_key !== undefined && daysNow !== c.days;
    const capChanged = c.cap_key !== undefined && capNow !== c.cap;
    if (daysChanged || capChanged) changed.push(c.id);
  }
  return changed;
}

export function hasTightenedSettings(
  categories: readonly DataKeptCategory[],
  drafts: DataKeptDrafts,
): boolean {
  for (const c of categories) {
    if (!c.editable) continue;
    const d = drafts[c.id];
    if (!d) continue;
    if (c.days_key !== undefined && c.days !== undefined) {
      const after = effectiveDays(c, d);
      if (typeof after === 'number' && Number.isFinite(after)) {
        if ((c.days === 0 && after > 0) || (c.days > 0 && after > 0 && after < c.days)) {
          return true;
        }
      }
    }
    if (c.cap_key !== undefined && c.cap !== undefined) {
      const afterCap = effectiveCap(c, d);
      if (typeof afterCap === 'number' && Number.isFinite(afterCap) && afterCap < c.cap) {
        return true;
      }
    }
  }
  return false;
}

export function toDataKeptWritePayload(
  categories: readonly DataKeptCategory[],
  drafts: DataKeptDrafts,
): Record<string, number> {
  const payload: Record<string, number> = {};
  for (const c of categories) {
    if (!c.editable) continue;
    const d = drafts[c.id];
    if (!d) continue;
    if (c.days_key !== undefined && c.days !== undefined) {
      const daysVal = effectiveDays(c, d);
      if (typeof daysVal === 'number' && Number.isInteger(daysVal) && daysVal !== c.days) {
        payload[camel(c.days_key)] = daysVal;
      }
    }
    if (c.cap_key !== undefined && c.cap !== undefined) {
      const capVal = effectiveCap(c, d);
      if (typeof capVal === 'number' && Number.isInteger(capVal) && capVal !== c.cap) {
        payload[camel(c.cap_key)] = capVal;
      }
    }
  }
  return payload;
}

export function previewNoticeText(preview: DataKeptPreviewDoc | null | undefined): string {
  if (!preview || (preview.total_remove ?? 0) === 0 || preview.items.length === 0) {
    return EMPTY_REMOVAL_TEXT;
  }
  return 'Saving deletes these older records:';
}

export function categoryDefaultLabel(c: DataKeptCategory): string | null {
  const parts: string[] = [];
  if (c.days_key !== undefined && c.days_default !== undefined) {
    parts.push(c.days_default === 0 && c.supports_until_full ? 'Keep until full' : `${c.days_default} ${c.unit}`);
  }
  if (c.cap_key !== undefined && c.cap_default !== undefined) {
    parts.push(`max ${c.cap_default.toLocaleString('en-US')} ${c.cap_label ?? 'items'}`);
  }
  return parts.length > 0 ? `Default: ${parts.join(', ')}` : null;
}

export function isCategoryAtDefault(c: DataKeptCategory, draft?: CategoryDraft): boolean {
  if (c.days_key !== undefined && c.days_default !== undefined) {
    if (effectiveDays(c, draft) !== c.days_default) return false;
  }
  if (c.cap_key !== undefined && c.cap_default !== undefined) {
    if (effectiveCap(c, draft) !== c.cap_default) return false;
  }
  return true;
}

export function resetCategoryDraft(c: DataKeptCategory): CategoryDraft {
  const next: CategoryDraft = {};
  if (c.days_key !== undefined && c.days_default !== undefined) {
    if (c.days_default === 0 && c.supports_until_full) {
      next.untilFull = true;
    } else {
      next.untilFull = false;
      next.daysText = String(c.days_default);
    }
  }
  if (c.cap_key !== undefined && c.cap_default !== undefined) {
    next.capText = String(c.cap_default);
  }
  return next;
}

export function resetAllDrafts(categories: readonly DataKeptCategory[]): DataKeptDrafts {
  const out: DataKeptDrafts = {};
  for (const c of categories) {
    if (!c.editable) continue;
    if (c.days_default === undefined && c.cap_default === undefined) continue;
    out[c.id] = resetCategoryDraft(c);
  }
  return out;
}

export function anyCategoryNotDefault(
  categories: readonly DataKeptCategory[],
  drafts: DataKeptDrafts,
): boolean {
  return categories.some(
    (c) => c.editable && (c.days_default !== undefined || c.cap_default !== undefined) && !isCategoryAtDefault(c, drafts[c.id]),
  );
}

export const DATA_KEPT_PREVIEW_DEBOUNCE_MS = 400;

export type Debouncer = { call: () => void; cancel: () => void };

/** Runs `fn` once, `ms` after the last call. Used so typing does not hit the preview route per keystroke. */
export function createDebouncer(fn: () => void, ms: number = DATA_KEPT_PREVIEW_DEBOUNCE_MS): Debouncer {
  let timer: ReturnType<typeof setTimeout> | undefined;
  const cancel = () => {
    if (timer !== undefined) clearTimeout(timer);
    timer = undefined;
  };
  return {
    cancel,
    call: () => {
      cancel();
      timer = setTimeout(() => {
        timer = undefined;
        fn();
      }, ms);
    },
  };
}

/** The line shown under a changed row: what would be removed, or that nothing is old enough yet. */
export function rowPreviewMessage(preview: DataKeptPreviewDoc | null | undefined, id: string): string | null {
  if (!preview) return null;
  const item = preview.items.find((i) => i.id === id);
  if (!item || item.remove_count <= 0) return EMPTY_REMOVAL_TEXT;
  const n = item.remove_count.toLocaleString('en-US');
  return `Would remove ${n} ${item.label.toLowerCase()}`;
}

export type RemovalPopupLine = { id: string; text: string; names: string[]; more: string };

const SINGULAR: Record<string, string> = {
  'closed issues': 'closed issue',
  'mod history': 'mod history entry',
  'player sessions': 'player session',
  'saved reports': 'saved report',
  'audit log': 'audit log entry',
  'lag incidents': 'lag incident',
  'weekly digests': 'weekly digest',
  'pre-upgrade database backups': 'pre-upgrade database backup',
};

const PLURAL: Record<string, string> = {
  'mod history': 'mod history entries',
  'audit log': 'audit log entries',
};

/** One line per kind for the popup after Save: the count, plus file names where the kind is real files. */
export function removalPopupLines(preview: DataKeptPreviewDoc | null | undefined): RemovalPopupLine[] {
  if (!preview) return [];
  return preview.items
    .filter((i) => i.remove_count > 0)
    .map((i) => {
      const label = i.label.toLowerCase();
      const noun = i.remove_count === 1 ? (SINGULAR[label] ?? label) : (PLURAL[label] ?? label);
      const more = (i.names_more ?? 0) > 0 ? `and ${(i.names_more ?? 0).toLocaleString('en-US')} more` : '';
      return { id: i.id, text: `${i.remove_count.toLocaleString('en-US')} ${noun}`, names: i.names ?? [], more };
    });
}
