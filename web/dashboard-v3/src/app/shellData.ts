import { useQuery } from '@tanstack/react-query';
import { getJson } from '../api/client';
import { POLL } from '../api/query';
import { KEYS } from '../api/keys';
import { useSession } from '../auth/useSession';
import type { WireOverviewMeta } from '../api/wire.gen';

export function useAuthSession() {
  return { data: useSession().session };
}

export function useOverviewMeta() {
  return useQuery({
    queryKey: KEYS.overviewMeta,
    queryFn: () => getJson<WireOverviewMeta>('/api/overview/meta'),
    refetchInterval: POLL.page,
  });
}
