import { hrefFor } from '../app/pages';
import { clock } from './clock';

/** The degraded storage block /api/live adds. wire.gen.ts types the disk-usage object under the same key. */
export type LiveStorage = { state?: string; cause?: string; since?: string };
export type BannerLive = { storage?: LiveStorage } | null;

export type Banner = { text: string; href: string };

const HREF = hrefFor('settings', { panel: 'storage' });

export function bannerFor(live?: BannerLive, timeZone?: string, now: Date = new Date()): Banner | null {
  const s = live?.storage;
  if (!s || s.state !== 'degraded' || !s.since) return null;
  const time = clock(s.since, timeZone, now);
  if (!time) return null;
  if (s.cause === 'damaged') {
    return {
      text: `The WatchTower database is damaged and was moved aside at ${time}. WatchTower is still watching, but nothing new is saved. Changes since then are lost when the server restarts.`,
      href: HREF,
    };
  }
  if (s.cause === 'stopped') {
    return {
      text: `WatchTower stopped saving to its database at ${time}. It is still watching. Changes since then are lost when the server restarts. Check the server log.`,
      href: HREF,
    };
  }
  return null;
}
