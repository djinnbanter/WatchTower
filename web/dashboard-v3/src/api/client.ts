import type { RoutePath } from './routes.gen';

export class ApiError extends Error {
  status: number;
  path: string;
  body: string;
  code?: string;

  constructor(status: number, path = '', body = '', code?: string) {
    super(`${status} ${path}`.trim());
    this.name = 'ApiError';
    this.status = status;
    this.path = path;
    this.body = body;
    this.code = code;
  }
}

let onUnauthorized: () => void = () => {};

export function setUnauthorizedHandler(fn: () => void): void {
  onUnauthorized = fn;
}

// The server answers 401 on a live session for wrong input, with its own error code.
const WRONG_INPUT = new Set(['invalid_credentials', 'invalid_password', 'invalid_code']);

function errorCode(body: string): string | undefined {
  try {
    const v = (JSON.parse(body) as { error?: unknown }).error;
    return typeof v === 'string' ? v : undefined;
  } catch {
    return undefined;
  }
}

const SIGN_IN_PATHS = new Set<string>(['/api/auth/login', '/api/auth/totp']);

async function request<T>(path: RoutePath, init: RequestInit & { headers: Record<string, string> }, url: string): Promise<T> {
  let res: Response;
  try {
    res = await fetch(url, { credentials: 'include', ...init });
  } catch (e) {
    throw new ApiError(0, path, e instanceof Error ? e.message : '');
  }
  if (!res.ok) {
    const body = await res.text().catch(() => '');
    const code = errorCode(body);
    const sessionEnded = res.status === 401 && !SIGN_IN_PATHS.has(path) && !(code && WRONG_INPUT.has(code));
    if (sessionEnded) onUnauthorized();
    throw new ApiError(res.status, path, body, code);
  }
  return parseBody<T>(path, res.status, await res.text());
}

/** An empty success body (204, or a bare 200) is a valid answer. A body that is not JSON is an error. */
export function parseBody<T>(path: string, status: number, text: string): T {
  if (!text.trim()) return undefined as T;
  try {
    return JSON.parse(text) as T;
  } catch {
    throw new ApiError(status, path, text);
  }
}

export function getJson<T>(path: RoutePath, query?: Record<string, string>): Promise<T> {
  const qs = query && Object.keys(query).length ? `?${new URLSearchParams(query)}` : '';
  return request<T>(path, { headers: { Accept: 'application/json' } }, `${path}${qs}`);
}

function jsonWrite<T>(method: 'POST' | 'PUT', path: RoutePath, body?: unknown): Promise<T> {
  const hasBody = body !== undefined;
  return request<T>(
    path,
    {
      method,
      headers: { Accept: 'application/json', ...(hasBody ? { 'Content-Type': 'application/json' } : {}) },
      ...(hasBody ? { body: JSON.stringify(body) } : {}),
    },
    path,
  );
}

/** A file download. Same errors and sign-out handling as the JSON calls; the body comes back as a blob. */
export async function getBlob(path: RoutePath, query?: Record<string, string>): Promise<Blob> {
  const qs = query && Object.keys(query).length ? `?${new URLSearchParams(query)}` : '';
  let res: Response;
  try {
    res = await fetch(`${path}${qs}`, { credentials: 'include' });
  } catch (e) {
    throw new ApiError(0, path, e instanceof Error ? e.message : '');
  }
  if (!res.ok) {
    const body = await res.text().catch(() => '');
    const code = errorCode(body);
    if (res.status === 401) onUnauthorized();
    throw new ApiError(res.status, path, body, code);
  }
  return res.blob();
}

export function postJson<T>(path: RoutePath, body?: unknown): Promise<T> {
  return jsonWrite<T>('POST', path, body);
}

export function putJson<T>(path: RoutePath, body?: unknown): Promise<T> {
  return jsonWrite<T>('PUT', path, body);
}

export function getJobJson<T>(jobId: string): Promise<T> {
  return request<T>(
    '/api/mods/mutate/jobs',
    { headers: { Accept: 'application/json' } },
    `/api/mods/mutate/jobs/${encodeURIComponent(jobId)}`,
  );
}

export function postBinary<T>(path: RoutePath, body: BodyInit, query?: Record<string, string>): Promise<T> {
  const qs = query && Object.keys(query).length ? `?${new URLSearchParams(query)}` : '';
  return request<T>(
    path,
    {
      method: 'POST',
      headers: { Accept: 'application/json', 'Content-Type': 'application/octet-stream' },
      body,
    },
    `${path}${qs}`,
  );
}

/** Forgets the cloud (S3-style) backup source. The server wants the source id on the path (BackupSourceRoutes.delete). */
export function deleteCloudSource<T>(id: string): Promise<T> {
  return request<T>('/api/backups/sources', { method: 'DELETE', headers: { Accept: 'application/json' } }, `/api/backups/sources/${encodeURIComponent(id)}`);
}
