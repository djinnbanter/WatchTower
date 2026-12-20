import { useQuery } from '@tanstack/react-query';
import { Link } from 'wouter';
import { getJson } from '../api/client';
import { POLL } from '../api/query';
import { KEYS } from '../api/keys';
import { useSession } from '../auth/useSession';
import { bannerFor, type BannerLive } from './banner';
import './storage-banner.css';

export function StorageBanner() {
  const { session } = useSession();
  const live = useQuery({
    // Shared on purpose: the Live page reads the same /api/live document, so one poll serves both.
    queryKey: KEYS.live,
    queryFn: () => getJson<BannerLive>('/api/live'),
    refetchInterval: POLL.live,
  });
  const zone = session?.ui_timezone || Intl.DateTimeFormat().resolvedOptions().timeZone;
  const banner = bannerFor(live.data, zone);
  // The status region stays mounted so screen readers announce the banner when it first appears.
  return (
    <div role="status" className={banner ? 'storage-banner' : undefined}>
      {banner ? (
        <>
          <p>{banner.text}</p>
          <Link href={banner.href} className="storage-banner-link">Open Storage settings</Link>
        </>
      ) : null}
    </div>
  );
}
