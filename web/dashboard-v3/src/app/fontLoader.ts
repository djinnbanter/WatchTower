import type { FontChoice } from './appearance';

// Each family's @font-face sits in its own CSS file, so the browser only fetches a font once it is picked.
const loaders: Partial<Record<FontChoice, () => Promise<unknown>>> = {
  atkinson: () => import('../styles/font-atkinson.css'),
  opendyslexic: () => import('../styles/font-opendyslexic.css'),
};

const started = new Set<FontChoice>();

/** Pulls in the @font-face file for a font that needs one. Safe to call again; a failed load can be retried. */
export function loadFont(font: FontChoice): void {
  const load = loaders[font];
  if (!load || started.has(font)) return;
  started.add(font);
  load().catch(() => started.delete(font));
}
