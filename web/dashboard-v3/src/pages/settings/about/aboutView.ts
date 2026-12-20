import { hostLine, type HostInfo } from '../hostChoice';

/**
 * The Host panel fact on the This server card. The server sends a name from its host list (HostChoices) and where it came
 * from: `owner` when the owner picked it, anything else when WatchTower worked it out. The two catch-all names read as
 * picker labels ("No panel (start script or service)"), so they get plain words here.
 */
export function hostFact(h: HostInfo | null, panel: string): string {
  if (!h) return !panel || panel.toLowerCase() === 'none' ? 'None found' : panel;
  return hostLine(h);
}
