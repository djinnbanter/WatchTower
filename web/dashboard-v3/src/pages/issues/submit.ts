import { ApiError } from '../../api/client';
import type { WireIssuesAcks, WireOpsCache } from '../../api/wire.gen';
import { errorText } from '../../kit/format';

export type ReviewStatus = 'pending' | 'done' | 'failed' | 'undoing';
export type ReviewState = Record<string, ReviewStatus>;

export type ReviewEvent =
  | { type: 'start'; key: string }
  | { type: 'success'; key: string }
  | { type: 'fail'; key: string }
  | { type: 'undo'; key: string; stillReviewed: boolean }
  | { type: 'undone'; key: string }
  | { type: 'undo_failed'; key: string }
  | { type: 'reset'; key: string };

/** Whether the event should send a request. A second ack while one is pending, or an undo of a key no longer reviewed, sends nothing. */
export function shouldSend(state: ReviewState, e: ReviewEvent): boolean {
  const s = state[e.key];
  if (e.type === 'start') return s !== 'pending' && s !== 'done' && s !== 'undoing';
  if (e.type === 'undo') return e.stillReviewed && s === 'done';
  return false;
}

/** Returns the same object when the event changes nothing. */
export function reviewState(prev: ReviewState, e: ReviewEvent): ReviewState {
  const s = prev[e.key];
  const set = (v: ReviewStatus): ReviewState => ({ ...prev, [e.key]: v });
  switch (e.type) {
    case 'start':
      return shouldSend(prev, e) ? set('pending') : prev;
    case 'success':
      return s === 'pending' ? set('done') : prev;
    case 'fail':
      return s === 'pending' ? set('failed') : prev;
    case 'undo':
      return shouldSend(prev, e) ? set('undoing') : prev;
    case 'undone': {
      if (s !== 'undoing') return prev;
      const rest = { ...prev };
      delete rest[e.key];
      return rest;
    }
    case 'undo_failed':
      return s === 'undoing' ? set('done') : prev;
    case 'reset': {
      if (!(e.key in prev)) return prev;
      const rest = { ...prev };
      delete rest[e.key];
      return rest;
    }
  }
}

export const showUndo = (state: ReviewState, key: string): boolean => state[key] === 'done';
export const rowHidden = (state: ReviewState, key: string): boolean =>
  state[key] === 'pending' || state[key] === 'done';

export function nextOpenKey(keys: readonly string[], current: string | null, step: 1 | -1): string | null {
  if (keys.length === 0) return null;
  if (!current) return keys[0];
  const idx = keys.indexOf(current);
  if (idx < 0) return keys[0];
  const next = Math.max(0, Math.min(keys.length - 1, idx + step));
  return keys[next] ?? null;
}

export function nextAfterReview(
  sectionKeys: readonly string[],
  reviewedKey: string,
  otherSectionKeys: readonly string[],
): string | null {
  const idx = sectionKeys.indexOf(reviewedKey);
  if (idx >= 0) {
    const after = sectionKeys[idx + 1] ?? sectionKeys[idx - 1];
    if (after && after !== reviewedKey) return after;
  }
  return otherSectionKeys.find((k) => k !== reviewedKey) ?? null;
}

export function shouldHandleKey(target: { tagName?: string; isContentEditable?: boolean } | null): boolean {
  if (!target) return true;
  if (target.isContentEditable) return false;
  const tag = (target.tagName ?? '').toUpperCase();
  return tag !== 'INPUT' && tag !== 'TEXTAREA' && tag !== 'SELECT';
}

export function issueAckErrorText(err: unknown): string {
  if (err instanceof ApiError && err.status === 403) {
    if (!err.code || err.code === 'read_only_account' || err.code === 'capability_required' || err.code === 'forbidden') {
      return "Your role can't mark issues reviewed.";
    }
  }
  const copy = errorText(err);
  return `${copy.title} ${copy.detail}`;
}

export function suppressErrorText(err: unknown): string {
  if (err instanceof ApiError && err.status === 403 && (!err.code || err.code === 'read_only_account' || err.code === 'forbidden')) {
    return "Your role can't suppress rules.";
  }
  if (err instanceof ApiError && err.status === 0) {
    const copy = errorText(err);
    return `${copy.title} ${copy.detail}`;
  }
  return 'Could not suppress this issue.';
}

export function isStillReviewed(
  key: string,
  acks: WireIssuesAcks | undefined,
  ops: WireOpsCache | undefined,
): boolean {
  const map = acks?.acknowledged_issues;
  if (!map || !(key in map)) return false;
  const row = ops?.issues_list?.find((r) => r.key === key);
  if (row?.ledger && (row.status === 'open' || row.status === 'resolved')) return false;
  return true;
}
