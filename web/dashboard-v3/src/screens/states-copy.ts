import { PAGES, isPlaceholder, type PageId } from '../app/pages';

export const STALE = {
  title: 'WatchTower was updated',
  body: 'WatchTower was updated while this page was open. Reload to load the new version.',
  button: 'Reload page',
} as const;

export const ROOT = {
  title: 'WatchTower hit a problem',
  body: 'WatchTower hit a problem it could not recover from. Reload to start again.',
  button: 'Reload WatchTower',
} as const;

export const LOST = {
  title: 'Can’t reach WatchTower',
  tag: 'No connection',
  note: 'Offline',
  lead:
    'WatchTower runs inside the Minecraft server, so the dashboard goes away whenever the server stops. The Minecraft server may still be running. WatchTower can’t tell from here.',
  causesTitle: 'Usually one of these',
  recoveryLead: 'Server won’t start at all?',
  recoveryLink: 'Use the recovery tool',
  recoveryTail: 'It works without the server.',
  button: 'Try again',
} as const;

/** The default dashboard port, shown in mono on the lost connection screen (DeskErrors). */
export const DEFAULT_PORT = '8787';

export const LOST_CAUSES = [
  'The server stopped, crashed or is restarting.',
  'Your SSH tunnel closed.',
] as const;
export const LOST_PORT_CAUSE = 'The address or port changed. The default port is';

export const NOT_FOUND = {
  title: 'Page not found',
  answer: 'There’s no page at this address.',
  body: 'The link may be old, or part of the address is missing. Nothing is wrong with your server.',
} as const;

export const TITLES = {
  boot: 'Loading, WatchTower',
  lost: 'Can’t reach WatchTower',
  stale: 'Reload needed, WatchTower',
  crashed: 'Page broke, WatchTower',
  root: 'Something broke, WatchTower',
  noAccess: 'No access, WatchTower',
  notFound: 'No page here, WatchTower',
} as const;

export function crashedBody(page: string): string {
  return `The ${page} page broke while it was drawing.`;
}

export function noAccessTitle(what: string): string {
  return `You can't open ${what}.`;
}

export function noAccessBody(username: string | undefined, role: string | undefined): string {
  const named = role === 'owner' ? 'an owner' : role === 'admin' ? 'an admin' : role === 'viewer' ? 'a viewer' : null;
  const who = !named
    ? username
      ? `You're signed in as ${username}, but WatchTower doesn't know that account's role.`
      : "You're signed in, but WatchTower doesn't know your role."
    : username
      ? `You're signed in as ${username}, who is ${named}.`
      : `You're signed in as ${named}.`;
  return `${who} Ask an owner if you need access.`;
}

export function triedLine(at: Date): string {
  return `Tried again at ${timeOfDay(at)}. Still no answer.`;
}

export function timeOfDay(d: Date): string {
  const two = (n: number) => String(n).padStart(2, '0');
  return `${two(d.getHours())}:${two(d.getMinutes())}:${two(d.getSeconds())}`;
}

/** A failed dynamic import means the page's file changed on the server since this tab loaded. */
export function isStaleChunk(err: unknown): boolean {
  if (!(err instanceof Error)) return false;
  if (err.name === 'ChunkLoadError') return true;
  if (err.name === 'vite:preloadError' || err.message.startsWith('Unable to preload ')) return true;
  return (
    err instanceof TypeError &&
    (err.message.includes('Failed to fetch dynamically imported module') ||
      err.message.includes('Importing a module script failed') ||
      err.message.includes('error loading dynamically imported module'))
  );
}

export function roleLabel(role?: string): string {
  if (role === 'owner') return 'Owner';
  if (role === 'admin') return 'Admin';
  if (role === 'viewer') return 'Viewer';
  return 'Unknown role';
}

/** Up to three pages whose id or label starts with, or contains, the first three letters. Pages starting with the first two letters come last, so a typo like "isues" still finds Issues. */
export function suggestPages(badTab: string): PageId[] {
  const key = badTab.trim().toLowerCase().slice(0, 3);
  if (!key) return [];
  const names = (p: (typeof PAGES)[number]) => [p.id, p.label.toLowerCase()];
  // Pages without a screen yet (Mod tree) are hidden from the rail, so they are not suggested either.
  const pages = PAGES.filter((p) => !isPlaceholder(p));
  const starts = pages.filter((p) => names(p).some((n) => n.startsWith(key)));
  const contains = pages.filter((p) => !starts.includes(p) && names(p).some((n) => n.includes(key)));
  const near = pages.filter((p) => !starts.includes(p) && !contains.includes(p) && names(p).some((n) => n.startsWith(key.slice(0, 2))));
  return [...starts, ...contains, ...near].slice(0, 3).map((p) => p.id);
}

export const BOOT = {
  heading: 'Opening the dashboard',
  status: 'Loading WatchTower…',
  footLeft: 'Server dashboard',
} as const;

/** One plain line under each page name in "Did you mean one of these?". The first three are DeskErrors; the rest say what the page holds. */
export const PAGE_SUBS: Partial<Record<PageId, string>> = {
  overview: 'Is the server okay, and what to fix next',
  live: 'Speed, memory and players right now',
  insights: 'How the server has run over time',
  startup: 'How long the server took to start',
  spark: 'Lag profiles from the Spark mod',
  players: 'Who joined and when',
  issues: 'What needs a look, most urgent first',
  crashes: 'Crash reports and what caused them',
  logs: 'The server log, answer first',
  activity: 'Everything that happened, by time',
  mods: 'What is installed and what needs attention',
  backups: 'Latest, this week, test restore',
  storage: 'Free space and where the disk goes',
  sources: 'Where backups and checks come from',
  settings: 'Account, alerts and storage',
  support: 'Share a support pack',
};
