import { ApiError } from '../../api/client';
import type { WireCrashesAcks } from '../../api/wire.gen';
import { errorText } from '../../kit/format';
import { isCrashAcked, type CrashGroupCard } from './view';

export type CrashReviewStatus = 'pending' | 'done' | 'failed' | 'undoing';
export type CrashReviewState = Record<string, CrashReviewStatus>;

export type CrashReviewEvent =
  | { type: 'start'; fingerprint: string }
  | { type: 'success'; fingerprint: string }
  | { type: 'fail'; fingerprint: string }
  | { type: 'undo'; fingerprint: string; stillReviewed: boolean }
  | { type: 'undone'; fingerprint: string }
  | { type: 'undo_failed'; fingerprint: string }
  | { type: 'reset'; fingerprint: string };

/** Prevents double-ack on pending/done groups and prevents stale undo when no longer reviewed. */
export function shouldSendCrash(state: CrashReviewState, e: CrashReviewEvent): boolean {
  const s = state[e.fingerprint];
  if (e.type === 'start') return s !== 'pending' && s !== 'done' && s !== 'undoing';
  if (e.type === 'undo') return e.stillReviewed && s === 'done';
  return false;
}

/** Pure state transitions for crash group review and undo. Returns the same reference when unchanged. */
export function crashReviewReducer(prev: CrashReviewState, e: CrashReviewEvent): CrashReviewState {
  const s = prev[e.fingerprint];
  const set = (v: CrashReviewStatus): CrashReviewState => ({ ...prev, [e.fingerprint]: v });
  switch (e.type) {
    case 'start':
      return shouldSendCrash(prev, e) ? set('pending') : prev;
    case 'success':
      return s === 'pending' ? set('done') : prev;
    case 'fail':
      return s === 'pending' ? set('failed') : prev;
    case 'undo':
      return shouldSendCrash(prev, e) ? set('undoing') : prev;
    case 'undone': {
      if (s !== 'undoing') return prev;
      const rest = { ...prev };
      delete rest[e.fingerprint];
      return rest;
    }
    case 'undo_failed':
      return s === 'undoing' ? set('done') : prev;
    case 'reset': {
      if (!(e.fingerprint in prev)) return prev;
      const rest = { ...prev };
      delete rest[e.fingerprint];
      return rest;
    }
  }
}

export const showCrashUndo = (state: CrashReviewState, fingerprint: string): boolean =>
  state[fingerprint] === 'done';

export const crashRowHidden = (state: CrashReviewState, fingerprint: string): boolean =>
  state[fingerprint] === 'pending' || state[fingerprint] === 'done';

export function filesToMoveBack(card: Pick<CrashGroupCard, 'memberFiles' | 'leadFile'>): string[] {
  const out: string[] = [];
  const seen = new Set<string>();
  for (const f of [...card.memberFiles, card.leadFile]) {
    if (typeof f === 'string' && f && !seen.has(f)) {
      seen.add(f);
      out.push(f);
    }
  }
  return out;
}

export function ackCrashBody(
  file: string,
  reviewed: boolean,
  card?: Pick<CrashGroupCard, 'category' | 'plainEnglish'>,
): { file: string; reviewed: boolean; category?: string; plain_english?: string } {
  const body: { file: string; reviewed: boolean; category?: string; plain_english?: string } = {
    file,
    reviewed,
  };
  if (reviewed && card?.category) body.category = card.category;
  if (reviewed && card?.plainEnglish) body.plain_english = card.plainEnglish;
  return body;
}

export function ackGroupBody(fingerprint: string): { fingerprint: string; scope: 'unreviewed' } {
  return { fingerprint, scope: 'unreviewed' };
}

export function ackAllBody(): { scope: 'unreviewed' } {
  return { scope: 'unreviewed' };
}

export function isGroupStillReviewed(
  card: Pick<CrashGroupCard, 'memberFiles' | 'leadFile'>,
  acks: WireCrashesAcks | undefined,
): boolean {
  const map = acks?.acknowledged_crashes;
  if (!map) return false;
  const files = filesToMoveBack(card);
  return files.length > 0 && files.every((f) => isCrashAcked(map, f));
}

export function nextCrashKey(
  keys: readonly string[],
  current: string | null,
  step: 1 | -1,
): string | null {
  if (keys.length === 0) return null;
  if (!current) return keys[0] ?? null;
  const idx = keys.indexOf(current);
  if (idx < 0) return keys[0] ?? null;
  const next = Math.max(0, Math.min(keys.length - 1, idx + step));
  return keys[next] ?? null;
}

export function nextAfterCrashReview(keys: readonly string[], reviewedFp: string): string | null {
  const idx = keys.indexOf(reviewedFp);
  if (idx < 0) return keys.find((k) => k !== reviewedFp) ?? null;
  return keys[idx + 1] ?? keys[idx - 1] ?? null;
}

export function shouldHandleCrashKey(
  target: { tagName?: string; isContentEditable?: boolean } | null,
): boolean {
  if (!target) return true;
  if (target.isContentEditable) return false;
  const tag = (target.tagName ?? '').toUpperCase();
  return tag !== 'INPUT' && tag !== 'TEXTAREA' && tag !== 'SELECT';
}

export function crashReviewErrorText(err: unknown): string {
  if (err instanceof ApiError && err.status === 403) {
    if (!err.code || err.code === 'read_only_account' || err.code === 'capability_required' || err.code === 'forbidden') {
      return "Your role can't mark crashes reviewed.";
    }
  }
  const copy = errorText(err);
  return `${copy.title} ${copy.detail}`;
}

export function crashScanErrorText(err: unknown): string {
  if (err instanceof ApiError && err.status === 403) {
    if (!err.code || err.code === 'read_only_account' || err.code === 'forbidden') {
      return "Your role can't scan crash reports.";
    }
  }
  const copy = errorText(err);
  return `${copy.title} ${copy.detail}`;
}

export function crashContextErrorText(err: unknown): string {
  if (err instanceof ApiError) {
    if (err.status === 403) return "Your role can't view pre-crash metrics.";
    if (err.status === 404) return 'No pre-crash metrics found for this report.';
  }
  const copy = errorText(err);
  return `${copy.title} ${copy.detail}`;
}

export function crashReportErrorText(err: unknown): string {
  if (err instanceof ApiError) {
    if (err.status === 403) return "Your role can't view raw crash reports.";
    if (err.status === 404) return 'Crash report file not found.';
  }
  const copy = errorText(err);
  return `${copy.title} ${copy.detail}`;
}

export function crashPageErrorText(err: unknown): string {
  if (err instanceof ApiError) {
    if (err.status === 403) return "Your role can't download crash report files.";
    if (err.status === 404) return 'The report file is not on the server any more.';
  }
  const copy = errorText(err);
  return `${copy.title} ${copy.detail}`;
}
