import { QueryClient } from '@tanstack/react-query';
import { ApiError } from './client';

export const POLL = { live: 5_000, page: 30_000, slow: 120_000 } as const;

const NO_RETRY = new Set([401, 403, 404]);

export function shouldRetry(failureCount: number, error: unknown): boolean {
  if (error instanceof ApiError && NO_RETRY.has(error.status)) return false;
  return failureCount < 2;
}

export function createQueryClient(): QueryClient {
  return new QueryClient({
    defaultOptions: {
      queries: {
        retry: shouldRetry,
        refetchOnWindowFocus: true,
        refetchIntervalInBackground: false,
        staleTime: 5_000,
      },
    },
  });
}
