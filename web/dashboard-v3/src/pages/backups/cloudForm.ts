/** The S3-style storage form: one implementation for the setup wizard and Settings > Backups. */
import type { WireBackupsSources } from '../../api/wire.gen';
import { S3 } from '../setup/setupCopy';

type Rec = Record<string, unknown>;

export type S3Form = { endpoint: string; region: string; bucket: string; prefix: string; accessKey: string; secretKey: string };
const HOST = /^[A-Za-z0-9.-]+(:[0-9]{1,5})?$/;

/** Why the S3-style form cannot be sent yet, or an empty string. A saved key pair may stay blank (the server keeps it). */
export function s3Problem(f: S3Form, hadKeys: boolean): string {
  const endpoint = f.endpoint.trim();
  if (!endpoint || !f.bucket.trim() || (!hadKeys && (!f.accessKey.trim() || !f.secretKey.trim()))) return S3.fill;
  return HOST.test(endpoint) ? '' : S3.badAddress;
}

/** The PUT /api/backups/sources body (writes.json fields). A blank key is left out so a saved one is kept. */
export function s3Body(f: S3Form): Rec {
  const body: Rec = { enabled: true, endpoint: f.endpoint.trim(), region: f.region.trim(), bucket: f.bucket.trim(), prefix: f.prefix.trim() };
  if (f.accessKey.trim()) body.access_key = f.accessKey.trim();
  if (f.secretKey.trim()) body.secret_key = f.secretKey.trim();
  return body;
}

/** The POST /api/backups/sources/check reply (BackupSourceRoutes.java handleCheck): ran, and results[] with state, count, error. */
export function s3Outcome(reply: { ran?: boolean; results?: { state?: string; count?: number; error?: string }[] } | undefined): { ok: boolean; text: string } {
  const r = reply?.ran === true ? reply.results?.[0] : undefined;
  if (!r) return { ok: false, text: S3.notRun };
  if (r.state === 'ok') return { ok: true, text: S3.found(typeof r.count === 'number' ? r.count : 0) };
  return { ok: false, text: (r.error ?? '').trim() || S3.failed };
}

export const S3_EMPTY: S3Form = { endpoint: '', region: '', bucket: '', prefix: '', accessKey: '', secretKey: '' };

type Source = WireBackupsSources['sources'][number];

/** The form as the saved source fills it in. The key and secret never come back, so they start blank. */
export function s3FormFrom(source: Pick<Source, 'endpoint' | 'region' | 'bucket' | 'prefix'> | undefined): S3Form {
  return { ...S3_EMPTY, endpoint: source?.endpoint ?? '', region: source?.region ?? '', bucket: source?.bucket ?? '', prefix: source?.prefix ?? '' };
}

/** Whether a key and secret are already saved, so blank fields may stay blank. */
export const hasSavedKeys = (source: Pick<Source, 'has_secret'> | undefined): boolean => source?.has_secret === true;

/** Anything saved at all, so Remove has something to remove. */
export function hasSavedSource(source: Pick<Source, 'enabled' | 'has_secret' | 'bucket' | 'endpoint'> | undefined): boolean {
  return !!source && (source.enabled || source.has_secret || source.bucket.trim() !== '' || source.endpoint.trim() !== '');
}
