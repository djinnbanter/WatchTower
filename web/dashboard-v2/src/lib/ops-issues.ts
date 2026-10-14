import { asArray, asRecord, str } from './utils.ts';

export function openIssuesLive(ops: unknown): Record<string, unknown>[] {
  const rec = asRecord(ops);
  return asArray<Record<string, unknown>>(rec.issues_live).filter((row) => {
    return str(row.status, 'open').toLowerCase() === 'open';
  });
}

export function openIssueCount(ops: unknown): number {
  return openIssuesLive(ops).length;
}
