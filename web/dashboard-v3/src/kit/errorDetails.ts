import { ApiError } from '../api/client';

/** One line for a bug report. Names the request and the status. Never the response body, which can hold secrets. */
export function detailsLine(error: unknown): string {
  if (error instanceof ApiError) {
    const where = error.path || 'a request';
    return error.status === 0 ? `GET ${where} got no answer` : `GET ${where} returned ${error.status}`;
  }
  return 'The request failed before WatchTower answered';
}
