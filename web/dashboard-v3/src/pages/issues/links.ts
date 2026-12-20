import { hrefFor, type PageId } from '../../app/pages';

export type IssueAction = { label: string; href: string };

type Target = { label: string; page: PageId; extra?: Record<string, string>; withMod?: boolean };

const TARGETS: Record<string, Target> = {
  live: { label: 'Open Live', page: 'live' },
  logs: { label: 'Open Logs', page: 'logs' },
  backups: { label: 'Open Backups', page: 'backups' },
  session: { label: 'Open Session activity', page: 'players' },
  crashes: { label: 'Open Crashes', page: 'crashes', extra: { view: 'review' } },
  mods: { label: 'Open Mods', page: 'mods', extra: { view: 'overview' }, withMod: true },
  'mods.changes': { label: 'Open Mods Changes', page: 'mods', extra: { view: 'changes' } },
  'mods.client': { label: 'Open Mods (Client)', page: 'mods', extra: { view: 'overview', filter: 'client' }, withMod: true },
  'insights.world': { label: 'Open World pressure', page: 'insights', extra: { view: 'world' } },
  'insights.configs': { label: 'Open Insights', page: 'insights', extra: { view: 'configs' } },
};

/** Same link names v2 maps. An unknown or missing link gives null. */
export function actionFor(link: string | null | undefined, linkMod: string | null | undefined): IssueAction | null {
  const t = link ? TARGETS[link] : undefined;
  if (!t) return null;
  const extra = { ...t.extra };
  if (t.withMod && linkMod) extra.mod = linkMod;
  return { label: t.label, href: hrefFor(t.page, extra) };
}
