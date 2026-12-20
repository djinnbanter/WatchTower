/**
 * "Where this server runs": the owner's pick of a panel or host, read from GET /api/settings
 * (`host_choice`, `host_choices`, `host`) and written as `hostChoice`. Names come from the server; nothing here is advice.
 */

export type HostChoice = { id: string; kind: string; name: string };
export type HostInfo = { id: string; kind: string; name: string; source: string };

export const HOST_AUTO = 'auto';

export const HOST_COPY = {
  label: 'Where it runs',
  auto: 'Find it for me',
  panels: 'Self-hosted panels',
  hosts: 'Hosting providers',
  other: 'Other',
  found: 'found',
  chose: 'you chose',
  notFound: 'Not found',
  change: 'Change',
  save: 'Save',
  cancel: 'Cancel',
  saving: 'Saving…',
  failed: 'Could not save. Nothing was changed.',
  help: 'Pick the panel or host this server runs on. Memory steps in crash and issue advice then name your setup. Find it for me uses what WatchTower detects.',
} as const;

const OTHER_IDS = ['self', 'other-host'];

const rec = (v: unknown): Record<string, unknown> => (v && typeof v === 'object' && !Array.isArray(v) ? (v as Record<string, unknown>) : {});
const str = (v: unknown): string => (typeof v === 'string' ? v : '');

/** The list the server sent, rows without an id dropped. */
export function hostChoicesOf(raw: unknown): HostChoice[] {
  if (!Array.isArray(raw)) return [];
  return raw
    .map(rec)
    .filter((r) => str(r.id))
    .map((r) => ({ id: str(r.id), kind: str(r.kind), name: str(r.name) || str(r.id) }));
}

export type HostGroup = { label: string; options: { value: string; label: string }[] };

/** The select's options: "Find it for me" first, then panels, providers and the catch-alls, in the server's order. */
export function hostOptionGroups(choices: readonly HostChoice[]): { auto: { value: string; label: string }; groups: HostGroup[] } {
  const pick = (f: (c: HostChoice) => boolean) => choices.filter(f).map((c) => ({ value: c.id, label: c.name }));
  const groups: HostGroup[] = [
    { label: HOST_COPY.panels, options: pick((c) => c.kind === 'panel' && !OTHER_IDS.includes(c.id)) },
    { label: HOST_COPY.hosts, options: pick((c) => c.kind === 'host' && !OTHER_IDS.includes(c.id)) },
    { label: HOST_COPY.other, options: pick((c) => OTHER_IDS.includes(c.id) || (c.kind !== 'panel' && c.kind !== 'host')) },
  ];
  return { auto: { value: HOST_AUTO, label: HOST_COPY.auto }, groups: groups.filter((g) => g.options.length > 0) };
}

/** The server's resolved setup, or null when it sent none (older server, or the setup is unknown). */
export function hostOf(raw: unknown): HostInfo | null {
  const r = rec(raw);
  const name = str(r.name).trim();
  if (!name) return null;
  return { id: str(r.id), kind: str(r.kind), name, source: str(r.source) };
}

/** "found" when WatchTower detected it, "you chose" when the owner picked it. */
export const hostHow = (h: HostInfo): string => (h.source === 'owner' ? HOST_COPY.chose : HOST_COPY.found);

/** The host's name in plain words: the two catch-all picker labels ("No panel (start script or service)") read badly as a fact. */
export const plainHostName = (h: HostInfo): string =>
  h.id === 'self' ? 'None, started by a script or service' : h.id === 'other-host' ? 'Another host, not on the list' : h.name;

/** One line for the Review step and the Settings facts: "Pterodactyl (you chose)", "Pterodactyl, detected", or "Not found". */
export const hostLine = (h: HostInfo | null): string => {
  if (!h) return HOST_COPY.notFound;
  const name = plainHostName(h);
  if (h.source === 'owner') return `${name} (${HOST_COPY.chose})`;
  return h.id === 'self' || h.id === 'other-host' ? name : `${name}, detected`;
};
